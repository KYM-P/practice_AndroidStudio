package com.example.fakepay.ui

import androidx.lifecycle.ViewModel
import com.example.fakepay.AppContainer
import com.example.fakepay.data.CardInput
import com.example.fakepay.data.PayOutcome
import com.example.fakepay.data.PgMethod
import com.example.fakepay.data.SheetChoice
import com.example.fakepay.domain.Entitlements
import com.example.fakepay.domain.NetworkException
import com.example.fakepay.domain.Order
import com.example.fakepay.domain.PayMode
import com.example.fakepay.domain.PaymentException
import com.example.fakepay.domain.Product
import com.example.fakepay.domain.won
import org.orbitmvi.orbit.ContainerHost
import org.orbitmvi.orbit.syntax.Syntax
import org.orbitmvi.orbit.viewmodel.container

class PayViewModel : ViewModel(), ContainerHost<PayState, PayEffect> {

    private val repo = AppContainer.repository

    override val container = container<PayState, PayEffect>(PayState())

    init {
        refresh()
    }

    // ---------- 화면/모드 ----------

    private fun refresh() = intent {
        reduce { state.copy(products = repo.catalog()).synced(repo.entitlements(), repo.orders()) }
    }

    fun selectMode(mode: PayMode) = intent {
        reduce { state.copy(mode = mode) }
    }

    fun selectMethod(method: PgMethod) = intent {
        reduce { state.copy(method = method) }
    }

    fun openCheckout(product: Product) = intent {
        reduce {
            state.copy(
                screen = Screen.CHECKOUT,
                selected = product,
                log = emptyList(),
                processing = null,
                pendingOtp = null,
                result = null,
            )
        }
    }

    fun showHistory() = intent {
        reduce { state.copy(screen = Screen.HISTORY).synced(repo.entitlements(), repo.orders()) }
    }

    fun back() = intent {
        if (state.processing != null) return@intent
        reduce { state.copy(screen = Screen.CATALOG, result = null, pendingOtp = null) }
    }

    // ---------- 시나리오 스위치 ----------

    fun setLoseNextResponse(on: Boolean) = intent {
        repo.setLoseNextResponse(on)
        reduce { state.copy(loseNextResponse = on) }
    }

    fun setTamperAmount(on: Boolean) = intent {
        reduce { state.copy(tamperAmount = on) }
    }

    // ---------- 인앱결제 ----------

    fun buyInApp(choice: SheetChoice) = intent {
        val product = state.selected ?: return@intent
        if (state.processing != null) return@intent
        repo.setLoseNextResponse(state.loseNextResponse)
        reduce { state.copy(processing = "결제 진행 중…", log = emptyList()) }
        val outcome = repo.purchaseInApp(product, choice) { trace(it) }
        applyOutcome(outcome)
    }

    fun retryVerify() = intent {
        val purchase = state.result?.retryPurchase ?: return@intent
        if (state.processing != null) return@intent
        reduce { state.copy(processing = "서버 재확인 중…") }
        val outcome = repo.retryVerify(purchase) { trace(it) }
        applyOutcome(outcome)
    }

    // ---------- PG 결제 ----------

    fun payPg(cardNumber: String, expiry: String) = intent {
        val product = state.selected ?: return@intent
        if (state.processing != null) return@intent
        repo.setLoseNextResponse(state.loseNextResponse)
        reduce { state.copy(processing = "결제 진행 중…", log = emptyList()) }
        val outcome = repo.startPg(
            product = product,
            method = state.method,
            card = CardInput(cardNumber, expiry),
            tamperAmount = state.tamperAmount,
        ) { trace(it) }
        applyOutcome(outcome)
    }

    fun submitOtp(otp: String) = intent {
        val pending = state.pendingOtp ?: return@intent
        reduce { state.copy(processing = "인증 확인 중…", pendingOtp = null) }
        val outcome = repo.submitOtp(pending.session, pending.order, otp, state.tamperAmount) { trace(it) }
        applyOutcome(outcome)
    }

    fun cancelOtp() = intent {
        val pending = state.pendingOtp ?: return@intent
        reduce { state.copy(processing = "취소 처리 중…", pendingOtp = null) }
        val outcome = repo.cancelPg(pending.session, pending.order) { trace(it) }
        applyOutcome(outcome)
    }

    // ---------- 환불 ----------

    fun refund(orderId: String) = intent {
        try {
            repo.refund(orderId) { }
            postSideEffect(PayEffect.Message("환불 처리되었습니다"))
        } catch (e: NetworkException) {
            postSideEffect(PayEffect.Message("네트워크 오류: ${e.message} (서버는 처리했을 수 있어요. 목록을 확인하세요)"))
        } catch (e: PaymentException) {
            postSideEffect(PayEffect.Message("환불 실패: ${e.message}"))
        }
        reduce {
            state.copy(loseNextResponse = repo.loseNextResponseArmed())
                .synced(repo.entitlements(), repo.orders())
        }
    }

    // ---------- 내부 ----------

    private suspend fun Syntax<PayState, PayEffect>.trace(message: String) {
        reduce { state.copy(log = state.log + message) }
    }

    private suspend fun Syntax<PayState, PayEffect>.applyOutcome(outcome: PayOutcome) {
        val entitlements = repo.entitlements()
        val orders = repo.orders()
        val armed = repo.loseNextResponseArmed()
        reduce {
            val base = state
                .copy(processing = null, loseNextResponse = armed)
                .synced(entitlements, orders)
            when (outcome) {
                is PayOutcome.Success -> base.copy(
                    screen = Screen.RESULT,
                    pendingOtp = null,
                    result = ResultUi(
                        success = true,
                        title = "결제 완료",
                        detail = "${outcome.order.productName} · ${outcome.order.amount.won()}\n주문번호 ${outcome.order.orderId}",
                    ),
                )
                is PayOutcome.Canceled -> base.copy(
                    screen = Screen.RESULT,
                    pendingOtp = null,
                    result = ResultUi(false, "결제 취소", outcome.reason),
                )
                is PayOutcome.Failed -> base.copy(
                    screen = Screen.RESULT,
                    pendingOtp = null,
                    result = ResultUi(false, "결제 실패", "[${outcome.code}] ${outcome.message}"),
                )
                is PayOutcome.VerifyPending -> base.copy(
                    screen = Screen.RESULT,
                    result = ResultUi(
                        success = false,
                        title = "서버 확인 대기",
                        detail = "구매는 완료됐지만 서버 응답을 받지 못했습니다.\n같은 구매 토큰으로 다시 확인하면 중복 지급 없이 처리됩니다.",
                        retryPurchase = outcome.purchase,
                    ),
                )
                is PayOutcome.NeedsOtp -> base.copy(
                    pendingOtp = PendingOtp(outcome.session, outcome.order, outcome.hint),
                )
            }
        }
    }

    private fun PayState.synced(entitlements: Entitlements, orders: List<Order>): PayState =
        copy(
            coins = entitlements.coins,
            owned = entitlements.ownedProductIds,
            points = entitlements.walletPoints,
            orders = orders,
        )
}
