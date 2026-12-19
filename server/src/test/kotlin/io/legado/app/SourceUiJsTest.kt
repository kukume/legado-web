package io.legado.app

import io.legado.app.data.entities.BookSource
import io.legado.app.help.SourceUiJs
import io.legado.app.help.engine.Engine
import io.legado.app.help.engine.EngineContext
import io.legado.app.help.engine.MemoryEngineStore
import io.legado.app.help.http.CookieStore
import io.legado.web.service.BrowserCookies
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** 书源脚本中和界面、内置浏览器有关的方法 */
class SourceUiJsTest {

    private val source = BookSource(bookSourceUrl = "https://source-ui.test", bookSourceName = "界面测试")

    @BeforeTest
    fun setUp() {
        Engine.store = MemoryEngineStore()
        Engine.webCookieSaver = BrowserCookies::save
    }

    @AfterTest
    fun tearDown() {
        Engine.webCookieSaver = null
    }

    private fun run(ctx: EngineContext, js: String) = runBlocking {
        withContext(Dispatchers.IO + ctx) { source.evalJS(js) { put("java", SourceUiJs(source)) } }
    }

    @Test
    fun showPhotoIsReturnedToTheClient() {
        val ctx = EngineContext(1)
        run(ctx, "java.showPhoto('https://img.test/a.jpg')")
        assertEquals("https://img.test/a.jpg", ctx.photo)
    }

    @Test
    fun webCookieOnlyGoesToTheBrowser() {
        val url = "https://www.example.com"
        run(EngineContext(1), "cookie.setWebCookie('$url', 'a=1; b=2'); cookie.setWebCookie('$url', 'b=3')")
        EngineContext.with(EngineContext(1)) { assertEquals("", CookieStore.getCookie(url)) }
        assertEquals("a=1; b=3", BrowserCookies.forPage(1, "https://account.example.com/login", null))
        // 按用户隔离
        assertEquals("", BrowserCookies.forPage(2, url, null))
    }

    @Test
    fun scriptsCannotReachTheEngineInternals() {
        val r = run(EngineContext(1), "try { String(Packages.io.legado.app.help.engine.Engine.INSTANCE.getStore()) } catch (e) { 'blocked' }")
        assertEquals("blocked", r.toString())
    }
}
