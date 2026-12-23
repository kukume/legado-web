package io.legado.web.service

import io.legado.web.auth.BadRequestException
import io.legado.web.i18n.Messages
import io.legado.web.security.SecretBox
import jakarta.activation.DataHandler
import jakarta.mail.AuthenticationFailedException
import jakarta.mail.Authenticator
import jakarta.mail.Message
import jakarta.mail.MessagingException
import jakarta.mail.PasswordAuthentication
import jakarta.mail.SendFailedException
import jakarta.mail.Session
import jakarta.mail.Transport
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import jakarta.mail.util.ByteArrayDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.util.Date
import java.util.Properties
import java.util.UUID

/** 发信服务器的设置。[security]：ssl（连接即加密，通常 465）、starttls（通常 587）、none（不加密，只适合内网） */
class SmtpConfig(
    val host: String,
    val port: Int,
    val security: String,
    val username: String,
    val password: String,
    /** 发件人地址，留空时用 [username] */
    from: String,
) {
    val from = from.ifBlank { username }.trim()
}

/** 发送失败，消息是给管理员看的具体原因 */
class MailException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** 用管理员在“系统设置”里填写的 SMTP 服务器发送邮件 */
class MailService(private val settings: SettingService) {

    val enabled: Boolean
        get() = settings.getBool(SettingService.SMTP_ENABLED) && settings.get(SettingService.SMTP_HOST).isNotBlank()

    suspend fun send(to: String, content: MailContent, lang: Messages.Lang) = send(savedConfig(), to, content, lang)

    /** 管理员测试：用表单里还没有保存的设置给 [to] 发一封测试邮件；密码是占位符时用已保存的 */
    suspend fun test(host: String, port: String, security: String, username: String, password: String, from: String, to: String, lang: Messages.Lang) {
        if (host.isBlank()) throw BadRequestException("请填写 SMTP 服务器")
        val address = normalizeEmail(to)
        checkSettings(host, port, security, from)
        try {
            val config = SmtpConfig(
                host.trim(), port.trim().toInt(), security, username.trim(),
                cleanPassword(if (password == SettingService.SECRET_MASK) savedPassword() else password), from,
            )
            send(config, address, MailTemplates.test(), lang)
        } catch (e: MailException) {
            throw BadRequestException(e.message.orEmpty())
        }
    }

    private fun savedPassword(): String {
        val saved = settings.get(SettingService.SMTP_PASSWORD).ifEmpty { return "" }
        return box.decrypt(saved) ?: throw MailException("SMTP 密码无法解密，请重新填写")
    }

    private fun savedConfig() = SmtpConfig(
        host = settings.get(SettingService.SMTP_HOST).trim(),
        port = settings.getInt(SettingService.SMTP_PORT),
        security = settings.get(SettingService.SMTP_SECURITY),
        username = settings.get(SettingService.SMTP_USERNAME).trim(),
        password = cleanPassword(savedPassword()),
        from = settings.get(SettingService.SMTP_FROM),
    )

    private suspend fun send(config: SmtpConfig, to: String, content: MailContent, lang: Messages.Lang) = withContext(Dispatchers.IO) {
        if (!emailRegex.matches(config.from)) throw MailException("请填写发件人地址")
        val session = session(config)
        try {
            Transport.send(message(session, config, to, content, lang))
        } catch (e: MessagingException) {
            log.warn("邮件发送失败 {}:{}: {}", config.host, config.port, e.toString())
            throw MailException(reason(config, e), e)
        }
    }

    private fun session(config: SmtpConfig): Session {
        val props = Properties().apply {
            put("mail.transport.protocol", "smtp")
            put("mail.smtp.host", config.host)
            put("mail.smtp.port", config.port.toString())
            put("mail.smtp.connectiontimeout", "10000")
            put("mail.smtp.timeout", "20000")
            put("mail.smtp.writetimeout", "20000")
            put("mail.smtp.ssl.checkserveridentity", "true")
            when (config.security) {
                "ssl" -> put("mail.smtp.ssl.enable", "true")
                "starttls" -> {
                    put("mail.smtp.starttls.enable", "true")
                    // 服务器不支持加密时直接失败，不能退回明文发送密码
                    put("mail.smtp.starttls.required", "true")
                }
            }
        }
        if (config.username.isEmpty()) return Session.getInstance(props)
        props["mail.smtp.auth"] = "true"
        return Session.getInstance(props, object : Authenticator() {
            override fun getPasswordAuthentication() = PasswordAuthentication(config.username, config.password)
        })
    }

