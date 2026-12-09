package com.example.fakepay.data

import com.example.fakepay.domain.NetworkException
import com.example.fakepay.domain.Trace
import kotlinx.coroutines.delay

/**
 * 앱 ↔ 서버 구간을 흉내 내는 가짜 네트워크.
 * [loseNextResponse]를 켜면 다음 "중요 호출"에서 서버는 처리를 끝냈지만 응답이 유실된다.
 * (결제에서 가장 흔한 사고: 돈은 나갔는데 앱은 모르는 상황 → 서버 멱등성이 필요한 이유)
 */
class FakeNetwork(private val latencyMs: Long = 500) {

    @Volatile
    var loseNextResponse: Boolean = false

    suspend fun <T> call(
        label: String,
        trace: Trace,
        injectable: Boolean = false,
        block: suspend () -> T,
    ): T {
        trace("[앱→서버] $label")
        delay(latencyMs)
        val result = block()
        if (injectable && loseNextResponse) {
            loseNextResponse = false
            trace("[네트워크] 서버는 처리를 마쳤지만 응답이 유실됨")
            throw NetworkException("서버 응답을 받지 못했습니다")
        }
        return result
    }
}
