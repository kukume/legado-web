package io.legado.app

import com.sun.net.httpserver.HttpServer
import io.legado.app.data.entities.AuthorSay
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.rule.ContentRule
import io.legado.app.data.entities.rule.ReviewRule
import io.legado.app.help.engine.Engine
import io.legado.app.help.engine.EngineContext
import io.legado.app.help.engine.MemoryEngineStore
import io.legado.app.model.analyzeRule.ReviewRuleParser
import io.legado.app.model.jsSource.JsSourceReview
import io.legado.app.model.webBook.BookContent
import io.legado.app.model.webBook.WebBook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 作家说和章末评论（段落序号 -2、-3） */
class AuthorSayTest {

    private val base = "https://say.test/c/1"

    @BeforeTest
    fun setUp() {
        Engine.store = MemoryEngineStore()
    }

    private fun <T> engine(block: suspend () -> T): T = runBlocking { withContext(Dispatchers.IO + EngineContext(1)) { block() } }

    @Test
    fun parseText() {
        assertNull(AuthorSay.parse(null, base))
        assertNull(AuthorSay.parse("  ", base))
        assertNull(AuthorSay.parse("null", base))
        assertNull(AuthorSay.parse("<p> </p>", base))
        assertEquals(
            AuthorSay("第一行 a < b\n第二行<img src=\"https://say.test/e.png\" alt=\"[笑]\">"),
            AuthorSay.parse("<p>　　第一行 a &lt; b</p><p><b>第二行</b><img src=\"/e.png\" alt=\"[笑]\"></p><script></script>", base),
        )
    }

    @Test
    fun parseJson() {
        assertEquals(
            AuthorSay("求月票", "作者", "https://say.test/a.png", "3小时前", "https://say.test/c/p.png"),
            AuthorSay.parse("""{"text":"求月票","name":"作者","avatar":"/a.png","time":"3小时前","img":"p.png"}""", base),
        )
        assertNull(AuthorSay.parse("""{"text":"","name":"作者"}""", base))
        assertEquals("{不是 JSON}", AuthorSay.parse("{不是 JSON}", base)?.text)
    }

    private fun content(rule: String, body: String): Pair<String, AuthorSay?> {
        val chapter = BookChapter(url = base, title = "第一章")
        val source = BookSource(bookSourceUrl = "https://say.test", bookSourceName = "作家说", ruleContent = ContentRule(content = "$.content", authorSay = rule))
        val text = engine { BookContent.analyzeContent(source, Book(bookUrl = "https://say.test/b"), chapter, base, base, body, null, false) }
        return text.trim() to chapter.authorSay
    }

    @Test
    fun contentRule() {
        val body = """{"content":"正文","say":{"text":"加更 \"好\"","name":"甲"}}"""
        assertEquals("正文" to AuthorSay("加更 \"好\"", "甲"), content("$.say.text\n@js:JSON.stringify({text: result, name: '甲'})", body))
        assertEquals("正文" to null, content("$.none", body))
        // 规则出错不影响正文
        assertEquals("正文" to null, content("@js:notDefined.x", body))
    }

    /** 规则直接取到对象 */
    @Test
    fun objectResult() {
        fun body(say: String) = """{"content":"正文","authorSay":$say}"""
        val full = body("""{"text":"求月票, a=b; 谢谢","name":"甲","avatar":"/a.png"}""")
        val expected = AuthorSay("求月票, a=b; 谢谢", "甲", "https://say.test/a.png")
        assertEquals(expected, content("$.authorSay", full).second)
        assertEquals(expected, content("@js:JSON.parse(result).authorSay", full).second)
        assertEquals(expected, content("@js:var s = JSON.parse(result).authorSay; ({text: s.text, name: s.name, avatar: '/a' + '.png'})", full).second)
        assertEquals(AuthorSay("\"好\"", "甲"), content("$.authorSay", body("""{"text":"\"好\"","name":"甲"}""")).second)
        // 只有空格、空字符串或 null：没有作家说
        for (say in listOf("""{"text":"　　","name":"","avatar":""}""", """{"name":"甲"}""", "{}", "null")) {
            assertNull(content("$.authorSay", body(say)).second, say)
        }
        // 名字和头像为空
        assertEquals(AuthorSay("加更"), content("$.authorSay", body("""{"text":"加更","name":"","avatar":""}""")).second)
    }

