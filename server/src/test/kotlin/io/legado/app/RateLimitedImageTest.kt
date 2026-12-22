package io.legado.app

import com.sun.net.httpserver.HttpServer
import io.legado.app.data.entities.BookSource
import io.legado.app.help.engine.Engine
import io.legado.app.help.engine.MemoryEngineStore
import io.legado.app.model.analyzeRule.AnalyzeUrl
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 封面和头像不占用书源的并发率，其他图片仍然受限制 */
class RateLimitedImageTest {

    private lateinit var server: HttpServer
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @BeforeTest
    fun start() {
        Engine.store = MemoryEngineStore()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { x ->
            x.sendResponseHeaders(200, 2)
            x.responseBody.write("ok".toByteArray())
            x.close()
        }
        server.start()
    }

    @AfterTest
    fun stop() = server.stop(0)

    private suspend fun load(source: BookSource, skip: Boolean) {
        AnalyzeUrl("$base/a.png", source = source).getResponseAwait(skipRateLimit = skip).use {
            assertEquals("ok", it.body.string())
        }
    }

    private inline fun millis(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1_000_000
    }

    @Test
    fun skippedImagesNeitherWaitNorTakeASlot() = runBlocking {
        val source = BookSource(bookSourceUrl = base, concurrentRate = "3000")
        // 5 个头像不排队，之后的第一个普通请求也不用等
        val free = millis {
            repeat(5) { load(source, true) }
            load(source, false)
        }
        assertTrue(free < 2_500, "用了 $free 毫秒")
        // 普通图片仍然要等间隔
        val limited = millis { load(source, false) }
        assertTrue(limited >= 2_500, "只用了 $limited 毫秒")
    }
}
