package io.legado.web.service

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.legado.web.auth.BadRequestException
import io.legado.web.routes.compactGson
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

/** AI 接口出错。说明里可能有接口地址等信息，只给管理员看（见 AiService） */
class AiException(msg: String) : RuntimeException(msg)

data class AiConfig(val baseUrl: String, val apiKey: String, val model: String)

/**
 * OpenAI 兼容接口（POST …/chat/completions，流式）的客户端。
 * 地址由管理员填写，可以是内网的（如本机的 Ollama），不经过书源用的内网防护
 */
object AiClient {

    /** [complete] 为 false 表示模型因长度限制没有写完 */
    data class Reply(val text: String, val complete: Boolean)

    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            // 思考型模型开始输出前可能安静很久
            .readTimeout(180, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.MINUTES)
            .followRedirects(false)
            .build()
    }

    fun checkBaseUrl(url: String) {
        val uri = runCatching { URI(url.trim()) }.getOrNull()
        if (uri == null || (uri.scheme != "http" && uri.scheme != "https") || uri.host.isNullOrBlank()) {
            throw BadRequestException("AI 接口地址无效，应以 http:// 或 https:// 开头")
        }
    }

    /** 可以填到 /v1 为止，也可以填完整的 …/chat/completions */
    fun endpoint(baseUrl: String): String {
        val u = baseUrl.trim().trimEnd('/')
        return if (u.endsWith("/chat/completions")) u else "$u/chat/completions"
    }

    /** 去掉部分模型写在正文开头的思考过程（<think>…</think>），还没写完时返回空 */
    fun visible(raw: String): String {
        val s = raw.trimStart()
        if (s.startsWith("<think>")) {
            val end = s.indexOf("</think>")
            return if (end < 0) "" else s.substring(end + "</think>".length).trimStart()
        }
        return if ("<think>".startsWith(s)) "" else s
    }

    /**
     * 发出一次对话，[onDelta] 收到新增的文字。协程取消时（用户关掉了面板）立即断开，不再继续生成
     */
    suspend fun chat(config: AiConfig, system: String, user: String, onDelta: suspend (String) -> Unit = {}): Reply = coroutineScope {
        val body = compactGson.toJson(
            mapOf(
                "model" to config.model,
                "stream" to true,
                "messages" to listOf(
                    mapOf("role" to "system", "content" to system),
                    mapOf("role" to "user", "content" to user),
                ),
            ),
        )
        val request = Request.Builder().url(endpoint(config.baseUrl))
            .header("Accept", "text/event-stream")
            .apply { if (config.apiKey.isNotEmpty()) header("Authorization", "Bearer ${config.apiKey}") }
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val call = http.newCall(request)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            withContext(Dispatchers.IO) {
                val response = try {
                    call.execute()
                } catch (e: IOException) {
                    ensureActive()
                    throw AiException("连接 AI 接口失败：${e.message ?: e.javaClass.simpleName}")
                }
                response.use { read(it, onDelta) }
            }
        } finally {
            watcher.cancel()
        }
    }

    private suspend fun read(response: Response, onDelta: suspend (String) -> Unit): Reply {
        if (!response.isSuccessful) throw failure(response)
        val raw = StringBuilder()
        var sent = 0
        var finish: String? = null

        suspend fun accept(json: JsonObject) {
            errorOf(json)?.let { throw AiException("AI 接口返回错误：$it") }
            val choice = json.get("choices")?.takeIf { it.isJsonArray }?.asJsonArray?.firstOrNull()?.asJsonObject ?: return
            choice.get("finish_reason")?.takeIf { it.isJsonPrimitive }?.let { finish = it.asString }
            // 流式在 delta 里，不支持流式的接口在 message 里
            val message = (choice.get("delta") ?: choice.get("message"))?.takeIf { it.isJsonObject }?.asJsonObject ?: return
            val text = message.get("content")?.takeIf { it.isJsonPrimitive }?.asString ?: return
            raw.append(text)
            val shown = visible(raw.toString())
            if (shown.length > sent) {
                val delta = shown.substring(sent)
                sent = shown.length
                onDelta(delta)
            }
        }

        val source = response.body.source()
        if (response.header("Content-Type").orEmpty().contains("application/json")) {
            accept(readIo { parse(source.readUtf8()) } ?: throw AiException("AI 接口返回的内容无法识别，请检查接口地址"))
        } else {
            while (true) {
                val line = readIo { source.readUtf8Line() } ?: break
                if (!line.startsWith("data:")) continue
                val data = line.substring(5).trim()
                if (data == "[DONE]") break
                accept(parse(data) ?: continue)
            }
        }
        if (finish == "content_filter") throw AiException("AI 服务商拒绝处理这段内容")
        val text = visible(raw.toString()).trim()
        if (text.isEmpty()) throw AiException("AI 没有返回内容，请检查接口地址和模型名称")
        return Reply(text, finish != "length")
    }

    private suspend fun <T> readIo(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        kotlin.coroutines.coroutineContext.ensureActive()
        throw AiException("AI 接口连接中断：${e.message ?: e.javaClass.simpleName}")
    }

    private fun parse(text: String): JsonObject? =
        runCatching { JsonParser.parseString(text).takeIf { it.isJsonObject }?.asJsonObject }.getOrNull()

    /** 错误说明：{"error":{"message":"…"}} 或 {"error":"…"} */
    private fun errorOf(json: JsonObject?): String? {
        val e = json?.get("error")?.takeUnless { it.isJsonNull } ?: return null
        val msg = if (e.isJsonObject) e.asJsonObject.get("message")?.takeIf { it.isJsonPrimitive }?.asString else e.takeIf { it.isJsonPrimitive }?.asString
        return (msg ?: e.toString()).take(300)
    }

    private fun failure(response: Response): AiException {
        val detail = errorOf(runCatching { parse(response.peekBody(64 * 1024).string()) }.getOrNull())
        return AiException(
            when (response.code) {
                401, 403 -> "AI 接口拒绝访问，请检查密钥（HTTP ${response.code}）"
                404 -> "AI 接口地址或模型不存在（HTTP 404），地址通常以 /v1 结尾"
                429 -> "AI 接口请求过多或额度不足，请稍后再试"
                else -> if (detail != null) "AI 接口返回错误：$detail" else "AI 接口返回错误：HTTP ${response.code}"
            },
        )
    }
}
