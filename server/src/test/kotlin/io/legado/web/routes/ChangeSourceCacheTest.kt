package io.legado.web.routes

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.testing.ApplicationTestBuilder
import io.legado.app.data.entities.BookSource
import io.legado.app.help.engine.Engine
import io.legado.app.utils.GSON
import io.legado.web.auth.JwtService
import io.legado.web.config.AppSettings
import io.legado.web.db.SourceContents
import io.legado.web.db.BookSources
import io.legado.web.db.Books
import io.legado.web.db.ChapterContents
import io.legado.web.db.dbQuery
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.test.Test
import kotlin.test.assertEquals

/** 换源后保留旧书源的正文缓存，换回来时继续使用 */
class ChangeSourceCacheTest {

    private class Api(val app: ApplicationTestBuilder, val token: String, val bookId: Long) {
        suspend fun get(path: String): String {
            val r = app.client.get("/api/shelf/$bookId$path") { header("Authorization", "Bearer $token") }
            assertEquals(HttpStatusCode.OK, r.status, path)
            return r.bodyAsText()
        }

        suspend fun content(index: Int): JsonObject = JsonParser.parseString(get("/content/$index")).asJsonObject
        suspend fun text(index: Int): String = content(index)["content"].asString
        suspend fun cached(): List<Int> = (JsonParser.parseString(get("/chapters")) as JsonArray)
            .map { it.asJsonObject }.filter { it["cached"].asBoolean }.map { it["index"].asInt }

        suspend fun change(origin: String, url: String = "$origin/book"): Pair<HttpStatusCode, String> {
            val r = app.client.post("/api/shelf/$bookId/change-source") {
                header("Authorization", "Bearer $token")
                header("Content-Type", "application/json")
                setBody(GSON.toJson(mapOf("origin" to origin, "bookUrl" to url, "name" to "书")))
            }
            return r.status to r.bodyAsText()
        }

        suspend fun changeOk(origin: String, url: String = "$origin/book") = change(origin, url).let { assertEquals(HttpStatusCode.OK, it.first, it.second) }
        suspend fun refreshToc() = assertEquals(
            HttpStatusCode.OK, app.client.post("/api/shelf/$bookId/refresh") { header("Authorization", "Bearer $token") }.status,
        )

        suspend fun clear() = assertEquals(
            HttpStatusCode.OK, app.client.delete("/api/shelf/$bookId/cache") { header("Authorization", "Bearer $token") }.status,
        )
    }

    /** [names] 是目录；正文里带 [version]，用来区分是缓存的还是重新获取的 */
    private fun script(names: List<String>, version: Int, fail: Boolean = false) = """
        function getChapters(book) {
            ${if (fail) "throw new Error('down');" else ""}
            return ${GSON.toJson(names)}.map(function(n) { return {title: n, url: book.bookUrl + '/' + n}; });
        }
        function getContent(chapter, book) { return book.origin + ' ' + chapter.title + ' v$version'; }
    """.trimIndent()

    private suspend fun putSource(owner: Long, origin: String, js: String, public: Boolean = false) = dbQuery {
        BookSources.deleteWhere { BookSources.url eq origin }
        BookSources.insert {
            it[ownerId] = owner
            it[isPublic] = public
            it[url] = origin
            it[name] = origin
            it[json] = GSON.toJson(BookSource(bookSourceName = origin, bookSourceUrl = origin, mainJs = js))
            it[createdAt] = 0
        }
        Unit
    }

    private suspend fun ApplicationTestBuilder.start(owner: Long): Api {
        val id = dbQuery {
            Books.insertAndGetId {
                it[userId] = owner; it[bookUrl] = "$A/book"; it[origin] = A; it[name] = "书"; it[createdAt] = 0
                it[fromOwnSource] = true
            }.value
        }
        // module() 生成的密钥保存在数据目录里
        val settings = AppSettings.from(MapApplicationConfig("legado.dataDir" to Engine.cacheDir.parent))
        // 获取目录
        return Api(this, JwtService(settings).createToken(owner, "reader", "user", 0), id).also { it.get("/chapters") }
    }

    private val a = script(listOf("一", "二", "三"), 1)
    private val b = script(listOf("序", "一", "二"), 1)

    @Test
    fun switchingBackReusesTheOldText() = testOpenApi {
        val owner = addOpenApiUser("reader")
        putSource(owner, A, a)
        putSource(owner, B, b)
        val api = start(owner)
        assertEquals("$A 一 v1", api.text(0))
        assertEquals("$A 三 v1", api.text(2))
        assertEquals(listOf(0, 2), api.cached())

        // 新书源不能用旧书源的正文
        api.changeOk(B)
        assertEquals(emptyList(), api.cached())
        assertEquals("$B 序 v1", api.text(0))

        // 换回来：目录前面多了一章，旧正文按章节地址对应；书源的内容已经变了（v2），读到 v1 说明用的是缓存
        putSource(owner, A, script(listOf("新", "一", "二", "三"), 2))
        api.changeOk(A)
        assertEquals(listOf(1, 3), api.cached())
        assertEquals("$A 一 v1", api.text(1))
        assertEquals("$A 三 v1", api.text(3))
        assertEquals("$A 新 v2", api.text(0))

        // B 的也还在
        api.changeOk(B)
        assertEquals(listOf(0), api.cached())
    }

