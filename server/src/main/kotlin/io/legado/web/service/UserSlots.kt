package io.legado.web.service

/** 限制每个用户同时进行的后台任务数，同一个 [K]（如同一本书）不重复进行 */
class UserSlots<K : Any>(private val maxPerUser: Int) {

    enum class Result { OK, RUNNING, FULL }

    private val running = HashMap<Long, MutableSet<K>>()

    /** 返回 OK 时占用一个名额，结束后必须调用 [release] */
    @Synchronized
    fun acquire(userId: Long, key: K): Result {
        val mine = running[userId].orEmpty()
        if (key in mine) return Result.RUNNING
        if (mine.size >= maxPerUser) return Result.FULL
        running.getOrPut(userId) { HashSet() }.add(key)
        return Result.OK
    }

    @Synchronized
    fun release(userId: Long, key: K) {
        val mine = running[userId] ?: return
        mine.remove(key)
        if (mine.isEmpty()) running.remove(userId)
    }
}
