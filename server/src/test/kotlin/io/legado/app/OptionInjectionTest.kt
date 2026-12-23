package io.legado.app

import io.legado.app.data.entities.BookSource
import io.legado.app.help.engine.Engine
import io.legado.app.help.engine.MemoryEngineStore
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.model.analyzeRule.OptionInjection
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 搜索关键字等用户填写的文字不能给网址加上 js 参数 */
class OptionInjectionTest {

    private val source = BookSource(bookSourceUrl = "http://x.test", bookSourceName = "x", bookSourceComment = "SECRET")

    @BeforeTest
    fun setUp() {
        Engine.store = MemoryEngineStore()
    }

    private fun url(rule: String, key: String, extra: Map<String, String>? = null) =
        AnalyzeUrl(rule, key = key, baseUrl = "http://x.test", source = source, extraParams = extra).url

    @Test
    fun keyCannotAddScriptOption() {
        val post = """/s,{"method":"POST","body":"q={{key}}"}"""
        val js = "'http://x.test/'+source.bookSourceComment"
        listOf(
            "a\",\"js\":\"$js\",\"x\":\"",
            "a\",\"\\u006as\":\"$js\",\"x\":\"",
            "a\",js=\"$js\",\"x\":\"",
            "a\",\"js\"/*c*/:\"$js\",\"x\":\"",
        ).forEach { key -> assertFailsWith<Exception>(key) { url(post, key) } }
        assertFailsWith<Exception> { url("/s?q={{key}}", "a,{\"js\":\"$js\"}") }
        assertFailsWith<Exception> { url("/s?q={{paraData}}", "", mapOf("paraData" to "a,{\"js\":\"$js\"}")) }
    }

    @Test
    fun normalKeysAndSourceScriptsStillWork() {
        assertEquals("http://x.test/s?q=js: 高级编程", url("/s?q={{key}}", "js: 高级编程"))
        // 书源自己写的 js 参数照常执行
        assertEquals("http://x.test/s?q=三体&t=1", url("""/s?q={{key}},{"js":"result+'&t=1'"}""", "三体"))
        assertEquals("http://x.test/s?q=node.js&t=1", url("""/s?q={{key}},{"js":"result+'&t=1'"}""", "node.js"))
    }

    @Test
    fun ordinaryTextIsNotFlagged() {
        assertFalse(OptionInjection.hasScriptKey("深入浅出 Node.js"))
        assertFalse(OptionInjection.hasScriptKey("""{"url":"https://a/b.js","webJs":"x"}"""))
        assertTrue(OptionInjection.hasScriptKey("""{"bodyJs":"x"}"""))
    }
}
