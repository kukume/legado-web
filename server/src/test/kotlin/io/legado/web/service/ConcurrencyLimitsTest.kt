package io.legado.web.service

import io.legado.app.help.BackgroundRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class ConcurrencyLimitsTest {

    @Test
    fun cancellingOneCallerKeepsTheOther() = runBlocking {
        val calls = SharedCalls<String, String>()
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val runs = AtomicInteger()
        suspend fun load() = calls.run("a") { runs.incrementAndGet(); started.complete(Unit); finish.await(); "text" }
        val first = async { load() }
        withTimeout(5_000) { started.await() }
        val second = async { load() }
        delay(100)
        first.cancelAndJoin()
        finish.complete(Unit)
        assertEquals("text", withTimeout(5_000) { second.await() })
        assertEquals(1, runs.get())
        // 完成后不保留结果，下次重新执行
        assertEquals("text", load())
        assertEquals(2, runs.get())
    }

    @Test
    fun stopsWhenEveryCallerIsGone() = runBlocking {
        val calls = SharedCalls<String, String>()
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val only = async { calls.run("a") { started.complete(Unit); try { CompletableDeferred<String>().await() } finally { stopped.complete(Unit) } } }
        withTimeout(5_000) { started.await() }
        only.cancelAndJoin()
        withTimeout(5_000) { stopped.await() }
        assertEquals("new", withTimeout(5_000) { calls.run("a") { "new" } })
    }

    @Test
    fun passesFailureAndContext() = runBlocking {
        val calls = SharedCalls<String, String>()
        supervisorScope { assertFailsWith<IllegalStateException> { calls.run("a") { error("x") } } }
        withContext(BackgroundRequest) {
            calls.run("a") { assertNotNull(currentCoroutineContext()[BackgroundRequest]); "ok" }
        }
        Unit
    }

    @Test
    fun usersTakeTurns() = runBlocking {
        val q = FairQueue<String>()
        listOf("a1", "a2", "a3").forEach { q.add(1, it) }
        q.add(2, "b1")
        assertEquals(listOf("a1", "b1", "a2", "a3"), List(4) { withTimeout(5_000) { q.take() } })
        q.add(2, "b2")
        assertEquals("b2", withTimeout(5_000) { q.take() })
    }

    @Test
    fun slotsArePerUser() {
        val s = UserSlots<Long>(2)
        assertEquals(UserSlots.Result.OK, s.acquire(1, 10))
        assertEquals(UserSlots.Result.RUNNING, s.acquire(1, 10))
        assertEquals(UserSlots.Result.OK, s.acquire(1, 11))
        assertEquals(UserSlots.Result.FULL, s.acquire(1, 12))
        assertEquals(UserSlots.Result.OK, s.acquire(2, 12))
        s.release(1, 10)
        assertEquals(UserSlots.Result.OK, s.acquire(1, 12))
    }
}
