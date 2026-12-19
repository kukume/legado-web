package io.legado.app

import io.legado.app.data.entities.BookSource
import io.legado.app.help.engine.Engine
import io.legado.app.help.engine.EngineContext
import io.legado.app.help.engine.MemoryEngineStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 书源依赖的 Rhino 旧作用域行为（由代理变量 RealmScope 恢复）和常用语法。
 * 升级 Rhino 版本后，这些行为必须保持不变
 */
class JsEngineTest {

    @BeforeTest
    fun setUp() {
        Engine.store = MemoryEngineStore()
    }

    private fun source(jsLib: String? = null) = BookSource(
        bookSourceUrl = "https://js-engine.test",
        bookSourceName = "引擎测试",
        jsLib = jsLib,
    )

    private fun eval(source: BookSource, js: String): String = runBlocking {
        withContext(Dispatchers.IO + EngineContext(1)) { source.evalJS(js).toString() }
    }

    @Test
    fun jsLibFunctionsSeeTheCallersBindingsThroughThis() {
        // 公共 JS 库只加载一次、放在共享作用域里；库里的函数靠 this 读取当次调用的 java、source
        val s = source(
            """
            function libJava() { return typeof this.java }
            function libSource() { return String(this.source.getKey()) }
            """.trimIndent()
        )
        assertEquals("object", eval(s, "libJava()"))
        assertEquals("https://js-engine.test", eval(s, "libSource()"))
    }

    @Test
    fun jsLibFreeVariablesSeeTheCallersBindings() {
        // 库函数里直接写 java、source：不能落到 Rhino 自带的 java 包上
        val s = source(
            """
            function libFreeJava() { return typeof java.md5Encode }
            function libFreeSource() { return String(source.getKey()) }
            function libWrite() { this.saved = 'v1'; return this.saved + '/' + saved }
            """.trimIndent()
        )
        assertEquals("function", eval(s, "libFreeJava()"))
        assertEquals("https://js-engine.test", eval(s, "libFreeSource()"))
        assertEquals("v1/v1", eval(s, "libWrite()"))
        // 写到了当次调用上，下次调用看不到，也不会污染共享的库
        assertEquals("undefined", eval(s, "typeof saved"))
    }

    @Test
    fun indirectEvalSeesJsLibAndCallerWithoutJsLib() {
        // 没有 jsLib 的书源，间接 eval 也要看到当次调用的变量
        assertEquals("object", eval(source(), "(0, eval)('typeof source')"))
        // 间接 eval 里能调用 jsLib 定义的函数
        val s = source("function libValue() { return 'lib' }")
        assertEquals("lib", eval(s, "(0, eval)('libValue()')"))
    }

    @Test
    fun javaPackagesStillWork() {
        // 书源常用 Packages / JavaImporter 访问 Java 类
        val s = source("function libPkg() { return String(Packages.java.lang.Math.max(1, 0)) }")
        assertEquals("1", eval(s, "String(Packages.java.lang.Math.max(1, 0))"))
        assertEquals("1", eval(s, "libPkg()"))
        // 书源的写法：JavaImporter() + importPackage(Packages.xxx)
        assertEquals(
            "ab",
            eval(s, "var J = new JavaImporter(); J.importPackage(Packages.java.lang); with (J) { String(new StringBuilder('a').append('b')) }"),
        )
    }

    @Test
    fun indirectEvalRunsInTheCallersScope() {
        val s = source("function libEval(code) { var e = eval; return e(code) }")
        assertEquals("object", eval(s, "(0, eval)('typeof source')"))
        assertEquals("object", eval(s, "var e = eval; e('typeof source')"))
        assertEquals("object", eval(s, "libEval('typeof source')"))
    }

    @Test
    fun functionConstructorSeesTheCallersBindings() {
        // source 只存在于当次调用的作用域里，共享作用域里没有
        val s = source("function libFn() { return new Function('return typeof source')() }")
        assertEquals("object", eval(s, "new Function('return typeof source')()"))
        assertEquals("object", eval(s, "libFn()"))
    }

    @Test
    fun javaExceptionsCanBeCaught() {
        val r = eval(
            source(),
            "try { java.strToBytes('a', 'no-such-charset'); 'no error' } " +
                "catch (e) { String(e).indexOf('UnsupportedCharset') >= 0 ? 'caught' : String(e) }",
        )
        assertEquals("caught", r)
    }

    @Test
    fun commonModernSyntax() {
        val s = source()
        // Rhino 1.9.3 还不支持 for (const v of …)，用 let / var
        assertEquals("6", eval(s, "var n = 0; for (let v of [1, 2, 3]) n += v; String(n)"))
        assertEquals("3", eval(s, "String([...[1, 2], 3].length)"))
        assertEquals("3", eval(s, "var o = { ...{ a: 1 }, b: 2 }; String(o.a + o.b)"))
        assertEquals("1,2", eval(s, "function* g() { yield 1; yield 2 } [...g()].join()"))
        assertEquals("2024", eval(s, "/(?<y>\\d{4})/.exec('in 2024').groups.y"))
        assertEquals("x-y", eval(s, "var a = { b: null }; (a.b?.c ?? 'x') + '-' + `y`"))
    }
}
