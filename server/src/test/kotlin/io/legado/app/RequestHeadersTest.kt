package io.legado.app

import com.sun.net.httpserver.HttpServer
import io.legado.app.help.engine.Engine
import io.legado.app.help.engine.EngineContext
import io.legado.app.help.engine.MemoryEngineStore
import io.legado.app.help.http.newCallStrResponse
import io.legado.app.help.http.okHttpClient
import io.legado.app.help.http.proxyOption
import io.legado.app.help.http.webPageHeaders
import io.legado.app.model.analyzeRule.AnalyzeUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class RequestHeadersTest {

    @Test
    fun proxyIsNotARequestHeader() = runBlocking {
        Engine.store = MemoryEngineStore()
        withContext(Dispatchers.IO + EngineContext(1)) {
            val url = AnalyzeUrl("https://example.com/a", headerMapF = mapOf(" Proxy " to " http://127.0.0.1:1 ", "Referer" to "r"))
            assertEquals("r", url.headerMap["Referer"])
            assertEquals(emptyList(), url.headerMap.keys.filter { it.trim().equals("proxy", true) })
        }
        assertEquals("http://127.0.0.1:1", proxyOption(mapOf(" Proxy " to " http://127.0.0.1:1 ", "proxy" to "http://127.0.0.1:1")))
        assertNull(proxyOption(mapOf("proxy" to " ")))
        assertFailsWith<Exception> { proxyOption(mapOf("proxy" to "http://127.0.0.1:1", "PROXY" to "http://127.0.0.1:2")) }
        assertEquals(
            mapOf("Referer" to "r"),
            webPageHeaders(mapOf("PROXY " to "x", "Proxy-Authorization" to "y", "CookieJar" to "1", "Referer" to "r")),
        )
    }

    @Test
    fun decompressesWhenSourceSetsAcceptEncoding() = runBlocking {
        val gz = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write("正文".toByteArray()) } }.toByteArray()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            ex.responseHeaders.add("Content-Encoding", "gzip")
            ex.responseHeaders.add("Content-Type", "text/plain; charset=utf-8")
            ex.sendResponseHeaders(200, gz.size.toLong())
            ex.responseBody.use { it.write(gz) }
        }
        server.start()
        try {
            val address = "http://127.0.0.1:${server.address.port}/"
            assertEquals("正文", okHttpClient.newCallStrResponse { url(address); header("Accept-Encoding", "gzip") }.body)
            assertEquals("正文", okHttpClient.newCallStrResponse { url(address) }.body)
        } finally {
            server.stop(0)
        }
    }
}
