package io.legado.app

import com.sun.net.httpserver.HttpServer
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookSource
import io.legado.app.help.engine.Engine
import io.legado.app.help.engine.EngineContext
import io.legado.app.help.engine.MemoryEngineStore
import io.legado.app.model.webBook.WebBook
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
import io.legado.web.security.NetworkGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 目录分页中途返回出错页时，不能把不完整的目录当成完整的 */
class TocPageTest {

    private lateinit var server: HttpServer
    private var next = ""
    /** 第 2 页依次返回的状态码，最后一个一直重复 */
    private var codes = listOf(200)
    private var hits = 0
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @BeforeTest
    fun start() {
        Engine.store = MemoryEngineStore()
        NetworkGuard.configure { "127.0.0.1" }
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { x ->
            val path = x.requestURI.path
            val code = if (path == "/p2") codes[(hits++).coerceAtMost(codes.lastIndex)] else 200
            val body = when {
                code != 200 -> "<p>error</p>"
                path == "/p2" -> "<a class=c href=/c2>2</a>"
                path == "/p3" -> "<a class=c href=/c3>3</a>"
                else -> "<a class=c href=/c1>1</a>$next"
            }.toByteArray()
            x.responseHeaders.add("Content-Type", "text/html")
            x.sendResponseHeaders(code, body.size.toLong())
            x.responseBody.use { it.write(body) }
        }
        server.start()
    }

    @AfterTest
    fun stop() {
        server.stop(0)
        NetworkGuard.resetForTests()
    }

    private fun toc(vararg pages: String): Result<List<String>> = runBlocking {
        next = pages.joinToString("") { "<a class=n href=/$it>next</a>" }
        hits = 0
        val source = GSON.fromJsonObject<BookSource>(
            """{"bookSourceUrl":"$base","bookSourceName":"t","ruleToc":
               {"chapterList":"a.c","chapterName":"text","chapterUrl":"href","nextTocUrl":"a.n@href"}}""",
        ).getOrThrow()
        val book = Book(bookUrl = "$base/toc", tocUrl = "$base/toc", origin = base)
        withContext(Dispatchers.IO + EngineContext(1)) {
            WebBook.getChapterListAwait(source, book).map { list -> list.map { it.title } }
        }
    }

    @Test
    fun errorPageFailsTheWholeToc() {
        codes = listOf(503)
        val single = toc("p2")
        assertTrue(single.exceptionOrNull()?.message.orEmpty().contains("503"), single.toString())
        assertEquals(2, hits)
        assertTrue(toc("p2", "p3").isFailure)
    }

    @Test
    fun retriesOnce() {
        codes = listOf(503, 200)
        assertEquals(listOf("1", "2"), toc("p2").getOrThrow())
        assertEquals(listOf("1", "2", "3"), toc("p2", "p3").getOrThrow())
    }

    @Test
    fun missingPageEndsTheToc() {
        codes = listOf(404)
        assertEquals(listOf("1"), toc("p2").getOrThrow())
    }
}
