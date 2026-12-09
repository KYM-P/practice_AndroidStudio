package com.example.fakepay.data

import com.example.fakepay.domain.Entitlements
import com.example.fakepay.domain.Order
import com.example.fakepay.domain.OrderStatus
import com.example.fakepay.domain.PayMode
import com.example.fakepay.domain.PaymentException
import com.example.fakepay.domain.Product
import com.example.fakepay.domain.ProductType
import com.example.fakepay.domain.Trace
import com.example.fakepay.domain.won

/**
 * 가맹점 백엔드 흉내 (메모리 저장, 단일 스레드 데모용).
 * 핵심 규칙
 *  1) 가격은 서버 가격표가 결정한다 (클라이언트가 보낸 금액은 검증만 한다)
 *  2) 같은 purchaseToken / paymentKey는 몇 번 와도 한 번만 지급한다 (멱등)
 *  3) 실패/취소 상태를 주문에 남긴다
 */
class FakeServer(
    private val pg: FakePgGateway,
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    private val catalog = listOf(
        Product("coin_100", "코인 100개", "가볍게 시작하는 코인 팩", 1_200, ProductType.CONSUMABLE, coins = 100),
        Product("coin_500", "코인 500개", "보너스 50개 포함 (총 550)", 5_500, ProductType.CONSUMABLE, coins = 550),
        Product("coin_1200", "코인 1,200개", "보너스 200개 포함 (총 1,400)", 11_000, ProductType.CONSUMABLE, coins = 1_400),
        Product("remove_ads", "광고 제거", "한 번 구매로 영구 적용", 3_900, ProductType.NON_CONSUMABLE),
        Product("skin_premium", "프리미엄 스킨", "한정 스킨 (영구 보유)", 2_500, ProductType.NON_CONSUMABLE),
    )

    private val orders = LinkedHashMap<String, Order>()
    private val tokenToOrder = HashMap<String, String>()
    private val paymentKeyToOrder = HashMap<String, String>()
    private val orderToPaymentKey = HashMap<String, String>()
    private val owned = LinkedHashSet<String>()
    private var coins = 0
    private var seq = 0

    fun catalog(): List<Product> = catalog
    fun product(id: String): Product = catalog.first { it.id == id }
    fun order(id: String): Order? = orders[id]
    fun orders(): List<Order> = orders.values.toList().asReversed()
    fun entitlements() = Entitlements(coins, owned.toSet(), pg.walletBalance)

    // ---------- 인앱결제 ----------

    suspend fun verifyPurchase(purchase: Purchase, trace: Trace): Order {
        tokenToOrder[purchase.purchaseToken]?.let { existing ->
            trace("[서버] 이미 처리된 purchaseToken → 중복 지급 없이 기존 주문 반환 (멱등)")
            return orders.getValue(existing)
        }
        val product = catalog.firstOrNull { it.id == purchase.productId }
            ?: throw PaymentException("UNKNOWN_PRODUCT", "알 수 없는 상품입니다")
        trace("[서버] 영수증 검증 (가짜 Play Developer API) → 유효")
        val order = Order(
            orderId = nextOrderId(),
            productId = product.id,
            productName = product.name,
            amount = product.price,
            mode = PayMode.IN_APP,
            status = OrderStatus.APPROVED,
            createdAt = now(),
        )
        orders[order.orderId] = order
        tokenToOrder[purchase.purchaseToken] = order.orderId
        trace("[서버] 지급 완료: ${grant(product)}")
        return order
    }

    // ---------- PG 결제 ----------

    suspend fun createOrder(productId: String, mode: PayMode, trace: Trace): Order {
        val product = catalog.firstOrNull { it.id == productId }
            ?: throw PaymentException("UNKNOWN_PRODUCT", "알 수 없는 상품입니다")
        if (product.type == ProductType.NON_CONSUMABLE && product.id in owned) {
            throw PaymentException("ALREADY_OWNED", "이미 보유한 상품입니다")
        }
        val order = Order(
            orderId = nextOrderId(),
            productId = product.id,
            productName = product.name,
            amount = product.price,
            mode = mode,
            status = OrderStatus.CREATED,
            createdAt = now(),
        )
        orders[order.orderId] = order
        trace("[서버] 주문 생성 ${order.orderId} · 금액은 서버 가격표 기준 ${order.amount.won()}")
        return order
    }

    suspend fun confirmPg(paymentKey: String, orderId: String, clientAmount: Int, trace: Trace): Order {
        paymentKeyToOrder[paymentKey]?.let { existing ->
            trace("[서버] 이미 승인된 paymentKey → 중복 승인 없이 기존 결과 반환 (멱등)")
            return orders.getValue(existing)
        }
        val order = orders[orderId] ?: throw PaymentException("ORDER_NOT_FOUND", "주문을 찾을 수 없습니다")
        if (order.status != OrderStatus.CREATED) {
            throw PaymentException("INVALID_STATE", "처리할 수 없는 주문 상태입니다 (${order.status.label})")
        }
        if (clientAmount != order.amount) {
            update(order, OrderStatus.FAILED, "금액 불일치(위변조 의심)")
            trace("[서버] 금액 검증 실패: 요청 ${clientAmount.won()} ≠ 주문 ${order.amount.won()}")
            throw PaymentException("AMOUNT_MISMATCH", "결제 금액이 주문 금액과 일치하지 않습니다")
        }
        trace("[서버] 금액 검증 OK → PG 승인 요청")
        try {
            pg.approve(paymentKey, order.orderId, order.amount, trace)
        } catch (e: PaymentException) {
            update(order, OrderStatus.FAILED, e.message.orEmpty())
            throw e
        }
        paymentKeyToOrder[paymentKey] = orderId
        orderToPaymentKey[orderId] = paymentKey
        val approved = update(order, OrderStatus.APPROVED, "")
        trace("[서버] 지급 완료: ${grant(product(order.productId))}")
        return approved
    }

    fun markOrder(orderId: String, status: OrderStatus, note: String) {
        orders[orderId]?.let { update(it, status, note) }
    }

    // ---------- 환불 ----------

    suspend fun refund(orderId: String, trace: Trace): Order {
        val order = orders[orderId] ?: throw PaymentException("ORDER_NOT_FOUND", "주문을 찾을 수 없습니다")
        if (order.status == OrderStatus.REFUNDED) {
            trace("[서버] 이미 환불된 주문 (멱등)")
            return order
        }
        if (order.status != OrderStatus.APPROVED) {
            throw PaymentException("INVALID_STATE", "환불할 수 없는 상태입니다 (${order.status.label})")
        }
        orderToPaymentKey[orderId]?.let { pg.refund(it, trace) }
        revoke(product(order.productId))
        trace("[서버] 환불 완료, 지급한 권한 회수")
        return update(order, OrderStatus.REFUNDED, "환불됨")
    }

    // ---------- 내부 ----------

    private fun nextOrderId(): String = "ORD-%04d".format(++seq)

    private fun update(order: Order, status: OrderStatus, note: String): Order {
        val updated = order.copy(status = status, note = note)
        orders[order.orderId] = updated
        return updated
    }

    private fun grant(product: Product): String = when (product.type) {
        ProductType.CONSUMABLE -> {
            coins += product.coins
            "코인 +${product.coins}"
        }
        ProductType.NON_CONSUMABLE -> {
            owned.add(product.id)
            "${product.name} 권한 부여"
        }
    }

    private fun revoke(product: Product) {
        when (product.type) {
            ProductType.CONSUMABLE -> coins = (coins - product.coins).coerceAtLeast(0)
            ProductType.NON_CONSUMABLE -> owned.remove(product.id)
        }
    }
}
