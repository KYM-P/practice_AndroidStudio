package com.example.fakepay

import com.example.fakepay.data.FakeBillingClient
import com.example.fakepay.data.FakeNetwork
import com.example.fakepay.data.FakePgGateway
import com.example.fakepay.data.FakeServer
import com.example.fakepay.data.PaymentRepository

/** 데모용 수동 DI. Hilt를 쓰려면 이 객체의 생성 로직을 @Module로 옮기면 된다. */
object AppContainer {
    val repository: PaymentRepository by lazy {
        val pg = FakePgGateway()
        PaymentRepository(
            server = FakeServer(pg),
            billing = FakeBillingClient(),
            pg = pg,
            network = FakeNetwork(),
        )
    }
}
