package io.legado.web.service

import io.legado.app.data.entities.Book
import io.legado.app.help.engine.EngineContext
import io.legado.app.help.http.limitedBytes
import io.legado.app.model.analyzeRule.AnalyzeRule
import io.legado.app.model.analyzeRule.AnalyzeRule.Companion.setCoroutineContext
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.utils.isDataUrl
import io.legado.web.auth.BadRequestException
import io.legado.web.auth.UserPrincipal
import io.legado.web.engine.runEngine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

data class ProxiedImage(val bytes: ByteArray, val contentType: String?)

class ProxyService(
    private val sourceService: SourceService,
    private val shelfService: ShelfService,
) {
    private companion object {
        /** 单张图片的大小上限 */
        const val MAX_IMAGE_BYTES = 20 * 1024 * 1024

        /** 每个用户同时加载的图片数，其余的排队：图片要整张读进内存（可能还要解密） */
        const val MAX_CONCURRENT = 6
    }

    private val slots = ConcurrentHashMap<Long, Semaphore>()

    /**
     * 通过书源（带请求头、cookie、并发限制）获取图片，支持封面解密和正文图片解密 js
     * @param sourceId 书源 id（可选）
     * @param bookId 书籍 id（正文图片解密时使用）
     * @param cover 是否封面
     * @param avatar 是否评论头像。封面和头像不占用书源的并发率，否则会拖慢正文和段评
     */
    suspend fun image(
        user: UserPrincipal,
        url: String,
        sourceId: Long?,
        origin: String?,
        bookId: Long?,
        cover: Boolean,
        avatar: Boolean = false,
    ): ProxiedImage {
        if (!url.startsWith("http", true) && !url.isDataUrl()) throw BadRequestException("图片地址无效")
        val book = bookOf(user, bookId)
        val stored = sourceId?.let { runCatching { sourceService.get(user, it) }.getOrNull() }
            ?: (origin ?: book?.origin)?.let { sourceService.findByUrl(user, it) }
        sourceService.requireTrustedUrls(user, stored, url)
        val source = stored?.source
        // 图片地址参数里的 js 会在加载时执行（与 App 相同），但加载图片不应弹出书源网页
        val ctx = EngineContext(user.id).apply { suppressUi = true }
        return slots.computeIfAbsent(user.id) { Semaphore(MAX_CONCURRENT) }.withPermit { runEngine(user.id, 60_000, ctx = ctx) {
            val analyzeUrl = AnalyzeUrl(url, source = source, ruleData = book, coroutineContext = coroutineContext)
            var contentType: String? = null
            var bytes = if (url.isDataUrl()) {
                analyzeUrl.getByteArrayAwait()
            } else {
                val res = analyzeUrl.getResponseAwait(skipRateLimit = cover || avatar)
                contentType = res.header("Content-Type")
                res.body.limitedBytes(MAX_IMAGE_BYTES)
            }
            val decodeJs = if (cover) source?.coverDecodeJs else source?.getContentRule()?.imageDecode
            if (!decodeJs.isNullOrBlank() && source != null) {
                val rule = AnalyzeRule(book, source).setCoroutineContext(coroutineContext)
                rule.setContent(url)
                val decoded = rule.evalJS(decodeJs, bytes)
                if (decoded is ByteArray) {
                    bytes = decoded
                    contentType = null
                }
            }
            ProxiedImage(bytes, contentType ?: sniff(bytes))
        } }
    }

    private suspend fun bookOf(user: UserPrincipal, bookId: Long?): Book? =
        bookId?.let { runCatching { shelfService.engineBook(user, it) }.getOrNull() }

    /**
     * 评论里的语音：带上书源的请求头和 Cookie 获取，支持 Range（拖动进度）。返回的响应由调用方关闭
     */
    suspend fun audio(user: UserPrincipal, url: String, bookId: Long?, range: String?): Response {
        if (!url.startsWith("http", true)) throw BadRequestException("语音地址无效")
        val book = bookOf(user, bookId)
        val stored = book?.origin?.let { sourceService.findByUrl(user, it) }
        sourceService.requireTrustedUrls(user, stored, url)
        val ctx = EngineContext(user.id).apply { suppressUi = true }
        return runEngine(user.id, 60_000, ctx = ctx) {
            // 边下边播：不限制整次请求的时间（每次读取仍有超时）
            val analyzeUrl = AnalyzeUrl(url, source = stored?.source, ruleData = book, callTimeout = 0L, coroutineContext = coroutineContext)
            if (!range.isNullOrBlank()) analyzeUrl.headerMap["Range"] = range
            analyzeUrl.getResponseAwait()
        }
    }

    private fun sniff(b: ByteArray): String {
        fun startsWith(vararg sig: Int) = b.size >= sig.size && sig.indices.all { (b[it].toInt() and 0xff) == sig[it] }
        return when {
            startsWith(0xFF, 0xD8, 0xFF) -> "image/jpeg"
            startsWith(0x89, 0x50, 0x4E, 0x47) -> "image/png"
            startsWith(0x47, 0x49, 0x46) -> "image/gif"
            b.size > 12 && String(b, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
            startsWith(0x42, 0x4D) -> "image/bmp"
            else -> "application/octet-stream"
        }
    }
}