    @Test
    fun lastPageOfPagedContent() {
        val server = HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val bytes = """{"content":"第二页","say":"写在最后"}""".toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/2"
            val chapter = BookChapter(url = base, title = "第一章")
            val source = BookSource(
                bookSourceUrl = "https://say.test", bookSourceName = "作家说",
                ruleContent = ContentRule(content = "$.content", nextContentUrl = "$.next", authorSay = "$.say"),
            )
            val body = """{"content":"第一页","next":"$url"}"""
            val text = engine { BookContent.analyzeContent(source, Book(bookUrl = "https://say.test/b"), chapter, base, base, body, null, false) }
            assertEquals(listOf("第一页", "第二页"), text.lines().map { it.trim() })
            assertEquals("写在最后", chapter.authorSay?.text)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun jsSource() {
        val js = """
            function getContent(chapter, book) { return '正文' }
            function getAuthorSay(chapter, book) { return { text: chapter.title + '感言', time: '昨天' } }
            function getReviewSummary(chapter, book) {
                return [{ paraIndex: 1, count: 2 }, { paraIndex: -2, count: 5 }, { paraIndex: -3, count: 6, paraData: 'id9' }, { paraIndex: -4, count: 7 }]
            }
            function getReviewDetail() { return { items: [] } }
        """.trimIndent()
        val source = BookSource(bookSourceUrl = "https://say-js.test", bookSourceName = "JS", mainJs = js)
        val chapter = BookChapter(url = base, title = "第一章")
        val book = Book(bookUrl = "https://say.test/b")
        assertEquals("正文", engine { WebBook.getContentAwait(source, book, chapter, needSave = false) })
        assertEquals(AuthorSay("第一章感言", time = "昨天"), chapter.authorSay)
        val summary = engine { JsSourceReview.getReviewSummaryAwait(source, book, chapter) }!!
        assertEquals(mapOf(1 to 2, -2 to 5, -3 to 6), summary.counts)
        assertEquals("id9", summary.keys[-3])
    }

    @Test
    fun ruleSummary() {
        val rule = ReviewRule(
            summaryListRule = "@js:\nvar d = JSON.parse(result);\nvar list = d.list;\nlist.push({ index: -2, count: d.end });\nlist.push({ index: -3, count: d.say.count, id: d.say.id });\nJSON.stringify(list)",
            summaryParagraphIndexRule = "$.index", summaryCountRule = "$.count", summaryParagraphDataRule = "$.id",
        )
        val body = """{"list":[{"index":1,"count":3,"id":"p1"}],"end":8,"say":{"count":4,"id":"s1"}}"""
        val source = BookSource(bookSourceUrl = "https://say.test", bookSourceName = "作家说")
        val r = engine {
            ReviewRuleParser.parseSummary(body, rule, source, Book(), BookChapter(url = base), base, kotlin.coroutines.coroutineContext)
        }!!
        assertEquals(mapOf(1 to 3, -2 to 8, -3 to 4), r.counts)
        assertEquals("s1", r.keys[-3])
    }

    @Test
    fun detailContentWithJs() {
        val body = """{"list":[{"name":"甲","content":"好[笑]"}]}"""
        val source = BookSource(bookSourceUrl = "https://say.test", bookSourceName = "作家说")
        fun content(rule: String) = engine {
            ReviewRuleParser.parseDetailPage(
                body, ReviewRule(detailListRule = "$.list", detailNameRule = "$.name", detailContentRule = rule), null, base,
                source, Book(), BookChapter(url = base), kotlin.coroutines.coroutineContext, "-2", "-2", "1",
            )
        }.items.single().content
        assertEquals("好[笑]", content("$.content"))
        assertEquals("好哈-2", content("$.content\n@js:result.replace('[笑]', '哈') + paraIndex"))
        assertEquals("好哈", content("$.content##\\[笑\\]##哈"))
        // App 也支持的写法
        assertEquals("好哈", content("@js:String(result.content).replace('[笑]', '哈')"))
    }
}
