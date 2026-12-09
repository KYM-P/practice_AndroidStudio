package com.example.fakepay.domain

import java.io.IOException

/** 결제 과정을 화면 하단 로그로 보여주기 위한 추적 콜백 */
typealias Trace = suspend (String) -> Unit

enum class PayMode(val label: String) {
    IN_APP("인앱결제"),
    PG("카드·간편결제"),
}

enum class ProductType { CONSUMABLE, NON_CONSUMABLE }

data class Product(
    val id: String,
    val name: String,
    val description: String,
    val price: Int,
    val type: ProductType,
    val coins: Int = 0,
)

enum class OrderStatus(val label: String) {
    CREATED("결제 대기"),
    APPROVED("결제 완료"),
    FAILED("실패"),
    CANCELED("취소"),
    REFUNDED("환불"),
}

data class Order(
    val orderId: String,
    val productId: String,
    val productName: String,
    val amount: Int,
    val mode: PayMode,
    val status: OrderStatus,
    val createdAt: Long,
    val note: String = "",
)

data class Entitlements(
    val coins: Int,
    val ownedProductIds: Set<String>,
    val walletPoints: Int,
)

/** 결제 도메인 오류 (서버/PG가 거절한 경우) */
class PaymentException(val code: String, message: String) : Exception(message)

/** 네트워크 오류 (요청 또는 응답 유실) */
class NetworkException(message: String) : IOException(message)

fun Int.won(): String = "%,d원".format(this)