    /** 只按书籍地址区分，与书源地址无关 */
    @Test
    fun textBelongsToTheBookAddress() = testOpenApi {
        val owner = addOpenApiUser("reader")
        putSource(owner, A, a)
        putSource(owner, B, a)
        val api = start(owner)
        api.text(0)
        // 同一个书源里的另一本
        api.changeOk(A, "$A/other")
        assertEquals(emptyList(), api.cached())
        api.text(1)
        // 另一个书源，书籍地址相同
        api.changeOk(B, "$A/book")
        assertEquals(listOf(0), api.cached())
        assertEquals("$A 一 v1", api.text(0))
        api.changeOk(A, "$A/other")
        assertEquals(listOf(1), api.cached())
    }

    /** 自己的书源写入的正文可能带脚本，不能交给别人的公共书源；公共书源写入的可以继续使用 */
    @Test
    fun ownTextIsNotReusedByPublicSources() = testOpenApi {
        val owner = addOpenApiUser("reader")
        val admin = addOpenApiUser("publisher")
        putSource(owner, A, a)
        putSource(admin, B, script(listOf("一", "二", "三"), 2), public = true)
        putSource(admin, C, script(listOf("一", "二", "三"), 3), public = true)
        val api = start(owner)
        assertEquals("$A 一 v1", api.text(0))
        api.changeOk(B, "$A/book")
        assertEquals(emptyList(), api.cached())
        assertEquals("$B 一 v2", api.text(0))
        // 公共书源写入的正文，换到另一个公共书源、自己的书源都能用
        api.changeOk(C, "$A/book")
        assertEquals("$B 一 v2", api.text(0))
        api.changeOk(A)
        assertEquals("$B 一 v2", api.text(0))
    }

    /** 几章共用一个地址：分不清正文是哪一章的，重新获取 */
    @Test
    fun chaptersSharingAnAddressAreNotRestored() = testOpenApi {
        val owner = addOpenApiUser("reader")
        val shared = script(listOf("一", "二", "三"), 1).replace("'/' + n", "'/' + (n == '二' ? n : 'same')")
        putSource(owner, A, shared)
        putSource(owner, B, b)
        val api = start(owner)
        for (i in 0..1) api.text(i)
        api.changeOk(B)
        api.changeOk(A)
        assertEquals(listOf(1), api.cached())
        assertEquals("$A 一 v1", api.text(0))
        assertEquals("$A 三 v1", api.text(2))
    }

    @Test
    fun refreshedTextAndRemovedChaptersAreFollowed() = testOpenApi {
        val owner = addOpenApiUser("reader")
        putSource(owner, A, a)
        putSource(owner, B, b)
        val api = start(owner)
        for (i in 0..2) api.text(i)
        // 重新获取第一章；目录里删掉第三章
        putSource(owner, A, script(listOf("一", "二"), 2))
        api.get("/content/0?refresh=true")
        api.refreshToc()
        api.changeOk(B)
        dbQuery { assertEquals(2, SourceContents.selectAll().count()) }
        api.changeOk(A)
        assertEquals("$A 一 v2", api.text(0))
        assertEquals("$A 二 v1", api.text(1))
    }

    @Test
    fun failedSwitchKeepsEverythingAndClearingRemovesAll() = testOpenApi {
        val owner = addOpenApiUser("reader")
        putSource(owner, A, a)
        putSource(owner, B, script(listOf("一"), 1, fail = true))
        val api = start(owner)
        api.text(0)
        assert(api.change(B).first != HttpStatusCode.OK)
        assertEquals(listOf(0), api.cached())
        putSource(owner, B, b)
        api.changeOk(B)
        api.text(0)
        suspend fun counts() = dbQuery { ChapterContents.selectAll().count() to SourceContents.selectAll().count() }
        assertEquals(1L to 1L, counts())
        api.clear()
        assertEquals(0L to 0L, counts())
        api.changeOk(A)
        api.text(0)
        assertEquals(1L to 0L, counts())
        api.changeOk(B)
        assertEquals(0L to 1L, counts())
        api.app.client.delete("/api/shelf/${api.bookId}") { header("Authorization", "Bearer ${api.token}") }
        assertEquals(0L to 0L, counts())
    }

    @Test
    fun longBooksAreKeptCompletely() = testOpenApi {
        val owner = addOpenApiUser("reader")
        val names = (0 until 250).map { "c$it" }
        putSource(owner, A, script(names, 1))
        putSource(owner, B, b)
        val api = start(owner)
        dbQuery {
            names.forEachIndexed { i, n ->
                ChapterContents.insert {
                    it[bookId] = api.bookId; it[index] = i; it[chapterUrl] = "$A/book/$n"; it[content] = "text$i"
                    it[authorSay] = "{\"text\":\"$i\"}"; it[updatedAt] = i.toLong()
                }
            }
        }
        api.changeOk(B)
        api.changeOk(A)
        assertEquals(250, api.cached().size)
        for (i in listOf(0, 99, 100, 249)) {
            val c = api.content(i)
            assertEquals("text$i", c["content"].asString)
            assertEquals("$i", c.getAsJsonObject("authorSay")["text"].asString)
        }
        dbQuery { assertEquals(250, SourceContents.selectAll().count()) }
    }

    private companion object {
        const val A = "https://a.invalid"
        const val B = "https://b.invalid"
        const val C = "https://c.invalid"
    }
}
