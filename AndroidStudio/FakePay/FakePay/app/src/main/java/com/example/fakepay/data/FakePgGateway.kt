package com.example.fakepay.data

import com.example.fakepay.domain.PaymentException
import com.example.fakepay.domain.Trace
import com.example.fakepay.domain.won
import java.time.YearMonth
import kotlinx.coroutines.delay

enum class PgMethod(val label: String) {
    CARD("카드"),
    WALLET("간편결제(포인트)"),
}

data class CardInput(val number: String, val expiry: String)

data class PgSession(
    val paymentKey: String,
    val orderId: String,
    val amount: Int,
    val method: PgMethod,
)

sealed interface AuthResult {
    data object Authenticated : AuthResult
    data class NeedsOtp(val hint: String) : AuthResult
    data class Declined(val code: String, val message: String) : AuthResult
    data object Timeout : AuthResult
}

const val DEMO_OTP = "123456"

/**
 * 토스페이먼츠/아임포트 같은 PG 흐름 흉내:
 * ready(결제창 준비) → authenticate(카드 인증) → approve(서버가 호출하는 승인) → (refund | netCancel)
 *
 * 테스트 카드 번호
 *  - 4242 4242 4242 4242 : 성공
 *  - 4000 0000 0000 0002 : 한도 초과/거절
 *  - 4000 0000 0000 0069 : 유효기간 만료 카드
 *  - 4000 0000 0000 3220 : 추가 인증(OTP 123456) 필요
 *  - 4000 0000 0000 9999 : PG 응답 타임아웃 → 망취소
 *  - 그 외 16자리: 성공
 */
class FakePgGateway {

    var walletBalance: Int = 30_000
        private set

    private val sessions = HashMap<String, PgSession>()
    private val authenticated = HashSet<String>()
    private val charged = HashMap<String, Int>()
    private var seq = 0

    suspend fun ready(orderId: String, amount: Int, method: PgMethod, trace: Trace): PgSession {
        val session = PgSession("pay_%05d".format(++seq), orderId, amount, method)
        sessions[session.paymentKey] = session
        trace("[PG] 결제창 준비 paymentKey=${session.paymentKey}, 금액 ${amount.won()}")
        return session
    }

    suspend fun authenticate(session: PgSession, card: CardInput, trace: Trace): AuthResult {
        delay(400)
        val result: AuthResult =
            if (session.method == PgMethod.WALLET) {
                if (walletBalance < session.amount) {
                    AuthResult.Declined("INSUFFICIENT_POINT", "포인트 잔액이 부족합니다")
                } else {
                    AuthResult.Authenticated
                }
            } else {
                evaluateCard(card)
            }
        trace("[PG] 인증 결과: ${describe(result)}")
        if (result is AuthResult.Authenticated) authenticated += session.paymentKey
        return result
    }

    suspend fun confirmOtp(session: PgSession, otp: String, trace: Trace): AuthResult {
        delay(300)
        val result: AuthResult =
            if (otp == DEMO_OTP) {
                AuthResult.Authenticated
            } else {
                AuthResult.Declined("OTP_MISMATCH", "인증번호가 일치하지 않습니다")
            }
        trace("[PG] OTP 확인: ${describe(result)}")
        if (result is AuthResult.Authenticated) authenticated += session.paymentKey
        return result
    }

    /** 가맹점 서버가 호출하는 최종 승인. 금액은 ready 때의 금액과 반드시 같아야 한다. */
    suspend fun approve(paymentKey: String, orderId: String, amount: Int, trace: Trace) {
        delay(300)
        val session = sessions[paymentKey]
            ?: throw PaymentException("PG_SESSION_NOT_FOUND", "존재하지 않는 결제 세션입니다")
        if (paymentKey !in authenticated) {
            throw PaymentException("NOT_AUTHENTICATED", "인증이 완료되지 않은 결제입니다")
        }
        if (session.orderId != orderId || session.amount != amount) {
            throw PaymentException("PG_AMOUNT_MISMATCH", "PG에 등록된 주문/금액과 다릅니다")
        }
        if (session.method == PgMethod.WALLET) walletBalance -= amount
        charged[paymentKey] = amount
        trace("[PG] 승인 완료 ${amount.won()}")
    }

    /** 승인 여부가 불확실할 때(타임아웃) 보내는 망취소 */
    suspend fun netCancel(paymentKey: String, trace: Trace) {
        delay(200)
        sessions.remove(paymentKey)
        authenticated.remove(paymentKey)
        trace("[PG] 망취소 완료 ($paymentKey)")
    }

    suspend fun refund(paymentKey: String, trace: Trace) {
        delay(200)
        val amount = charged.remove(paymentKey) ?: return
        if (sessions[paymentKey]?.method == PgMethod.WALLET) walletBalance += amount
        trace("[PG] 환불 완료 ${amount.won()}")
    }

    private fun evaluateCard(card: CardInput): AuthResult {
        val digits = card.number.filter { it.isDigit() }
        if (digits.length != 16) {
            return AuthResult.Declined("INVALID_CARD", "카드 번호는 16자리여야 합니다")
        }
        val expiry = card.expiry.trim()
        if (!Regex("(0[1-9]|1[0-2])/\\d{2}").matches(expiry)) {
            return AuthResult.Declined("INVALID_EXPIRY", "유효기간은 MM/YY 형식이어야 합니다")
        }
        val month = expiry.substring(0, 2).toInt()
        val year = 2000 + expiry.substring(3, 5).toInt()
        if (YearMonth.of(year, month).isBefore(YearMonth.now())) {
            return AuthResult.Declined("EXPIRED_CARD", "유효기간이 지난 카드입니다")
        }
        return when (digits) {
            "4000000000000002" -> AuthResult.Declined("CARD_DECLINED", "한도 초과 또는 잔액 부족으로 거절되었습니다")
            "4000000000000069" -> AuthResult.Declined("EXPIRED_CARD", "유효기간이 만료된 카드입니다")
            "4000000000003220" -> AuthResult.NeedsOtp("카드사 추가 인증이 필요합니다. (데모 인증번호: $DEMO_OTP)")
            "4000000000009999" -> AuthResult.Timeout
            else -> AuthResult.Authenticated
        }
    }

    private fun describe(result: AuthResult): String = when (result) {
        is AuthResult.Authenticated -> "인증 성공"
        is AuthResult.NeedsOtp -> "추가 인증 필요"
        is AuthResult.Declined -> "거절(${result.code})"
        is AuthResult.Timeout -> "응답 없음(타임아웃)"
    }
}
