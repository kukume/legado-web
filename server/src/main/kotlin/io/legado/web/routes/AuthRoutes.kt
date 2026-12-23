package io.legado.web.routes

import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.legado.web.auth.AUTH_JWT
import io.legado.web.auth.BadRequestException
import io.legado.web.auth.JwtService
import io.legado.web.auth.LoginGuard
import io.legado.web.auth.requireAdmin
import io.legado.web.auth.user
import io.legado.web.i18n.Messages
import io.legado.web.service.CaptchaService
import io.legado.web.service.EmailAccountService
import io.legado.web.service.MailService
import io.legado.web.service.SettingService
import io.legado.web.service.UserDto
import io.legado.web.service.UserService

data class LoginRequest(val username: String = "", val password: String = "", val captchaToken: String? = null)
data class RegisterRequest(
    val username: String = "",
    val password: String = "",
    val inviteCode: String? = null,
    val captchaToken: String? = null,
)
data class ChangePasswordRequest(val oldPassword: String = "", val newPassword: String = "")
/** 忘记密码：account 是用户名或绑定的邮箱 */
data class ResetCodeRequest(val account: String = "", val captchaToken: String? = null)
data class ResetPasswordRequest(val ticket: String = "", val code: String = "", val newPassword: String = "")
data class EmailCodeRequest(val email: String = "", val password: String = "")
data class BindEmailRequest(val ticket: String = "", val code: String = "")
data class UnbindEmailRequest(val password: String = "")
/** 提交验证码时要一起带上的凭据 */
data class TicketResponse(val ticket: String)
data class MailTestRequest(
    val host: String = "", val port: String = "", val security: String = "",
    val username: String = "", val password: String = "", val from: String = "", val to: String = "",
)
data class AuthResponse(val token: String, val user: UserDto)
data class PublicConfig(
    val siteName: String,
    val registrationMode: String,
    val hasUsers: Boolean,
    /** 登录、注册需要的人机验证；null 表示不需要 */
    val captcha: CaptchaService.PublicCaptcha?,
    /** 是否可以用邮箱重置密码 */
    val passwordReset: Boolean,
)
data class MeResponse(
    val user: UserDto,
    val canAddSource: Boolean,
    /** 是否开启了 Z-Library 搜索下载功能（侧栏据此显示入口） */
    val zlibEnabled: Boolean,
    /** 是否开启了 AI 章节梗概、前情提要 */
    val aiEnabled: Boolean,
    /** 管理员是否开启了邮件（可以绑定邮箱） */
    val mailEnabled: Boolean,
)
data class CreateInviteRequest(val count: Int = 1, val maxUses: Int = 1, val expireDays: Int? = null, val note: String? = null)
data class UpdateInviteRequest(val disabled: Boolean = false)
data class AdminUserUpdate(
    val enabled: Boolean? = null,
    val password: String? = null,
    val canAddSource: Boolean? = null,
    /** 本地书籍总空间（MB），0 表示使用系统默认值 */
    val localBookQuotaMb: Int? = null,
)
data class AdminCreateUser(val username: String = "", val password: String = "")

/**
 * 设置页显示用的服务器信息（只读，不保存）：是否设置了浏览器；当前请求带有的客户端 IP 请求头
 * （说明前面有反向代理，提醒管理员选择客户端 IP 的来源）
 */
private fun serverInfo(call: io.ktor.server.application.ApplicationCall) = mapOf(
    "detectedIpHeaders" to SettingService.clientIpHeaders.filter { call.request.headers[it] != null }.joinToString(","),
    "browserAvailable" to (io.legado.app.help.engine.Engine.webViewProvider != null).toString(),
)

