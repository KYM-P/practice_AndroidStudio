package com.example.fakepay

import com.example.fakepay.data.CardInput
import com.example.fakepay.data.FakeBillingClient
import com.example.fakepay.data.FakeNetwork
import com.example.fakepay.data.FakePgGateway
import com.example.fakepay.data.FakeServer
import com.example.fakepay.data.PayOutcome
import com.example.fakepay.data.PaymentRepository
import com.example.fakepay.data.PgMethod
import com.example.fakepay.data.SheetChoice
import com.example.fakepay.domain.OrderStatus
import com.example.fakepay.domain.Trace
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PaymentRepositoryTest {

    private lateinit var pg: FakePgGateway
    private lateinit var server: FakeServer
    private lateinit var network: FakeNetwork
    private lateinit var repo: PaymentRepository
    private val logs = mutableListOf<String>()
    private val trace: Trace = { logs.add(it) }

    private val goodCard = CardInput("4242 4242 4242 4242", "12/30")

    @Before
    fun setUp() {
        pg = FakePgGateway()
        server = FakeServer(pg)
        network = FakeNetwork(latencyMs = 0)
        repo = PaymentRepository(server, FakeBillingClient(), pg, network)
    }

    private fun product(id: String) = server.product(id)

    // ---------- 인앱결제 ----------

    @Test
    fun inApp_consumable_grantsCoins() = runTest {
        val outcome = repo.purchaseInApp(product("coin_100"), SheetChoice.PAY, trace)
        assertTrue(outcome is PayOutcome.Success)
        assertEquals(100, repo.entitlements().coins)
    }

    @Test
    fun inApp_userCancel_grantsNothing() = runTest {
        val outcome = repo.purchaseInApp(product("coin_100"), SheetChoice.CANCEL, trace)
        assertTrue(outcome is PayOutcome.Canceled)
        assertEquals(0, repo.entitlements().coins)
    }

    @Test
    fun inApp_nonConsumable_secondPurchaseIsRejected() = runTest {
        repo.purchaseInApp(product("remove_ads"), SheetChoice.PAY, trace)
        val second = repo.purchaseInApp(product("remove_ads"), SheetChoice.PAY, trace)
        assertTrue(second is PayOutcome.Failed)
        assertEquals("ITEM_ALREADY_OWNED", (second as PayOutcome.Failed).code)
    }

    @Test
    fun inApp_lostResponse_retryGrantsExactlyOnce() = runTest {
        repo.setLoseNextResponse(true)
        val first = repo.purchaseInApp(product("coin_100"), SheetChoice.PAY, trace)
        assertTrue(first is PayOutcome.VerifyPending)
        // 서버는 이미 처리함
        assertEquals(100, repo.entitlements().coins)

        val retry = repo.retryVerify((first as PayOutcome.VerifyPending).purchase, trace)
        assertTrue(retry is PayOutcome.Success)
        assertEquals(100, repo.entitlements().coins)
        assertEquals(1, repo.orders().size)
    }

    // ---------- PG 결제 ----------

    @Test
    fun pg_card_success() = runTest {
        val outcome = repo.startPg(product("coin_500"), PgMethod.CARD, goodCard, false, trace)
        assertTrue(outcome is PayOutcome.Success)
        assertEquals(550, repo.entitlements().coins)
    }

    @Test
    fun pg_card_declined_marksOrderFailed() = runTest {
        val card = CardInput("4000 0000 0000 0002", "12/30")
        val outcome = repo.startPg(product("coin_500"), PgMethod.CARD, card, false, trace)
        assertTrue(outcome is PayOutcome.Failed)
        assertEquals("CARD_DECLINED", (outcome as PayOutcome.Failed).code)
        assertEquals(OrderStatus.FAILED, outcome.order?.status)
        assertEquals(0, repo.entitlements().coins)
    }

    @Test
    fun pg_3ds_otp_success() = runTest {
        val card = CardInput("4000 0000 0000 3220", "12/30")
        val step1 = repo.startPg(product("coin_100"), PgMethod.CARD, card, false, trace)
        assertTrue(step1 is PayOutcome.NeedsOtp)
        step1 as PayOutcome.NeedsOtp
        val step2 = repo.submitOtp(step1.session, step1.order, "123456", false, trace)
        assertTrue(step2 is PayOutcome.Success)
        assertEquals(100, repo.entitlements().coins)
    }

    @Test
    fun pg_3ds_wrongOtp_fails() = runTest {
        val card = CardInput("4000 0000 0000 3220", "12/30")
        val step1 = repo.startPg(product("coin_100"), PgMethod.CARD, card, false, trace) as PayOutcome.NeedsOtp
        val step2 = repo.submitOtp(step1.session, step1.order, "000000", false, trace)
        assertTrue(step2 is PayOutcome.Failed)
        assertEquals("OTP_MISMATCH", (step2 as PayOutcome.Failed).code)
        assertEquals(0, repo.entitlements().coins)
    }

    @Test
    fun pg_timeout_netCancelsOrder() = runTest {
        val card = CardInput("4000 0000 0000 9999", "12/30")
        val outcome = repo.startPg(product("coin_100"), PgMethod.CARD, card, false, trace)
        assertTrue(outcome is PayOutcome.Failed)
        outcome as PayOutcome.Failed
        assertEquals("TIMEOUT", outcome.code)
        assertEquals(OrderStatus.CANCELED, outcome.order?.status)
        assertEquals(0, repo.entitlements().coins)
    }

    @Test
    fun pg_tamperedAmount_isRejectedByServer() = runTest {
        val outcome = repo.startPg(product("coin_500"), PgMethod.CARD, goodCard, true, trace)
        assertTrue(outcome is PayOutcome.Failed)
        assertEquals("AMOUNT_MISMATCH", (outcome as PayOutcome.Failed).code)
        assertEquals(0, repo.entitlements().coins)
    }

    @Test
    fun pg_lostResponse_autoRetryIsIdempotent() = runTest {
        repo.setLoseNextResponse(true)
        val outcome = repo.startPg(product("coin_100"), PgMethod.CARD, goodCard, false, trace)
        assertTrue(outcome is PayOutcome.Success)
        assertEquals(100, repo.entitlements().coins)
        assertEquals(1, repo.orders().size)
    }

    @Test
    fun pg_wallet_chargesAndRefundsPoints() = runTest {
        val before = repo.entitlements().walletPoints
        val outcome = repo.startPg(product("coin_100"), PgMethod.WALLET, goodCard, false, trace)
        assertTrue(outcome is PayOutcome.Success)
        assertEquals(before - 1_200, repo.entitlements().walletPoints)

        repo.refund((outcome as PayOutcome.Success).order.orderId, trace)
        assertEquals(before, repo.entitlements().walletPoints)
        assertEquals(0, repo.entitlements().coins)
    }

    @Test
    fun pg_wallet_insufficientPoints_declined() = runTest {
        // 30,000P: 11,000 × 2 = 22,000 사용 → 8,000P 남음 → 세 번째는 부족
        repeat(2) { repo.startPg(product("coin_1200"), PgMethod.WALLET, goodCard, false, trace) }
        val third = repo.startPg(product("coin_1200"), PgMethod.WALLET, goodCard, false, trace)
        assertTrue(third is PayOutcome.Failed)
        assertEquals("INSUFFICIENT_POINT", (third as PayOutcome.Failed).code)
    }

    // ---------- 환불 ----------

    @Test
    fun refund_inApp_revokesAndAllowsRepurchase() = runTest {
        val bought = repo.purchaseInApp(product("remove_ads"), SheetChoice.PAY, trace) as PayOutcome.Success
        repo.refund(bought.order.orderId, trace)
        assertTrue("remove_ads" !in repo.entitlements().ownedProductIds)

        val again = repo.purchaseInApp(product("remove_ads"), SheetChoice.PAY, trace)
        assertTrue(again is PayOutcome.Success)
    }

    @Test
    fun refund_isIdempotent() = runTest {
        val bought = repo.purchaseInApp(product("coin_100"), SheetChoice.PAY, trace) as PayOutcome.Success
        repo.refund(bought.order.orderId, trace)
        repo.refund(bought.order.orderId, trace)
        assertEquals(0, repo.entitlements().coins)
    }
}
