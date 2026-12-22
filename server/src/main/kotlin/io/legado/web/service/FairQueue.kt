package io.legado.web.service

import kotlinx.coroutines.channels.Channel

/** 按用户轮流取任务的队列：一个用户排了很多任务时，其他用户的任务不用等它们全部完成 */
class FairQueue<T : Any> {

    private val pending = LinkedHashMap<Long, ArrayDeque<T>>()
    private val signal = Channel<Unit>(Channel.UNLIMITED)

    fun add(userId: Long, task: T) {
        synchronized(pending) { pending.getOrPut(userId) { ArrayDeque() }.addLast(task) }
        signal.trySend(Unit)
    }

    /** 取下一个任务，没有时挂起等待 */
    suspend fun take(): T {
        signal.receive()
        return synchronized(pending) {
            val (userId, tasks) = pending.entries.first()
            val task = tasks.removeFirst()
            // 取过的用户排到最后
            pending.remove(userId)
            if (tasks.isNotEmpty()) pending[userId] = tasks
            task
        }
    }
}