fun Route.authRoutes(
    userService: UserService,
    jwt: JwtService,
    settings: SettingService,
    captcha: CaptchaService,
    updates: io.legado.web.service.UpdateService,
    localBooks: io.legado.web.service.LocalBookService,
    ai: io.legado.web.service.AiService,
    userData: io.legado.web.service.UserDataService,
    mail: MailService,
) {
    val emailAccounts = EmailAccountService(userService, mail)
    val loginGuard = LoginGuard(settings)
    route("/api/auth") {
        get("/config") {
            call.respond(
                PublicConfig(
                    siteName = settings.get(SettingService.SITE_NAME),
                    registrationMode = settings.get(SettingService.REGISTRATION_MODE),
                    hasUsers = userService.hasUsers(),
                    captcha = captcha.publicConfig(),
                    passwordReset = mail.enabled,
                )
            )
        }
        post("/login") {
            val req = call.receive<LoginRequest>()
            loginGuard.checkLogin(call, req.username)
            captcha.verify(req.captchaToken)
            val u = try {
                userService.login(req.username, req.password)
            } catch (e: BadRequestException) {
                loginGuard.onLoginFailure(call, req.username)
                throw e
            }
            loginGuard.onLoginSuccess(call, req.username)
            call.respond(AuthResponse(jwt.createToken(u.id, u.username, u.role, u.tokenVersion), u))
        }
        post("/register") {
            val req = call.receive<RegisterRequest>()
            loginGuard.checkRegister(call)
            captcha.verify(req.captchaToken)
            val u = try {
                userService.register(req.username, req.password, req.inviteCode)
            } catch (e: BadRequestException) {
                loginGuard.onRegisterFailure(call)
                throw e
            }
            call.respond(AuthResponse(jwt.createToken(u.id, u.username, u.role, u.tokenVersion), u))
        }
        /** 忘记密码第一步：给账号绑定的邮箱发验证码。账号不存在时也一样返回 */
        post("/reset/code") {
            val req = call.receive<ResetCodeRequest>()
            loginGuard.checkRegister(call)
            captcha.verify(req.captchaToken)
            call.respond(TicketResponse(emailAccounts.requestReset(req.account, loginGuard.clientIp(call), Messages.langOf(call))))
        }
        /** 第二步：核对验证码，设置新密码，并直接登录 */
        post("/reset") {
            val req = call.receive<ResetPasswordRequest>()
            loginGuard.checkRegister(call)
            userService.checkNewPassword(req.newPassword)
            val u = try {
                emailAccounts.reset(req.ticket, req.code, req.newPassword)
            } catch (e: BadRequestException) {
                loginGuard.onRegisterFailure(call)
                throw e
            }
            // 之前输错密码的锁定一并解除
            loginGuard.onLoginSuccess(call, u.username)
            call.respond(AuthResponse(jwt.createToken(u.id, u.username, u.role, u.tokenVersion), u))
        }
        authenticate(AUTH_JWT) {
            /** 换绑、解绑邮箱要核对登录密码（邮箱可以重置密码），和登录一样限制失败次数 */
            suspend fun checkPassword(call: ApplicationCall, password: String): UserDto {
                val u = userService.get(call.user.id)
                loginGuard.checkLogin(call, u.username)
                try {
                    userService.verifyPassword(u.id, password)
                } catch (e: BadRequestException) {
                    loginGuard.onLoginFailure(call, u.username)
                    throw e
                }
                loginGuard.onLoginSuccess(call, u.username)
                return u
            }
            post("/email/code") {
                val req = call.receive<EmailCodeRequest>()
                val u = checkPassword(call, req.password)
                call.respond(TicketResponse(emailAccounts.requestBind(u, req.email, Messages.langOf(call))))
            }
            post("/email") {
                val req = call.receive<BindEmailRequest>()
                call.respond(emailAccounts.bind(call.user.id, req.ticket, req.code))
            }
            post("/email/unbind") {
                val u = checkPassword(call, call.receive<UnbindEmailRequest>().password)
                call.respond(userService.setEmail(u.id, null))
            }
            get("/me") {
                val u = userService.get(call.user.id)
                call.respond(
                    MeResponse(
                        user = u,
                        canAddSource = u.role == "admin" || u.canAddSource ||
                            settings.getBool(SettingService.ALLOW_USER_SOURCES),
                        zlibEnabled = settings.getBool(SettingService.ZLIB_ENABLED),
                        aiEnabled = ai.enabled,
                        mailEnabled = mail.enabled,
                    )
                )
            }
            post("/password") {
                val req = call.receive<ChangePasswordRequest>()
                val u = userService.changePassword(call.user.id, req.oldPassword, req.newPassword)
                call.respond(AuthResponse(jwt.createToken(u.id, u.username, u.role, u.tokenVersion), u))
            }
        }
    }

    authenticate(AUTH_JWT) {
        // 邀请码：只有管理员可以生成和管理
        route("/api/invites") {
            get {
                call.requireAdmin()
                call.respond(userService.listInvites(null))
            }
            post {
                val admin = call.requireAdmin()
                val req = call.receive<CreateInviteRequest>()
                call.respond(userService.createInvites(admin.id, req.count, req.maxUses, req.expireDays, req.note))
            }
            patch("/{id}") {
                call.requireAdmin()
                userService.updateInvite(call.longParam("id"), call.receive<UpdateInviteRequest>().disabled)
                call.respond(OkResponse())
            }
            delete("/{id}") {
                call.requireAdmin()
                userService.deleteInvite(call.longParam("id"))
                call.respond(OkResponse())
            }
        }

        route("/api/admin") {
            get("/users") {
                call.requireAdmin()
                val users = userService.list()
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    users.forEach { it.localBookUsedBytes = localBooks.usedBytes(it.id) }
                }
                call.respond(users)
            }
            post("/users") {
                call.requireAdmin()
                val req = call.receive<AdminCreateUser>()
                call.respond(userService.adminCreate(call.user.id, req.username, req.password))
            }
            patch("/users/{id}") {
                val admin = call.requireAdmin()
                val req = call.receive<AdminUserUpdate>()
                val id = call.longParam("id")
                val u = userService.adminUpdate(admin.id, id, req.enabled, req.password, req.canAddSource, req.localBookQuotaMb)
                u.localBookUsedBytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { localBooks.usedBytes(id) }
                call.respond(u)
            }
            delete("/users/{id}") {
                val admin = call.requireAdmin()
                val id = call.longParam("id")
                userService.delete(admin.id, id)
                userData.purge(id)
                call.respond(OkResponse())
            }
            get("/settings") {
                call.requireAdmin()
                call.respond(settings.all() + serverInfo(call))
            }
            put("/settings") {
                call.requireAdmin()
                settings.update(call.receive<Map<String, String>>())
                call.respond(settings.all() + serverInfo(call))
            }
            /** 当前版本（构建时间）和检查更新的结果；?auto=true 时（管理员打开网页）按需检查一次 */
            get("/update") {
                call.requireAdmin()
                if (call.request.queryParameters["auto"] == "true") {
                    call.respond(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { updates.checkIfStale() })
                } else {
                    call.respond(updates.status())
                }
            }
            /** 立即检查更新 */
            post("/update/check") {
                call.requireAdmin()
                if (updates.buildTime == null) throw io.legado.web.auth.BadRequestException("开发版没有构建时间，无法检查更新")
                call.respond(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { updates.check() })
            }
            /** 用表单里的设置发一封测试邮件 */
            post("/mail/test") {
                call.requireAdmin()
                val r = call.receive<MailTestRequest>()
                mail.test(r.host, r.port, r.security, r.username, r.password, r.from, r.to, Messages.langOf(call))
                call.respond(OkResponse())
            }
            /** 测试浏览器调试地址：能连上时返回浏览器版本 */
            post("/browser/test") {
                call.requireAdmin()
                val cdp = call.receive<Map<String, String>>()["cdp"]?.trim().orEmpty()
                if (cdp.isEmpty()) throw io.legado.web.auth.BadRequestException("请填写浏览器调试地址")
                val info = try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { io.legado.web.webview.RemoteCdp.version(cdp) }
                } catch (e: Exception) {
                    throw io.legado.web.auth.BadRequestException("连接失败：${e.message ?: e.javaClass.simpleName}")
                }
                call.respond(mapOf("browser" to (info["Browser"] ?: ""), "userAgent" to (info["User-Agent"] ?: "")))
            }
        }
    }
}
