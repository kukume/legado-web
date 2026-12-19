package io.legado.app

import io.legado.app.data.entities.BookSource
import io.legado.app.help.engine.Engine
import io.legado.app.help.engine.EngineContext
import io.legado.app.help.engine.MemoryEngineStore
import io.legado.app.model.jsSource.JsSourceEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** 纯 JS 书源（mainJs）：函数定义、运行时变量、回调和返回值 */
class JsSourceEngineTest {

    @BeforeTest
    fun setUp() {
        Engine.store = MemoryEngineStore()
    }

    private fun call(mainJs: String, name: String, vararg args: Pair<String, Any?>, jsLib: String? = null): String? = runBlocking {
        withContext(Dispatchers.IO + EngineContext(1)) {
            val source = BookSource(
                bookSourceUrl = "https://js-source.test", bookSourceName = "纯 JS 书源", mainJs = mainJs, jsLib = jsLib,
            )
            JsSourceEngine(source, coroutineContext).callFunction(name, args.toList())
        }
    }

    @Test
    fun returnsObjectsAsJson() {
        val js = "function search(key, page) { return [{ name: key + page, url: source.getKey() }] }"
        assertEquals("""[{"name":"书1","url":"https://js-source.test"}]""", call(js, "search", "key" to "书", "page" to 1))
    }

    @Test
    fun arrowAndExpressionFunctions() {
        assertEquals("a", call("var search = (key) => key", "search", "key" to "a"))
        assertEquals("b", call("const search = function (key) { return key }", "search", "key" to "b"))
    }

    @Test
    fun runtimeBindingsInsideFunctionsAndEval() {
        val js = """
            var prefix = 'p-'
            function search(key) {
                var e = eval
                return prefix + libTag() + '-' + typeof java.md5Encode + '-' + (0, eval)('prefix') + e('source.getKey()')
            }
        """.trimIndent()
        assertEquals(
            "p-https://js-source.test-function-p-https://js-source.test",
            call(js, "search", "key" to "x", jsLib = "function libTag() { return source.getKey() }"),
        )
    }

    @Test
    fun callbacksPassedToJava() {
        val js = """
            function search(key) {
                var out = []
                java.singleFlight('sf', function () { out.push(source.getKey()) })
                java.lock('lk', () => { out.push(typeof this.java) })
                return out.join(' ')
            }
        """.trimIndent()
        assertEquals("https://js-source.test object", call(js, "search", "key" to "x"))
    }
}
