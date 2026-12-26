package io.legado.web.routes

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.testing.testApplication
import io.legado.app.data.entities.BookSource
import io.legado.app.help.engine.Engine
import io.legado.app.help.source.SourceVerificationHelp
import io.legado.app.utils.GSON
import io.legado.web.db.BookSources
import io.legado.web.db.Books
import io.legado.web.db.ChapterContents
import io.legado.web.db.Chapters
import io.legado.web.db.Users
import io.legado.web.db.dbQuery
import io.legado.web.module
import io.legado.web.security.NetworkGuard
import io.legado.web.service.ApiKeyService
import io.legado.web.service.ProgressEvents
import io.legado.web.service.SettingService
import io.legado.web.service.UserService
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OpenApiReviewsTest {
    @Test
    fun reviewsUseTheKeyOwnerAndDoNotMoveProgress() {
        val dir = Files.createTempDirectory("legado-reviews").toFile()
        val store = Engine.store
        val cache = Engine.cacheDir
        val secret = Engine.secret
        val userAgent = Engine.userAgent
        val threadCount = Engine.threadCount
        val webView = Engine.webViewProvider
        val cookieSaver = Engine.webCookieSaver
        val verification = SourceVerificationHelp.handler
        val loadSync = ProgressEvents.loadUserEnabled
        try {
            testApplication {
                environment { config = MapApplicationConfig("legado.dataDir" to dir.path) }
                application { module() }
                startApplication()

                val keys = ApiKeyService(UserService(SettingService()))
                val owner = addUser("reader")
                val key = keys.create(owner, "test")
                val other = keys.create(addUser("other"), "test")
                val id = addBook(owner)
                val book = "/openapi/v1/books/$id"
                val review = "$book/review/0"

                suspend fun read(path: String, vararg params: Pair<String, String>): JsonObject {
                    val response = client.get(path) {
                        header("X-API-Key", key.key)
                        for ((name, value) in params) parameter(name, value)
                    }
                    assertEquals(HttpStatusCode.OK, response.status, path)
                    return JsonParser.parseString(response.bodyAsText()).asJsonObject
                }

                suspend fun status(path: String, apiKey: String = key.key) =
                    client.get(path) { header("X-API-Key", apiKey) }.status

                for (endpoint in listOf("summary", "detail?para=2", "replies?para=2&reviewId=r")) {
                    val path = "$review/$endpoint"
                    assertEquals(HttpStatusCode.Unauthorized, client.get(path).status)
                    assertEquals(HttpStatusCode.NotFound, status(path, other.key))
                }
                assertEquals(HttpStatusCode.BadRequest, status("$book/review/-1/summary"))
                assertEquals(HttpStatusCode.NotFound, status("$book/review/99/summary"))
                assertTrue(read(book).getAsJsonObject("book")["hasReview"].asBoolean)
                val summary = read("$review/summary")
                val bearer = client.get("$review/summary") { header("Authorization", "Bearer ${key.key}") }
                val query = client.get("$review/summary") { parameter("api_key", key.key) }
                assertEquals(summary, JsonParser.parseString(bearer.bodyAsText()))
                assertEquals(summary, JsonParser.parseString(query.bodyAsText()))
                assertEquals(2, summary.getAsJsonObject("counts")["2"].asInt)
                val data = summary.getAsJsonObject("keys")["2"].asString
                assertEquals("段落 &+/?", data)
                for (para in listOf("-1", "-2", "-3")) {
                    assertEquals(1, summary.getAsJsonObject("counts")[para].asInt)
                    val page = read("$review/detail", "para" to para)
                    assertEquals("$para/$para/1", page.getAsJsonArray("items")[0].asJsonObject["content"].asString)
                }

                val first = read("$review/detail", "para" to "2", "paraData" to data)
                assertTrue(first["hasMore"].asBoolean)
                assertTrue(first["nextCursor"].isJsonNull)
                val item = first.getAsJsonArray("items")[0].asJsonObject
                assertEquals("2/$data/1", item["content"].asString)
                val second = read("$review/detail", "para" to "2", "paraData" to data, "page" to "2")
                assertEquals("2/$data/2", second.getAsJsonArray("items")[0].asJsonObject["content"].asString)
                assertFalse(second["hasMore"].asBoolean)
                val replies = read("$review/replies", "para" to "2", "paraData" to data, "reviewId" to item["id"].asString)
                assertEquals("r &+/$data/1", replies.getAsJsonArray("items")[0].asJsonObject["content"].asString)

                val invalid = listOf(
                    "detail", "detail?para=0", "detail?para=-4", "detail?para=1&page=0",
                    "replies?para=1", "replies?para=0&reviewId=r", "replies?para=1&reviewId=r&page=x",
                )
                for (path in invalid) {
                    assertEquals(HttpStatusCode.BadRequest, status("$review/$path"), path)
                }
                assertEquals(4321, read(book).getAsJsonObject("book")["durChapterPos"].asInt)
                val content = read("$book/content", "index" to "0", "saveProgress" to "false")
                assertEquals("附言", content.getAsJsonObject("authorSay")["text"].asString)
                keys.delete(owner, key.info.id)
                assertEquals(HttpStatusCode.Unauthorized, status("$review/summary"))
            }
        } finally {
            // module() 安装的进程级处理器不能带入其他书源测试。
            NetworkGuard.resetForTests()
            Engine.store = store
            Engine.cacheDir = cache
            Engine.secret = secret
            Engine.userAgent = userAgent
            Engine.threadCount = threadCount
            Engine.webViewProvider = webView
            Engine.webCookieSaver = cookieSaver
            SourceVerificationHelp.handler = verification
            ProgressEvents.loadUserEnabled = loadSync
            dir.deleteRecursively()
        }
    }

    private suspend fun addUser(name: String) = dbQuery {
        Users.insertAndGetId { it[username] = name; it[passwordHash] = "unused"; it[createdAt] = 0 }.value
    }

    // 临时 SQLite 和纯 JS 书源。所有评论由本地脚本返回，不访问外部网站。
    private suspend fun addBook(owner: Long) = dbQuery {
        val source = BookSource(
            bookSourceName = "评论测试",
            bookSourceUrl = "https://reviews.invalid",
            mainJs = """
                function getReviewSummary() {
                    return [{paraIndex:2, count:2, paraData:'段落 &+/?'},
                            {paraIndex:-1, count:1}, {paraIndex:-2, count:1}, {paraIndex:-3, count:1}];
                }
                function getReviewDetail(chapter, book, para, data, page) {
                    return {items:[{id:'r &+', content:para+'/'+data+'/'+page}], nextPageUrl:page==1?'next':''};
                }
                function getReviewReplies(chapter, book, para, data, id, page) {
                    return {items:[{content:id+'/'+data+'/'+page}]};
                }
            """.trimIndent(),
        )
        BookSources.insert {
            it[ownerId] = owner
            it[url] = source.bookSourceUrl
            it[name] = source.bookSourceName
            it[json] = GSON.toJson(source)
            it[createdAt] = 0
        }
        val id = Books.insertAndGetId {
            it[userId] = owner
            it[bookUrl] = "https://reviews.invalid/book"
            it[origin] = source.bookSourceUrl
            it[name] = "评论测试"
            it[durChapterPos] = 4321
            it[createdAt] = 0
        }.value
        val chapterUrl = "https://reviews.invalid/0"
        Chapters.insert { it[bookId] = id; it[index] = 0; it[url] = chapterUrl; it[title] = "第一章" }
        ChapterContents.insert {
            it[bookId] = id
            it[index] = 0
            it[ChapterContents.chapterUrl] = chapterUrl
            it[content] = "第一段\n第二段"
            it[authorSay] = """{"text":"附言"}"""
            it[updatedAt] = 0
        }
        id
    }
}
