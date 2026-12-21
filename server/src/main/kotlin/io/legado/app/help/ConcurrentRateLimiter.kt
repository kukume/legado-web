package io.legado.app.help

import io.legado.app.data.entities.BaseSource
import io.legado.app.exception.ConcurrentException
import io.legado.app.model.analyzeRule.AnalyzeUrl.ConcurrentRecord
import com.script.rhino.rhinoContextOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds

class ConcurrentRateLimiter(source: BaseSource?) {

    companion object {
        val concurrentRecordMap = ConcurrentHashMap<String, ConcurrentRecord>()

        /** 等上一个请求结束时，每隔多久看一次 */
        private const val RUNNING_POLL_MS = 20L

        /** 上一个请求超过这么久还没结束（比如卡住了），不再等它 */
        private const val MAX_RUNNING_MS = 60_000L
        /**
         * 更新并发率
         */
        fun updateConcurrentRate(key: String, concurrentRate: String) {
            concurrentRecordMap.compute(key) { _, record ->
                try {
                    val rateIndex = concurrentRate.indexOf("/")
                    when {
                        rateIndex > 0 -> {
                            val accessLimit = concurrentRate.take(rateIndex).toInt()
                            val interval = concurrentRate.substring(rateIndex + 1).toInt()
                            if (accessLimit <= 0 || interval <= 0) throw NumberFormatException()
                            ConcurrentRecord(
                                record?.time ?: System.currentTimeMillis(),
                                accessLimit,
                                interval,
                                record?.frequency ?: 0,
                                record?.running ?: 0,
                                record?.foregroundWaiting ?: 0
                            )
                        }
                        concurrentRate.toInt() > 0 -> {
                            ConcurrentRecord(
                                record?.time ?: System.currentTimeMillis(),
                                1,
                                concurrentRate.toInt(),
                                record?.frequency ?: 0,
                                record?.running ?: 0,
                                record?.foregroundWaiting ?: 0
                            )
                        }
                        else -> record
                    }
                } catch (_: NumberFormatException) {
                    record
                }
            }
        }
    }

    private val concurrentRate = source?.concurrentRate
    private val key = source?.getKey()

    /**
     * 开始访问,并发判断
     *
     * [track] 为 true 时记下这次请求，结束时要调用 [finish]。
     * 间隔模式（每次只允许 1 个）下，上一个请求结束前不放行下一个，并且间隔从上一个请求结束时算起：
     * 只按发出时间算的话，前一个请求连接慢、后一个连接快（复用了连接），两个请求到达网站的间隔会小于设定值
     */
    @Throws(ConcurrentException::class)
    private fun fetchStart(track: Boolean, background: Boolean): ConcurrentRecord? {
        if (concurrentRate.isNullOrEmpty() || concurrentRate == "0") {
            return null
        }
        val key = key ?: return null
        var isNewRecord = false
        val fetchRecord = concurrentRecordMap.computeIfAbsent(key) {
            isNewRecord = true
            val rateIndex = concurrentRate.indexOf("/")
            if (rateIndex > 0) {
                val accessLimit = concurrentRate.take(rateIndex).toIntOrNull() ?: 1
                val interval = concurrentRate.substring(rateIndex + 1).toIntOrNull() ?: 0
                ConcurrentRecord(System.currentTimeMillis(), accessLimit, interval, 1, if (track && accessLimit <= 1) 1 else 0)
            }
            else {
                ConcurrentRecord(System.currentTimeMillis(),1,concurrentRate.toIntOrNull() ?: 0, 1, if (track) 1 else 0)
            }
        }
        if (isNewRecord) return fetchRecord
        val waitTime: Long = synchronized(fetchRecord) {
            val nowTime = System.currentTimeMillis()
            if (background && fetchRecord.foregroundWaiting > 0) {
                //有读者正在等的请求在排队,后台请求让它先走
                return@synchronized RUNNING_POLL_MS
            }
            val serial = fetchRecord.accessLimit <= 1
            if (serial && fetchRecord.running > 0 && nowTime - fetchRecord.time < MAX_RUNNING_MS) {
                //上一个请求还没结束,结束后才知道从什么时候开始算间隔
                return@synchronized RUNNING_POLL_MS
            }
            //并发控制为 次数/毫秒 , 非并发实际为1/毫秒
            val nextTime = fetchRecord.time + fetchRecord.interval.toLong()
            if (nowTime >= nextTime) {
                //已经过了限制时间,重置开始时间
                fetchRecord.time = nowTime
                fetchRecord.frequency = 1
            } else if (fetchRecord.frequency < fetchRecord.accessLimit) {
                fetchRecord.frequency ++
            } else {
                return@synchronized nextTime - nowTime
            }
            if (track && serial) fetchRecord.running = 1
            0
        }
        if (waitTime > 0) {
            throw ConcurrentException(
                "根据并发率还需等待${waitTime}毫秒才可以访问",
                waitTime = waitTime
            )
        }
        return fetchRecord
    }

    /** 请求结束：间隔模式下从现在开始重新计时 */
    @PublishedApi
    internal fun finish(record: ConcurrentRecord?) {
        record ?: return
        synchronized(record) {
            if (record.running > 0) {
                record.running = 0
                record.time = maxOf(record.time, System.currentTimeMillis())
            }
        }
    }

    /**
     * 获取并发记录，若处于并发限制状态下则会等待
     */
    suspend fun getConcurrentRecord(): ConcurrentRecord? = acquire(false)

    @PublishedApi
    internal suspend fun acquire(track: Boolean): ConcurrentRecord? {
        val background = currentCoroutineContext()[BackgroundRequest] != null
        var waiting: ConcurrentRecord? = null
        try {
            while (true) {
                try {
                    return fetchStart(track, background)
                } catch (e: ConcurrentException) {
                    if (!background && waiting == null) waiting = markWaiting()
                    delay(e.waitTime.milliseconds)
                }
            }
        } finally {
            waiting?.let { unmarkWaiting(it) }
        }
    }

    fun getConcurrentRecordBlocking(): ConcurrentRecord? = acquireBlocking(false)

    @PublishedApi
    internal fun acquireBlocking(track: Boolean): ConcurrentRecord? {
        // js 里的 java.get / post 等：从执行脚本的协程判断是不是后台请求
        val background = rhinoContextOrNull?.coroutineContext?.get(BackgroundRequest) != null
        var waiting: ConcurrentRecord? = null
        try {
            while (true) {
                try {
                    return fetchStart(track, background)
                } catch (e: ConcurrentException) {
                    if (!background && waiting == null) waiting = markWaiting()
                    Thread.sleep(e.waitTime)
                }
            }
        } finally {
            waiting?.let { unmarkWaiting(it) }
        }
    }

    /** 前台请求开始排队：后台请求暂停放行，直到它拿到名额 */
    private fun markWaiting(): ConcurrentRecord? {
        val record = key?.let { concurrentRecordMap[it] } ?: return null
        synchronized(record) { record.foregroundWaiting++ }
        return record
    }

    private fun unmarkWaiting(record: ConcurrentRecord) {
        synchronized(record) { if (record.foregroundWaiting > 0) record.foregroundWaiting-- }
    }

    suspend inline fun <T> withLimit(block: () -> T): T {
        val record = acquire(true)
        try {
            return block()
        } finally {
            finish(record)
        }
    }

    inline fun <T> withLimitBlocking(block: () -> T): T {
        val record = acquireBlocking(true)
        try {
            return block()
        } finally {
            finish(record)
        }
    }

}
