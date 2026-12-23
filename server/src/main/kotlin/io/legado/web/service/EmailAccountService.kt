package io.legado.web.service

import io.legado.web.auth.BadRequestException
import io.legado.web.i18n.Messages
import io.legado.web.service.EmailCodes.Purpose
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory

/** 用户绑定邮箱、用邮箱重置密码 */
class EmailAccountService(private val users: UserService, private val mail: MailService) {

    private val log = LoggerFactory.getLogger(EmailAccountService::class.java)
    private val codes = EmailCodes()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val enabled get() = mail.enabled

    private fun requireEnabled() {
        if (!enabled) throw BadRequestException("管理员没有开启邮件功能")
    }

    /** 给要绑定的邮箱发验证码，返回 ticket。调用前已经核对过登录密码 */
    suspend fun requestBind(user: UserDto, email: String, lang: Messages.Lang): String {
        requireEnabled()
        val address = MailService.normalizeEmail(email)
        if (address == user.email) throw BadRequestException("已经绑定了这个邮箱")
        codes.requireAcquire("bind:${user.id}", PER_HOUR, INTERVAL_MS)
        codes.requireAcquire("to:$address", PER_HOUR)
        val issued = codes.issue(Purpose.BIND, user.id, address)
        try {
            mail.send(address, MailTemplates.bindCode(user.username, issued.code), lang)
        } catch (_: MailException) {
            // 具体原因在日志里，可能含有发信服务器的信息，不给普通用户看
            throw BadRequestException("邮件发送失败，请检查邮箱地址，或联系管理员")
        }
        return issued.ticket
    }

    suspend fun bind(userId: Long, ticket: String, code: String): UserDto {
        val e = codes.consume(Purpose.BIND, ticket, code, userId)
        return users.setEmail(userId, e.email)
    }

    /**
     * 申请重置密码，[account] 是用户名或邮箱。不管账号存不存在、有没有绑定邮箱都一样返回，
     * 邮件在后台发送（失败只记日志），从结果和耗时都看不出账号是否存在
     */
    suspend fun requestReset(account: String, ip: String, lang: Messages.Lang): String {
        requireEnabled()
        val name = account.trim()
        if (name.isEmpty() || name.length > 254) throw BadRequestException("请填写用户名或邮箱")
        codes.requireAcquire("ip:$ip", IP_PER_HOUR)
        codes.requireAcquire("account:${name.lowercase()}", PER_HOUR, INTERVAL_MS)
        val user = users.findByAccount(name)?.takeIf { it.enabled && it.email != null }
        val address = user?.email
        // 用户名和邮箱是同一个账号，合起来也不能超过次数；这时不报错，否则能看出账号存在
        if (address == null || codes.acquire("user:${user.id}", PER_HOUR) > 0) return codes.issue(Purpose.RESET, null, "").ticket
        val issued = codes.issue(Purpose.RESET, user.id, address)
        scope.launch {
            try {
                mail.send(address, MailTemplates.resetCode(user.username, issued.code), lang)
            } catch (e: Exception) {
                log.warn("重置密码的邮件发送失败（用户 {}）：{}", user.id, e.message)
            }
        }
        return issued.ticket
    }

    suspend fun reset(ticket: String, code: String, newPassword: String): UserDto {
        // 先检查密码，免得验证码用掉了密码却不合格
        users.checkNewPassword(newPassword)
        val e = codes.consume(Purpose.RESET, ticket, code)
        return users.resetPassword(e.userId!!, e.email, newPassword)
    }

    private companion object {
        const val PER_HOUR = 5
        const val IP_PER_HOUR = 20
        const val INTERVAL_MS = 60_000L
    }
}
