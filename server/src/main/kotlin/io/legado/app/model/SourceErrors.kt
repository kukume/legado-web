package io.legado.app.model

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.jayway.jsonpath.InvalidJsonException
import com.script.ScriptException
import io.legado.app.exception.ContentEmptyException
import io.legado.app.exception.NoStackTraceException
import io.legado.app.exception.TocEmptyException
import io.legado.app.help.http.StrResponse
import kotlinx.coroutines.CancellationException
import org.mozilla.javascript.JavaScriptException
import org.mozilla.javascript.RhinoException
import org.mozilla.javascript.WrappedException
import java.io.IOException

/** 书源出错时给读者看的原因：网站返回的错误、书源脚本 throw 的提示等，而不是固定的“内容为空” */
object SourceErrors {

    private const val MAX_LENGTH = 200

    /** 接口返回错误时常用的字段，按顺序取第一个有文字的 */
    private val messageKeys = listOf("message", "msg", "errmsg", "errMsg", "error_msg", "errorMessage", "error", "detail")

    /** 成功时也会带上的提示，不是错误 */
    private val successMessages = setOf("success", "succeed", "ok", "成功", "请求成功", "操作成功", "获取成功")

    /** 解析 [res]；没有解析出内容时，把原因换成网站返回的错误 */
    suspend fun <T> explain(res: StrResponse, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val site = siteError(res.code(), res.body)
        throw when {
            e is ContentEmptyException -> ContentEmptyException(site ?: "内容为空：${emptyReason(res.body)}")
            e is TocEmptyException -> TocEmptyException(site ?: "目录列表为空：${emptyReason(res.body)}")
            // 脚本自己 throw 的提示最准确
            e is ScriptException && thrownMessage(e) != null -> e
            // 出错页面不是规则预期的格式，解析时报的错没有意义
            res.code() >= 400 && site != null -> NoStackTraceException(site)
            e is InvalidJsonException -> NoStackTraceException(site ?: "书源返回的内容不是 JSON")
            else -> e
        }
    }

    private fun emptyReason(body: String?) = if (body.isNullOrBlank()) "网站没有返回任何内容" else "规则没有取到内容"

    /** 网站返回的错误：状态码和返回内容里的提示，都没有时为 null */
    internal fun siteError(code: Int, body: String?): String? {
        val message = bodyMessage(body)
        return when {
            code >= 400 && message != null -> "书源返回错误（HTTP $code）：$message"
            code >= 400 -> "书源返回错误（HTTP $code）"
            message != null -> "书源返回：$message"
            else -> null
        }
    }

    /** 返回内容是 JSON 对象时，取出里面的错误提示 */
    internal fun bodyMessage(body: String?): String? {
        val s = body?.trim() ?: return null
        if (!s.startsWith("{") || s.length > 64 * 1024) return null
        val json = runCatching { JsonParser.parseString(s).asJsonObject }.getOrNull() ?: return null
        return messageKeys.firstNotNullOfOrNull { key -> text(json.get(key)) }
    }

    private fun text(e: JsonElement?): String? = when {
        e == null -> null
        e.isJsonPrimitive && e.asJsonPrimitive.isString -> clean(e.asString).takeIf { it.isNotEmpty() && it.lowercase() !in successMessages }
        // {"error": {"message": "…"}}
        e.isJsonObject -> listOf("message", "msg").firstNotNullOfOrNull { k ->
            e.asJsonObject.get(k)?.takeIf { it.isJsonPrimitive }?.let(::text)
        }
        else -> null
    }

    private fun clean(s: String): String {
        val line = s.replace(Regex("<[^<>]*>"), " ").replace(Regex("\\s+"), " ").trim()
        return if (line.length > MAX_LENGTH) line.take(MAX_LENGTH) + "…" else line
    }

    /**
     * 书源脚本出错时的提示。脚本用 throw 给出的提示原样显示；其他错误只保留原因，
     * 不带出错位置的源码（公共书源的内容不能让其他用户看到，完整信息在书源调试里）
     */
    fun scriptMessage(e: ScriptException): String {
        thrownMessage(e)?.let { return it }
        return when (val cause = e.cause) {
            is ScriptException -> scriptMessage(cause)
            is WrappedException -> when (val inner = cause.wrappedException) {
                is ScriptException -> scriptMessage(inner)
                is NoStackTraceException -> inner.message.orEmpty()
                is IOException -> "网络错误: ${inner.message}"
                else -> "书源脚本出错：${clean(inner.message ?: inner.javaClass.simpleName)}"
            }
            is RhinoException -> "书源脚本出错：${clean(cause.details())}"
            else -> "书源脚本出错：${clean((cause?.message ?: e.message).substringBefore("\nSource context:"))}"
        }
    }

    /** 脚本里 throw '提示'、throw new Error('提示') 的内容；不是脚本主动抛出的为 null */
    private fun thrownMessage(e: ScriptException): String? {
        val cause = e.cause
        if (cause is ScriptException) return thrownMessage(cause)
        if (cause is WrappedException) return (cause.wrappedException as? ScriptException)?.let(::thrownMessage)
        val value = (cause as? JavaScriptException)?.value?.toString()?.trim() ?: return null
        // TypeError 等是脚本写错了
        if (Regex("^(?!Error\\b)\\w*Error\\b").containsMatchIn(value)) return null
        return clean(value.removePrefix("Error:")).takeIf { it.isNotEmpty() && it != "Error" }
    }
}
