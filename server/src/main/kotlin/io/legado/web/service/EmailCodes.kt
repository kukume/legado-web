package io.legado.web.service

import io.legado.web.auth.BadRequestException
import io.legado.web.auth.TooManyRequestsException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * 邮件验证码：6 位数字，10 分钟有效，输错 [MAX_ATTEMPTS] 次失效，只能用一次。保存在内存里，重启后需要重新获取。
 *
 * 获取验证码时同时返回一个随机的 ticket，提交验证码时一起带上：别人不知道 ticket，猜不了验证码，也不能故意输错让它失效
 */
class EmailCodes(private val now: () -> Long = System::currentTimeMillis) {

    enum class Purpose { BIND, RESET }

    /** [userId] 为 null：账号不存在，或没有绑定邮箱。照样发 ticket，验证码怎么填都是错的，外面看不出区别 */
    class Entry(val purpose: Purpose, val userId: Long?, val email: String, val code: String, val expiresAt: Long) {
        internal var attempts = 0
    }

    class Issued(val ticket: String, val code: String)

    private val random = SecureRandom()
    private val entries = HashMap<String, Entry>()
    private val sends = HashMap<String, MutableList<Long>>()

    @Synchronized
    fun issue(purpose: Purpose, userId: Long?, email: String): Issued {
        val t = now()
        entries.values.removeIf { it.expiresAt <= t }
        // 同一个用户只有最新的验证码有效：否则多次获取可以增加猜的次数
        if (userId != null) entries.values.removeIf { it.userId == userId && it.purpose == purpose }
        val ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(24).also(random::nextBytes))
        val code = "%06d".format(random.nextInt(1_000_000))
        entries[ticket] = Entry(purpose, userId, email, code, t + TTL_MS)
        return Issued(ticket, code)
    }

    /** 核对并作废验证码。[userId] 不为空时还要求是这个用户自己获取的 */
    @Synchronized
    fun consume(purpose: Purpose, ticket: String, code: String, userId: Long? = null): Entry {
        val e = entries[ticket]?.takeIf { it.purpose == purpose && it.expiresAt > now() && (userId == null || it.userId == userId) }
            ?: throw BadRequestException("验证码已失效，请重新获取")
        if (e.userId == null || !MessageDigest.isEqual(e.code.toByteArray(), code.trim().toByteArray())) {
            if (++e.attempts >= MAX_ATTEMPTS) {
                entries.remove(ticket)
                throw BadRequestException("验证码已失效，请重新获取")
            }
            throw BadRequestException("验证码错误")
        }
        entries.remove(ticket)
        return e
    }

    /** 记录一次发送；[key] 在 [intervalMs] 内发过，或一小时内超过 [maxPerHour] 次时返回还要等的秒数，否则返回 0 */
    @Synchronized
    fun acquire(key: String, maxPerHour: Int, intervalMs: Long = 0): Long {
        val t = now()
        if (sends.size > 1000) sends.values.removeIf { it.last() <= t - HOUR_MS }
        val list = sends.getOrPut(key) { mutableListOf() }
        list.removeIf { it <= t - HOUR_MS }
        val until = maxOf(
            list.lastOrNull()?.plus(intervalMs) ?: 0,
            if (list.size >= maxPerHour) list[list.size - maxPerHour] + HOUR_MS else 0,
        )
        if (until > t) return (until - t + 999) / 1000
        list += t
        return 0
    }

    fun requireAcquire(key: String, maxPerHour: Int, intervalMs: Long = 0) {
        val left = acquire(key, maxPerHour, intervalMs)
        if (left > 0) throw TooManyRequestsException("获取验证码太频繁，请 $left 秒后再试")
    }

    companion object {
        const val TTL_MS = 10 * 60 * 1000L
        const val MAX_ATTEMPTS = 5
        private const val HOUR_MS = 60 * 60 * 1000L
    }
}
