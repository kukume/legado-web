package io.legado.app

import com.script.ScriptException
import com.sun.net.httpserver.HttpServer
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.rule.ContentRule
import io.legado.app.data.entities.rule.TocRule
import io.legado.app.help.engine.Engine
import io.legado.app.help.engine.EngineContext
import io.legado.app.help.engine.MemoryEngineStore
import io.legado.app.model.SourceErrors
import io.legado.app.model.webBook.WebBook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 获取正文、目录失败时显示的原因 */
class SourceErrorsTest {

    private lateinit var server: HttpServer
    private lateinit var base: String
    private var code = 200
    private var body = ""

    @BeforeTest
    fun setUp() {
        Engine.store = MemoryEngineStore()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            ex.responseBody.use { if (bytes.isNotEmpty()) it.write(bytes) }
        }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
    }

    @AfterTest
    fun tearDown() = server.stop(0)

    private fun reason(block: suspend () -> Any?): String? = runBlocking {
        withContext(Dispatchers.IO + EngineContext(1)) {
            val e = runCatching { block() }.exceptionOrNull()
            if (e is ScriptException) SourceErrors.scriptMessage(e) else e?.message
        }
    }

    private fun content(rule: String, code: Int, body: String): String? {
        this.code = code
        this.body = body
        val source = BookSource(bookSourceUrl = base, bookSourceName = "测试", ruleContent = ContentRule(content = rule))
        return reason { WebBook.getContentAwait(source, Book(bookUrl = "$base/b"), BookChapter(url = "$base/c", title = "一"), needSave = false) }
    }

    @Test
    fun siteErrors() {
        assertEquals("书源返回错误（HTTP 401）：需要登录", content("$.content", 401, """{"detail":"需要登录"}"""))
        assertEquals("书源返回：今日次数已用完", content("$.content", 200, """{"code":1,"msg":"今日次数已用完"}"""))
        assertEquals("书源返回：key 无效", content("$.content", 200, """{"error":{"code":3,"message":"<b>key</b> 无效"}}"""))
        // 出错页不是 JSON，不显示解析错误
        assertEquals("书源返回错误（HTTP 502）", content("$.content", 502, "<html>Bad Gateway</html>"))
        assertEquals("书源返回错误（HTTP 502）", content("@js:JSON.parse(result).content", 502, "<html>Bad Gateway</html>"))
        assertEquals("书源返回错误（HTTP 503）", content("#content@text", 503, ""))
    }

    @Test
    fun emptyContent() {
        assertEquals("内容为空：规则没有取到内容", content("$.content", 200, """{"code":0,"msg":"success","data":""}"""))
        assertEquals("内容为空：规则没有取到内容", content("#content@text", 200, "<html><p>别的</p></html>"))
        assertEquals("内容为空：网站没有返回任何内容", content("#content@text", 200, ""))
        assertEquals("书源返回的内容不是 JSON", content("$.content", 200, """{"content":"正文"多余}"""))
        // 取到正文时，不管返回了什么提示
        assertNull(content("$.content", 200, """{"msg":"提示","content":"正文"}"""))
    }

    @Test
    fun scriptErrors() {
        assertEquals("请先在书源里登录", content("@js:throw new Error('请先在书源里登录')", 200, "x"))
        assertEquals("请先登录", content("@js:throw '请先登录'", 200, "x"))
        // 脚本给出的提示优先于状态码
        assertEquals("本章需要购买", content("@js:throw new Error('本章需要购买')", 403, "{}"))
        // 脚本写错了：只有原因，没有源码
        assertEquals("书源脚本出错：ReferenceError: \"secretVar\" is not defined.", content("@js:var apikey = 'abc'; secretVar.x", 200, "x"))
    }

    @Test
    fun jsSource() {
        fun js(fn: String) = BookSource(bookSourceUrl = base, bookSourceName = "JS", mainJs = fn)
        val chapter = BookChapter(url = "$base/c", title = "一")
        fun content(fn: String) = reason { WebBook.getContentAwait(js(fn), Book(bookUrl = "$base/b"), chapter, needSave = false) }
        assertEquals("会员章节", content("function getContent() { throw new Error('会员章节') }"))
        assertEquals("内容为空：getContent 没有返回内容", content("function getContent() { return '' }"))
        assertEquals("目录加载失败", reason { WebBook.getChapterListAwait(js("function getChapters() { throw '目录加载失败' }"), Book(bookUrl = "$base/b")).getOrThrow() })
    }

    @Test
    fun toc() {
        val source = BookSource(bookSourceUrl = base, bookSourceName = "测试", ruleToc = TocRule(chapterList = "$.list[*]", chapterName = "$.n", chapterUrl = "$.u"))
        fun toc() = reason { WebBook.getChapterListAwait(source, Book(bookUrl = "$base/b", tocUrl = "$base/t")).getOrThrow() }
        code = 403
        body = """{"message":"书籍已下架"}"""
        assertEquals("书源返回错误（HTTP 403）：书籍已下架", toc())
        code = 200
        body = """{"list":[]}"""
        assertEquals("目录列表为空：规则没有取到内容", toc())
    }
}
