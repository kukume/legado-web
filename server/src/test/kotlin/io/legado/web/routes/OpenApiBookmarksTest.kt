package io.legado.web.routes

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.legado.web.db.Books
import io.legado.web.db.dbQuery
import io.legado.web.service.ApiKeyService
import io.legado.web.service.BookHighlightService
import io.legado.web.service.BookmarkService
import io.legado.web.service.SettingService
import io.legado.web.service.UserService
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OpenApiBookmarksTest {
    private suspend fun HttpClient.api(
        key: String?, method: HttpMethod, path: String, body: String? = null, expected: HttpStatusCode = HttpStatusCode.OK,
    ): JsonElement {
        val response = request("/openapi/v1$path") {
            this.method = method
            if (key != null) header("X-API-Key", key)
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }
        assertEquals(expected, response.status, "$method $path")
        return JsonParser.parseString(response.bodyAsText())
    }

    private suspend fun addBook(owner: Long) = dbQuery {
        Books.insertAndGetId {
            it[userId] = owner
            it[bookUrl] = "https://bookmarks.invalid/book"
            it[origin] = "https://bookmarks.invalid"
            it[name] = "书签测试"
            it[durChapterPos] = 4321
            it[createdAt] = 0
        }.value
    }

    @Test
    fun annotationsAreSharedWithTheWebReaderAndDoNotMoveProgress() = testOpenApi {
        val owner = addOpenApiUser("reader")
        val key = ApiKeyService(UserService(SettingService())).create(owner, "test").key
        val id = addBook(owner)
        val book = "/books/$id"
        val bookmarks = "$book/bookmarks"
        val highlights = "$book/highlights"
        val bookmark = client.api(key, HttpMethod.Post, bookmarks,
            """{"chapterIndex":1,"chapterPos":12345,"bookText":"原文","content":"备注"}""").asJsonObject
        val bid = bookmark["id"].asLong
        assertEquals(id, bookmark["bookId"].asLong)
        assertEquals(10000, bookmark["chapterPos"].asInt)
        client.api(key, HttpMethod.Post, bookmarks, """{"chapterIndex":0}""")
        val list = client.api(key, HttpMethod.Get, bookmarks).asJsonArray
        assertEquals(0, list[0].asJsonObject["chapterPos"].asInt)
        assertEquals(bookmark, list[1])
        client.api(key, HttpMethod.Put, "/bookmarks/$bid", """{"content":""}""")
        val saved = BookmarkService().list(owner, id).last()
        assertEquals("", saved.content)
        assertEquals("原文", saved.bookText)

        val highlight = client.api(key, HttpMethod.Post, highlights,
            """{"chapterIndex":0,"chapterPos":11000,"chapterPosEnd":11002,"bookText":"划线","style":"{\"fill\":-256}"}""").asJsonObject
        val hid = highlight["id"].asLong
        assertEquals(11000, highlight["chapterPos"].asInt)
        client.api(key, HttpMethod.Put, "/highlights/$hid", """{"note":"笔记"}""")
        client.api(key, HttpMethod.Put, "/highlights/$hid", """{"chapterPos":5,"chapterPosEnd":7}""")
        val updated = client.api(key, HttpMethod.Get, highlights).asJsonArray.single().asJsonObject
        assertEquals("笔记", updated["note"].asString)
        assertEquals("""{"fill":-256}""", updated["style"].asString)
        assertEquals(5, updated["chapterPos"].asInt)
        assertEquals(7, updated["chapterPosEnd"].asInt)
        assertEquals("划线", BookHighlightService().list(owner, id).single().bookText)

        val ids = list.map { it.asJsonObject["id"].asLong }
        client.api(key, HttpMethod.Post, "/bookmarks/delete", """{"ids":$ids}""")
        client.api(key, HttpMethod.Post, "/highlights/delete", """{"ids":[$hid]}""")
        assertTrue(client.api(key, HttpMethod.Get, bookmarks).asJsonArray.isEmpty)
        assertTrue(client.api(key, HttpMethod.Get, highlights).asJsonArray.isEmpty)
        assertEquals(4321, client.api(key, HttpMethod.Get, book).asJsonObject.getAsJsonObject("book")["durChapterPos"].asInt)
    }

    @Test
    fun annotationsRequireTheOwnersKey() = testOpenApi {
        val keys = ApiKeyService(UserService(SettingService()))
        val owner = addOpenApiUser("reader")
        val key = keys.create(owner, "test")
        val other = keys.create(addOpenApiUser("other"), "test").key
        val book = "/books/${addBook(owner)}"
        for (kind in listOf("bookmarks", "highlights")) {
            val path = "$book/$kind"
            val body = """{"chapterIndex":0,"chapterPos":0,"chapterPosEnd":2,"bookText":"原文"}"""
            val item = client.api(key.key, HttpMethod.Post, path, body).asJsonObject
            val id = item["id"].asLong
            val edit = "/$kind/$id"
            val delete = "/$kind/delete"
            for ((method, url) in listOf(HttpMethod.Get to path, HttpMethod.Post to path, HttpMethod.Put to edit, HttpMethod.Post to delete)) {
                client.api(null, method, url, expected = HttpStatusCode.Unauthorized)
            }
            client.api(other, HttpMethod.Get, path, expected = HttpStatusCode.NotFound)
            client.api(other, HttpMethod.Post, path, body, HttpStatusCode.NotFound)
            client.api(other, HttpMethod.Put, edit, """{"content":"改","note":"改"}""", HttpStatusCode.NotFound)
            client.api(other, HttpMethod.Post, delete, """{"ids":[$id]}""")
            assertEquals(item, client.api(key.key, HttpMethod.Get, path).asJsonArray.single())
        }
        keys.delete(owner, key.info.id)
        client.api(key.key, HttpMethod.Post, "/bookmarks/delete", """{"ids":[1]}""", HttpStatusCode.Unauthorized)
    }

    @Test
    fun invalidRequestsLeaveExistingRecordsIntact() = testOpenApi {
        val owner = addOpenApiUser("reader")
        val key = ApiKeyService(UserService(SettingService())).create(owner, "test").key
        val book = "/books/${addBook(owner)}"
        val bookmarks = "$book/bookmarks"
        val highlights = "$book/highlights"
        val bookmark = client.api(key, HttpMethod.Post, bookmarks, """{"chapterIndex":0,"content":"保留"}""").asJsonObject
        val highlight = client.api(key, HttpMethod.Post, highlights,
            """{"chapterIndex":0,"chapterPos":0,"chapterPosEnd":2,"bookText":"原文"}""").asJsonObject
        val bad = HttpStatusCode.BadRequest
        for (body in listOf("{}", """{"chapterIndex":-1}""", """{"chapterIndex":0.5}""", """{"chapterIndex":4294967296}""")) {
            client.api(key, HttpMethod.Post, bookmarks, body, bad)
        }
        client.api(key, HttpMethod.Post, highlights, """{"chapterIndex":0,"chapterPos":1,"chapterPosEnd":1,"bookText":"原文"}""", bad)
        client.api(key, HttpMethod.Post, highlights, """{"chapterIndex":0,"chapterPos":0,"chapterPosEnd":2,"bookText":""}""", bad)
        for (body in listOf("{}", """{"content":null}""", """{"content":"${"字".repeat(2001)}"}""")) {
            client.api(key, HttpMethod.Put, "/bookmarks/${bookmark["id"]}", body, bad)
        }
        for (body in listOf("{}", """{"chapterPos":1,"note":"改"}""", """{"chapterPos":1,"chapterPosEnd":0}""",
            """{"style":"${"x".repeat(4001)}"}""")) {
            client.api(key, HttpMethod.Put, "/highlights/${highlight["id"]}", body, bad)
        }
        for (body in listOf("{}", """{"ids":null}""", """{"ids":[1.5]}""", """{"ids":[null]}""",
            """{"ids":[${bookmark["id"]},9223372036854775808]}""")) {
            client.api(key, HttpMethod.Post, "/bookmarks/delete", body, bad)
            client.api(key, HttpMethod.Post, "/highlights/delete", body, bad)
        }
        assertEquals(bookmark, client.api(key, HttpMethod.Get, bookmarks).asJsonArray.single())
        assertEquals(highlight, client.api(key, HttpMethod.Get, highlights).asJsonArray.single())
    }
}
