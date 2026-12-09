package com.example.fakepay.data

import com.example.fakepay.domain.Product
import com.example.fakepay.domain.ProductType
import com.example.fakepay.domain.Trace
import kotlinx.coroutines.delay

/** 가짜 Google Play 결제 시트에서 사용자가 누를 수 있는 선택 */
enum class SheetChoice { PAY, PAY_PENDING, CANCEL }

data class Purchase(val purchaseToken: String, val productId: String)

sealed interface BillingResult {
    data class Purchased(val purchase: Purchase) : BillingResult
    data object UserCanceled : BillingResult
    data object AlreadyOwned : BillingResult
}

/**
 * Google Play Billing 흉내.
 * 실제 BillingClient처럼 "구매 → (서버 검증) → consume/acknowledge" 순서를 따른다.
 */
class FakeBillingClient {

    // Play가 기억하는 비소모성 상품 보유 목록
    private val ownedByPlay = mutableSetOf<String>()
    private var tokenSeq = 0

    suspend fun launchBillingFlow(product: Product, choice: SheetChoice, trace: Trace): BillingResult {
        trace("[Play] launchBillingFlow(${product.id})")
        delay(300)
        if (product.type == ProductType.NON_CONSUMABLE && product.id in ownedByPlay) {
            trace("[Play] ITEM_ALREADY_OWNED")
            return BillingResult.AlreadyOwned
        }
        return when (choice) {
            SheetChoice.CANCEL -> {
                trace("[Play] USER_CANCELED")
                BillingResult.UserCanceled
            }
            SheetChoice.PAY_PENDING -> {
                trace("[Play] 구매 상태 PENDING (보류 결제 승인 대기)")
                delay(1_500)
                trace("[Play] PENDING → PURCHASED")
                complete(product)
            }
            SheetChoice.PAY -> {
                trace("[Play] PURCHASED")
                complete(product)
            }
        }
    }

    /** 서버 검증이 끝난 뒤 호출: 소모성은 consume, 비소모성은 acknowledge */
    suspend fun finish(product: Product, purchase: Purchase, trace: Trace) {
        delay(150)
        when (product.type) {
            ProductType.CONSUMABLE ->
                trace("[Play] consumeAsync(${purchase.purchaseToken}) → 다시 구매 가능")
            ProductType.NON_CONSUMABLE ->
                trace("[Play] acknowledgePurchase(${purchase.purchaseToken}) → 미확인 시 3일 후 자동 환불되므로 필수")
        }
    }

    /** 환불 시 Play 쪽 보유 기록 제거 */
    fun revoke(productId: String) {
        ownedByPlay -= productId
    }

    private fun complete(product: Product): BillingResult.Purchased {
        if (product.type == ProductType.NON_CONSUMABLE) ownedByPlay += product.id
        tokenSeq++
        return BillingResult.Purchased(Purchase("fake_token_${tokenSeq}_${product.id}", product.id))
    }
}
