package io.legado.web.routes

import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.legado.app.exception.NoStackTraceException
import io.legado.web.auth.AUTH_JWT
import io.legado.web.auth.BadRequestException
import io.legado.web.auth.ForbiddenException
import io.legado.web.auth.NotFoundException
import io.legado.web.auth.TooManyRequestsException
import io.legado.web.auth.requireAdmin
import io.legado.web.auth.user
import io.legado.web.i18n.Messages
import io.legado.web.service.AiEvent
import io.legado.web.service.AiService
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.seconds

private val log = LoggerFactory.getLogger("legado.web.ai")

data class AiTestRequest(val baseUrl: String = "", val apiKey: String = "", val model: String = "")

/**
 * AI 总结，都是边生成边返回（NDJSON：progress / delta / done / error，ping 为保持连接）。?refresh=true 时重新生成。
 * - POST /api/shelf/{id}/ai/summary/{index}  第 index 章的梗概
 * - POST /api/shelf/{id}/ai/recap/{index}    第 index 章之前几章的前情提要
 * - POST /api/admin/ai/test                  管理员测试接口
 */
fun Route.aiRoutes(service: AiService) {
    authenticate(AUTH_JWT) {
        post("/api/shelf/{id}/ai/summary/{index}") {
            val id = call.longParam("id")
            val index = call.intParam("index")
            call.respondAi { refresh, emit -> service.chapterSummary(call.user, id, index, Messages.langOf(call), refresh, emit) }
        }
        post("/api/shelf/{id}/ai/recap/{index}") {
            val id = call.longParam("id")
            val index = call.intParam("index")
            call.respondAi { refresh, emit -> service.recap(call.user, id, index, Messages.langOf(call), refresh, emit) }
        }
        post("/api/admin/ai/test") {
            call.requireAdmin()
            val req = call.receive<AiTestRequest>()
            call.respond(mapOf("reply" to service.test(req.baseUrl, req.apiKey, req.model)))
        }
    }
}

private suspend fun ApplicationCall.respondAi(block: suspend (refresh: Boolean, emit: suspend (AiEvent) -> Unit) -> Unit) {
    val refresh = request.queryParameters["refresh"] == "true"
    respondNdjson { emit ->
        coroutineScope {
            // 定时发一行：避免反向代理因为长时间没有数据而断开；用户关掉面板后也能及时发现，停止生成
            val ping = launch {
                while (true) {
                    emit(mapOf("type" to "ping"))
                    delay(5.seconds)
                }
            }
            try {
                block(refresh, emit)
            } catch (e: Exception) {
                // 已经开始返回数据，出错时不能再改状态码，作为最后一行返回
                currentCoroutineContext().ensureActive()
                emit(mapOf("type" to "error", "message" to Messages.translate(this@respondAi, messageOf(e))))
            } finally {
                ping.cancel()
            }
        }
    }
}

private fun messageOf(e: Exception): String = when (e) {
    is BadRequestException, is NotFoundException, is ForbiddenException, is TooManyRequestsException, is NoStackTraceException ->
        e.message ?: "生成失败"
    is TimeoutCancellationException -> "书源响应超时"
    is java.io.IOException -> "网络错误: ${e.message}"
    else -> {
        log.warn("AI 总结失败: {}", e.toString(), e)
        "生成失败"
    }
}
