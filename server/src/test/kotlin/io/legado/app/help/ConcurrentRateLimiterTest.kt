package io.legado.app.help

import io.legado.app.data.entities.BookSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.util.Collections
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertTrue

class ConcurrentRateLimiterTest {

    private fun source(rate: String) =
        BookSource(bookSourceUrl = "test://${UUID.randomUUID()}", concurrentRate = rate)

    /** 模拟网络：请求发出后过 [latency] 毫秒才到达网站，再过 [rest] 毫秒结束 */
    private suspend fun request(limiter: ConcurrentRateLimiter, arrivals: MutableList<Long>, latency: Long, rest: Long) =
        limiter.withLimit {
            delay(latency)
            arrivals += System.currentTimeMillis()
            delay(rest)
        }

    private fun gaps(arrivals: List<Long>) = arrivals.sorted().zipWithNext { a, b -> b - a }

    @Test
    fun intervalCountsFromArrivalNotFromSending() = runBlocking(Dispatchers.Default) {
        val limiter = ConcurrentRateLimiter(source("300"))
        val arrivals = Collections.synchronizedList(mutableListOf<Long>())
        // 前一个连接慢、后一个连接快：只按发出时间算，到达间隔会只有 300 - 150 毫秒
        (0 until 6).map { i ->
            async { request(limiter, arrivals, if (i % 2 == 0) 150 else 0, 20) }
        }.awaitAll()
        val gaps = gaps(arrivals)
        assertTrue(gaps.all { it >= 295 }, "到达间隔：$gaps")
    }

    @Test
    fun blockingCallsAlsoWait() {
        val limiter = ConcurrentRateLimiter(source("1/200"))
        val arrivals = Collections.synchronizedList(mutableListOf<Long>())
        val threads = (0 until 4).map { i ->
            Thread {
                limiter.withLimitBlocking {
                    Thread.sleep(if (i % 2 == 0) 100 else 0)
                    arrivals += System.currentTimeMillis()
                }
            }.apply { start() }
        }
        threads.forEach { it.join() }
        val gaps = gaps(arrivals)
        assertTrue(gaps.all { it >= 195 }, "到达间隔：$gaps")
    }

    @Test
    fun failedRequestStillReleases() = runBlocking {
        val limiter = ConcurrentRateLimiter(source("100"))
        runCatching { limiter.withLimit { error("boom") } }
        val start = System.currentTimeMillis()
        limiter.withLimit { }
        assertTrue(System.currentTimeMillis() - start < 1_000)
    }

    @Test
    fun countModeStillAllowsParallelRequests() = runBlocking(Dispatchers.Default) {
        val limiter = ConcurrentRateLimiter(source("3/1000"))
        val arrivals = Collections.synchronizedList(mutableListOf<Long>())
        val start = System.currentTimeMillis()
        (0 until 3).map { async { request(limiter, arrivals, 0, 300) } }.awaitAll()
        assertTrue(System.currentTimeMillis() - start < 700, "3 个请求应该同时进行")
    }

    @Test
    fun foregroundRequestsGoBeforeQueuedBackgroundOnes() = runBlocking(Dispatchers.Default) {
        val limiter = ConcurrentRateLimiter(source("150"))
        val order = Collections.synchronizedList(mutableListOf<String>())
        val bg = (1..4).map { i ->
            async(BackgroundRequest) { limiter.withLimit { order += "bg$i"; delay(10) } }
        }
        delay(60)
        val fg = async { limiter.withLimit { order += "fg" } }
        (bg + fg).awaitAll()
        // 第一个后台请求已经发出，前台请求排在其余后台请求前面
        assertTrue(order.indexOf("fg") == 1, "顺序：$order")
    }

    @Test
    fun backgroundRequestsStillRunWithoutForeground() = runBlocking(Dispatchers.Default) {
        val limiter = ConcurrentRateLimiter(source("50"))
        val start = System.currentTimeMillis()
        (1..3).map { async(BackgroundRequest) { limiter.withLimit { } } }.awaitAll()
        assertTrue(System.currentTimeMillis() - start < 2_000)
    }
}