    private fun message(session: Session, config: SmtpConfig, to: String, content: MailContent, lang: Messages.Lang): MimeMessage {
        val site = Messages.translate(settings.get(SettingService.SITE_NAME).replace(controlChars, " ").trim().ifEmpty { "阅读 Web" }, lang)
        val html = MimeBodyPart().apply { setContent(MailTemplates.html(content, site, lang), "text/html; charset=UTF-8") }
        val logo = MimeBodyPart().apply {
            dataHandler = DataHandler(ByteArrayDataSource(logoBytes, "image/png"))
            contentID = "<${MailTemplates.LOGO_CID}>"
            disposition = MimeBodyPart.INLINE
        }
        val related = MimeMultipart("related", html, logo)
        val text = MimeBodyPart().apply { setText(MailTemplates.text(content, site, lang), "UTF-8") }
        val message = object : MimeMessage(session) {
            // 默认的 Message-ID 带有服务器的主机名，换成发件人的域名
            override fun updateMessageID() = setHeader("Message-ID", "<${UUID.randomUUID()}@${config.from.substringAfter('@')}>")
        }
        return message.apply {
            setFrom(InternetAddress(config.from, site, "UTF-8"))
            setRecipient(Message.RecipientType.TO, InternetAddress(to))
            setSubject("[$site] ${Messages.translate(content.title, lang)}", "UTF-8")
            sentDate = Date()
            // 告诉对方的自动回复不要回信
            setHeader("Auto-Submitted", "auto-generated")
            setContent(MimeMultipart("alternative", text, MimeBodyPart().apply { setContent(related) }))
        }
    }

    private fun reason(config: SmtpConfig, e: MessagingException): String {
        // 真正的原因可能包在里层
        val chain = generateSequence<Throwable>(e) { (it as? MessagingException)?.nextException ?: it.cause }.take(6).toList()
        val detail = chain.last().let { it.message ?: it.javaClass.simpleName }.trim()
        return when {
            chain.any { it is AuthenticationFailedException } ->
                if (isOutlookPersonal(config.host)) "Outlook 个人邮箱已经不支持用密码发信，请换用其他邮箱"
                else "SMTP 用户名或密码错误：$detail"
            chain.any { it is SendFailedException } -> "收件地址或发件人地址被拒绝：$detail"
            chain.any { it is javax.net.ssl.SSLException } -> "加密连接失败，请检查端口和加密方式：$detail"
            else -> "连接 SMTP 服务器失败：$detail"
        }
    }

    companion object {
        private val log = LoggerFactory.getLogger(MailService::class.java)
        private val box = SecretBox("smtp")
        private val controlChars = Regex("\\p{Cntrl}+")
        private val emailRegex = Regex("^[A-Za-z0-9._%+\\-]+@(?:[A-Za-z0-9](?:[A-Za-z0-9\\-]*[A-Za-z0-9])?\\.)+[A-Za-z]{2,}$")
        private val hostRegex = Regex("^[A-Za-z0-9.:_\\-]+$")
        private val appPassword = Regex("^[a-z]{4}(?: [a-z]{4}){3}$")
        private val logoBytes by lazy { MailService::class.java.getResourceAsStream("/mail/logo.png")!!.use { it.readBytes() } }

        fun encryptPassword(plain: String) = box.encrypt(plain)

        /** 谷歌的应用专用密码显示成 4 组，复制过来带着空格 */
        internal fun cleanPassword(s: String): String = s.trim().let { if (appPassword.matches(it)) it.replace(" ", "") else it }

        internal fun isOutlookPersonal(host: String) = host.trim().lowercase() in setOf("smtp-mail.outlook.com", "smtp.live.com", "smtp.outlook.com")

        /** 统一成小写；格式不对时抛出 [BadRequestException] */
        fun normalizeEmail(email: String): String {
            val s = email.trim().lowercase()
            if (s.length > 254 || !emailRegex.matches(s)) throw BadRequestException("邮箱格式不正确")
            return s
        }

        fun checkSettings(host: String?, port: String?, security: String?, from: String?) {
            if (!host.isNullOrBlank() && !hostRegex.matches(host.trim())) throw BadRequestException("SMTP 服务器只填写主机名，如 smtp.example.com")
            if (port != null && port.trim().toIntOrNull() !in 1..65535) throw BadRequestException("SMTP 端口无效")
            if (security != null && security !in setOf("ssl", "starttls", "none")) throw BadRequestException("SMTP 加密方式无效")
            if (!from.isNullOrBlank() && !emailRegex.matches(from.trim())) throw BadRequestException("发件人地址格式不正确")
        }
    }
}
