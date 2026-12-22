package io.legado.web.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext

/**
 * 相同 key 的并发调用只执行一次，结果共用。
 * 执行不依附于任何一个调用方：其中一个被取消（如用户切换了章节）不影响其他等待的，全部取消后才停止执行。
 */
class SharedCalls<K : Any, T> {

    private class Entry<T>(val deferred: Deferred<T>) {
        var waiters = 0
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val entries = HashMap<K, Entry<T>>()

    suspend fun run(key: K, block: suspend () -> T): T {
        // 保留第一个调用方的上下文（后台标记、标签页等），只去掉它的 Job
        val context = currentCoroutineContext().minusKey(Job) + Dispatchers.IO
        val entry = synchronized(entries) {
            val running = entries[key]?.takeIf { !it.deferred.isCompleted }
            (running ?: Entry(scope.async(context, CoroutineStart.LAZY) { block() }).also { entries[key] = it })
                .also { it.waiters++ }
        }
        try {
            return entry.deferred.await()
        } finally {
            synchronized(entries) {
                if (--entry.waiters == 0) {
                    if (entries[key] === entry) entries.remove(key)
                    entry.deferred.cancel()
                }
            }
        }
    }
}
