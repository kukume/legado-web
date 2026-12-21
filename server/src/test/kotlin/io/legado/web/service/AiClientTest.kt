package io.legado.web.service

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.legado.app.help.engine.Engine
import io.legado.web.security.SecretBox
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AiClientTest {

    private var server: HttpServer? = null

    @AfterTest
    fun stop() {
        server?.stop(0)
    }

    private fun serve(handler: (HttpExchange) -> Unit): AiConfig {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.executor = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        s.createContext("/v1/chat/completions") { handler(it) }
        s.start()
        server = s
        return AiConfig("http://127.0.0.1:${s.address.port}/v1/", "test-key", "test-model")
    }

    private fun HttpExchange.reply(code: Int, type: String, body: String) {
        responseHeaders.add("Content-Type", type)
        val bytes = body.toByteArray()
        sendResponseHeaders(code, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private fun delta(text: String, finish: String? = null) =
        """data: {"choices":[{"delta":{"content":${com.google.gson.Gson().toJson(text)}},"finish_reason":${finish?.let { "\"$it\"" }}}]}""" + "\n\n"

    @Test
    fun streamsDeltasAndHidesThinking() = runBlocking {
        var auth: String? = null
        var body = ""
        val config = serve {
            auth = it.requestHeaders.getFirst("Authorization")
            body = it.requestBody.readBytes().decodeToString()
            it.reply(
                200, "text/event-stream",
                ": comment\n\n" + delta("<thi") + delta("nk>先想想") + delta("</think>\n\n第一") + delta("段") + delta("", "stop") + "data: [DONE]\n\n",
            )
        }
        val deltas = mutableListOf<String>()
        val r = AiClient.chat(config, "系统", "正文") { deltas.add(it) }
        assertEquals(AiClient.Reply("第一段", true), r)
        assertEquals(listOf("第一", "段"), deltas)
        assertEquals("Bearer test-key", auth)
        val json = JsonParser.parseString(body).asJsonObject
        assertEquals("test-model", json.get("model").asString)
        assertTrue(json.get("stream").asBoolean)
        assertEquals("正文", json.getAsJsonArray("messages")[1].asJsonObject.get("content").asString)
    }

    @Test
    fun acceptsNonStreamingJson() = runBlocking {
        val config = serve { it.reply(200, "application/json", """{"choices":[{"message":{"content":"整段"},"finish_reason":"length"}]}""") }
        assertEquals(AiClient.Reply("整段", false), AiClient.chat(config, "", ""))
    }

    @Test
    fun reportsErrors() {
        fun message(code: Int, type: String, body: String): String {
            val config = serve { it.reply(code, type, body) }
            return assertFailsWith<AiException> { runBlocking { AiClient.chat(config, "", "") } }.message!!.also { stop() }
        }
        assertEquals("AI 接口拒绝访问，请检查密钥（HTTP 401）", message(401, "application/json", """{"error":{"message":"bad key"}}"""))
        assertEquals("AI 接口返回错误：context too long", message(400, "application/json", """{"error":{"message":"context too long"}}"""))
        assertEquals("AI 接口返回错误：HTTP 500", message(500, "text/html", "<html>"))
        assertEquals("AI 接口返回错误：overloaded", message(200, "text/event-stream", """data: {"error":"overloaded"}""" + "\n\n"))
        // 地址填成了网站首页
        assertEquals("AI 没有返回内容，请检查接口地址和模型名称", message(200, "text/html", "<html></html>"))
    }

    /** 用户关掉面板后断开与接口的连接，不再继续生成 */
    @Test
    fun cancellingClosesTheConnection() = runBlocking {
        val closed = CompletableDeferred<Unit>()
        val config = serve { ex ->
            ex.responseHeaders.add("Content-Type", "text/event-stream")
            ex.sendResponseHeaders(200, 0)
            try {
                while (true) {
                    ex.responseBody.write(delta("字").toByteArray())
                    ex.responseBody.flush()
                    Thread.sleep(20)
                }
            } catch (_: java.io.IOException) {
                closed.complete(Unit)
            }
        }
        val first = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) { AiClient.chat(config, "", "") { first.complete(Unit) } }
        withTimeout(10_000) {
            first.await()
            job.cancelAndJoin()
            closed.await()
        }
    }

    @Test
    fun endpointAcceptsBothForms() {
        assertEquals("https://a.test/v1/chat/completions", AiClient.endpoint(" https://a.test/v1/ "))
        assertEquals("https://a.test/x/chat/completions", AiClient.endpoint("https://a.test/x/chat/completions"))
    }

    @Test
    fun splitsLongTextByParagraph() {
        assertEquals(listOf("甲乙"), AiService.split("甲乙", 5))
        val parts = AiService.split("一二三\n四五\n六七八九十甲乙丙\n丁", 6)
        assertEquals(listOf("一二三\n四五", "六七八九十甲", "乙丙", "丁"), parts)
        assertTrue(parts.all { it.length <= 6 })
    }

    @Test
    fun plainTextDropsTags() {
        assertEquals("第一段\n第二段\n第三段", AiService.plainText("　　第一段<br>第二段<img src=\"a.jpg\">\n\n　　第三段"))
    }

    @Test
    fun secretsAreEncryptedPerPurpose() {
        Engine.secret = "unit-test"
        val box = SecretBox("ai")
        val enc = box.encrypt("value")
        assertFalse(enc.contains("value"))
        assertNotEquals(enc, box.encrypt("value"))
        assertEquals("value", box.decrypt(enc))
        assertNull(SecretBox("webdav").decrypt(enc))
        assertNull(box.decrypt("broken"))
    }
}
