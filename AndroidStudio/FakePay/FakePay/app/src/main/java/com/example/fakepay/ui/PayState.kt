package com.example.fakepay.ui

import com.example.fakepay.data.Purchase
import com.example.fakepay.data.PgMethod
import com.example.fakepay.data.PgSession
import com.example.fakepay.domain.Order
import com.example.fakepay.domain.PayMode
import com.example.fakepay.domain.Product

enum class Screen { CATALOG, CHECKOUT, RESULT, HISTORY }

data class ResultUi(
    val success: Boolean,
    val title: String,
    val detail: String,
    /** 값이 있으면 "서버 다시 확인" 버튼을 보여준다 */
    val retryPurchase: Purchase? = null,
)

data class PendingOtp(
    val session: PgSession,
    val order: Order,
    val hint: String,
)

data class PayState(
    val screen: Screen = Screen.CATALOG,
    val mode: PayMode = PayMode.IN_APP,
    val products: List<Product> = emptyList(),
    val coins: Int = 0,
    val owned: Set<String> = emptySet(),
    val points: Int = 0,
    val selected: Product? = null,
    val method: PgMethod = PgMethod.CARD,
    val processing: String? = null,
    val pendingOtp: PendingOtp? = null,
    val loseNextResponse: Boolean = false,
    val tamperAmount: Boolean = false,
    val result: ResultUi? = null,
    val log: List<String> = emptyList(),
    val orders: List<Order> = emptyList(),
)

sealed interface PayEffect {
    data class Message(val text: String) : PayEffect
}
