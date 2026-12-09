package com.example.fakepay.data

import com.example.fakepay.domain.NetworkException
import com.example.fakepay.domain.Order
import com.example.fakepay.domain.OrderStatus
import com.example.fakepay.domain.PayMode
import com.example.fakepay.domain.PaymentException
import com.example.fakepay.domain.Product
import com.example.fakepay.domain.Trace
import com.example.fakepay.domain.won

sealed interface PayOutcome {
    data class Success(val order: Order) : PayOutcome
    data class Canceled(val reason: String) : PayOutcome
    data class Failed(val code: String, val message: String, val order: Order? = null) : PayOutcome

    /** 결제(구매)는 끝났지만 서버 확인 응답을 못 받은 상태 → 같은 토큰으로 재시도해야 함 */
    data class VerifyPending(val purchase: Purchase, val message: String) : PayOutcome

    /** 카드사 추가 인증 대기 */
    data class NeedsOtp(val session: PgSession, val order: Order, val hint: String) : PayOutcome
}

/**
 * 인앱결제/PG 결제 흐름을 조립하는 곳.
 * 나중에 실제 서버/SDK로 바꿀 때는 FakeServer·FakePgGateway·FakeBillingClient 자리에
 * 같은 모양의 구현체를 끼우면 된다.
 */
class PaymentRepository(
    private val server: FakeServer,
    private val billing: FakeBillingClient,
    private val pg: FakePgGateway,
    private val network: FakeNetwork,
) {
    fun catalog(): List<Product> = server.catalog()
    fun entitlements() = server.entitlements()
    fun orders(): List<Order> = server.orders()

    fun setLoseNextResponse(on: Boolean) {
        network.loseNextResponse = on
    }

    fun loseNextResponseArmed(): Boolean = network.loseNextResponse

    // ---------- 인앱결제 ----------

    suspend fun purchaseInApp(product: Product, choice: SheetChoice, trace: Trace): PayOutcome =
        when (val result = billing.launchBillingFlow(product, choice, trace)) {
            is BillingResult.UserCanceled -> PayOutcome.Canceled("사용자가 결제를 취소했습니다")
            is BillingResult.AlreadyOwned ->
                PayOutcome.Failed("ITEM_ALREADY_OWNED", "이미 보유한 상품입니다")
            is BillingResult.Purchased -> verifyAndFinish(product, result.purchase, trace)
        }

    suspend fun retryVerify(purchase: Purchase, trace: Trace): PayOutcome =
        verifyAndFinish(server.product(purchase.productId), purchase, trace)

    private suspend fun verifyAndFinish(product: Product, purchase: Purchase, trace: Trace): PayOutcome {
        val order = try {
            network.call("verifyPurchase(purchaseToken)", trace, injectable = true) {
                server.verifyPurchase(purchase, trace)
            }
        } catch (e: NetworkException) {
            trace("[앱] 응답 수신 실패 → 구매 토큰을 보관하고 재시도 대기 (미확인 구매는 Play가 계속 알려줌)")
            return PayOutcome.VerifyPending(purchase, e.message.orEmpty())
        } catch (e: PaymentException) {
            return PayOutcome.Failed(e.code, e.message.orEmpty())
        }
        billing.finish(product, purchase, trace)
        return PayOutcome.Success(order)
    }

    // ---------- PG 결제 ----------

    suspend fun startPg(
        product: Product,
        method: PgMethod,
        card: CardInput,
        tamperAmount: Boolean,
        trace: Trace,
    ): PayOutcome {
        val order = try {
            network.call("createOrder(${product.id})", trace) {
                server.createOrder(product.id, PayMode.PG, trace)
            }
        } catch (e: PaymentException) {
            return PayOutcome.Failed(e.code, e.message.orEmpty())
        } catch (e: NetworkException) {
            return PayOutcome.Failed("NETWORK", e.message.orEmpty())
        }
        val session = pg.ready(order.orderId, order.amount, method, trace)
        return when (val auth = pg.authenticate(session, card, trace)) {
            is AuthResult.Authenticated -> confirmPg(session, order, tamperAmount, trace)
            is AuthResult.NeedsOtp -> PayOutcome.NeedsOtp(session, order, auth.hint)
            is AuthResult.Declined -> failOrder(order, auth.code, auth.message)
            is AuthResult.Timeout -> {
                trace("[앱] PG 응답 타임아웃 → 승인 여부를 알 수 없어 망취소 요청")
                pg.netCancel(session.paymentKey, trace)
                server.markOrder(order.orderId, OrderStatus.CANCELED, "타임아웃 → 망취소")
                PayOutcome.Failed(
                    "TIMEOUT",
                    "결제 응답 시간이 초과되어 자동 취소(망취소)했습니다",
                    server.order(order.orderId),
                )
            }
        }
    }

    suspend fun submitOtp(
        session: PgSession,
        order: Order,
        otp: String,
        tamperAmount: Boolean,
        trace: Trace,
    ): PayOutcome =
        when (val auth = pg.confirmOtp(session, otp, trace)) {
            is AuthResult.Authenticated -> confirmPg(session, order, tamperAmount, trace)
            is AuthResult.Declined -> failOrder(order, auth.code, auth.message)
            else -> failOrder(order, "UNEXPECTED", "알 수 없는 인증 결과입니다")
        }

    suspend fun cancelPg(session: PgSession, order: Order, trace: Trace): PayOutcome {
        pg.netCancel(session.paymentKey, trace)
        server.markOrder(order.orderId, OrderStatus.CANCELED, "인증 단계에서 사용자 취소")
        return PayOutcome.Canceled("카드 인증 단계에서 결제를 취소했습니다")
    }

    private suspend fun confirmPg(
        session: PgSession,
        order: Order,
        tamperAmount: Boolean,
        trace: Trace,
    ): PayOutcome {
        val amount = if (tamperAmount) order.amount - 1_000 else order.amount
        if (tamperAmount) trace("[앱] (시나리오) 금액을 ${amount.won()}으로 위변조해 승인 요청")

        suspend fun attempt(): Order =
            network.call("confirmPayment(paymentKey, orderId, amount)", trace, injectable = true) {
                server.confirmPg(session.paymentKey, order.orderId, amount, trace)
            }

        return try {
            val approved = try {
                attempt()
            } catch (e: NetworkException) {
                trace("[앱] 응답 유실 → 같은 paymentKey로 재요청 (서버가 멱등해야 안전)")
                attempt()
            }
            PayOutcome.Success(approved)
        } catch (e: PaymentException) {
            PayOutcome.Failed(e.code, e.message.orEmpty(), server.order(order.orderId))
        } catch (e: NetworkException) {
            PayOutcome.Failed("NETWORK", "재시도에도 서버 응답을 받지 못했습니다", server.order(order.orderId))
        }
    }

    private fun failOrder(order: Order, code: String, message: String): PayOutcome {
        server.markOrder(order.orderId, OrderStatus.FAILED, message)
        return PayOutcome.Failed(code, message, server.order(order.orderId))
    }

    // ---------- 환불 ----------

    suspend fun refund(orderId: String, trace: Trace): Order =
        network.call("refund($orderId)", trace, injectable = true) {
            val refunded = server.refund(orderId, trace)
            if (refunded.mode == PayMode.IN_APP) billing.revoke(refunded.productId)
            refunded
        }
}
