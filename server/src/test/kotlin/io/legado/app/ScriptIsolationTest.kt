package io.legado.app

import com.sun.net.httpserver.HttpServer
import io.legado.app.data.entities.BookSource
import io.legado.app.help.engine.Engine
import io.legado.app.help.engine.MemoryEngineStore
import io.legado.app.model.SharedJsScope
import io.legado.app.model.jsSource.JsSourceEngine
import io.legado.web.engine.runEngine
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** jsLib 的状态按用户和书源隔离；大量脚本同时请求网络时不会卡死 */
class ScriptIsolationTest {

    private lateinit var server: HttpServer
    private val pool = Executors.newCachedThreadPool()
    private val base get() = "http://127.0.0.1:${server.address.port}"
    private val libVersion = AtomicInteger(1)

    @BeforeTest
    fun setUp() {
        Engine.store = MemoryEngineStore()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = pool
        server.createContext("/") { ex ->
            if (ex.requestURI.path == "/slow") Thread.sleep(50)
            val body = if (ex.requestURI.path == "/lib.js") "function version() { return '${libVersion.get()}' }" else "ok"
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @AfterTest
    fun tearDown() {
        server.stop(0)
        pool.shutdownNow()
    }

    private suspend fun call(user: Long, source: String, lib: String?, js: String): String? = runEngine(user) {
        JsSourceEngine(
            BookSource(bookSourceUrl = "https://$source.test", bookSourceName = source, jsLib = lib, mainJs = "function run() { return String($js) }"),
            coroutineContext,
        ).callFunction("run", emptyList())
    }

    @Test
    fun jsLibStateIsPerUserAndSource() = runBlocking {
        val lib = "var state = { n: 0 }; function next() { return ++state.n }"
        assertEquals("1", call(1, "a", lib, "next()"))
        // 同一用户的同一书源共享状态
        assertEquals("2", call(1, "a", lib, "next()"))
        assertEquals("1", call(1, "b", lib, "next()"))
        assertEquals("1", call(2, "a", lib, "next()"))
        assertEquals("3", call(1, "a", lib, "next()"))
        // 刷新只清除当前用户的
        runEngine(1) { SharedJsScope.remove(lib) }
        assertEquals("1", call(1, "a", lib, "next()"))
        assertEquals("2", call(2, "a", lib, "next()"))
    }

    @Test
    fun refreshDownloadsRemoteLibraryAgain() = runBlocking {
        val lib = """{"lib":"$base/lib.js"}"""
        assertEquals("1", call(1, "remote", lib, "version()"))
        libVersion.set(2)
        assertEquals("1", call(1, "remote", lib, "version()"))
        runEngine(1) { SharedJsScope.remove(lib) }
        assertEquals("2", call(1, "remote", lib, "version()"))
    }

    @Test
    fun manyBlockingScriptsDoNotDeadlock() = runBlocking {
        withTimeout(40_000) {
            val single = (1..100).map { i -> async { call(1, "s$i", null, "java.ajax('$base/slow')") } }.awaitAll()
            assertEquals(List(100) { "ok" }, single)
            val all = (1..80).map { i -> async { call(1, "m$i", null, "java.ajaxAll(['$base/slow', '$base/slow']).length") } }.awaitAll()
            assertEquals(List(80) { "2" }, all)
        }
    }
}
