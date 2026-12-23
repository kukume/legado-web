package io.legado.app.model.analyzeRule

/**
 * 网址参数注入：搜索关键字、段评参数、书名、书源变量等由用户填写的文字会被书源规则拼进网址，如
 * `/s,{"method":"POST","body":"q={{key}}"}`。文字里写 `","js":"…` 就能给网址加上 js 参数，
 * 借公共书源执行用户自己写的脚本。
 */
object OptionInjection {

    /** Gson 宽松模式下，键和冒号（或等号）之间允许出现的空白和注释 */
    private const val GAP = """(?:\s|/\*[\s\S]*?\*/|//[^\n]*\n|#[^\n]*\n)*+"""
    private val scriptKey = Regex("""(?<![\w$])(?:js|bodyJs)["']?$GAP[:=]""")
    private val unicode = Regex("""\\u([0-9a-fA-F]{4})""")

    /** 还原 \u006a 这样的转义 */
    fun unescape(text: String): String =
        if (!text.contains("\\u")) text else unicode.replace(text) { it.groupValues[1].toInt(16).toChar().toString() }

    /** 文字里带有 js / bodyJs 参数的写法 */
    fun hasScriptKey(text: String?): Boolean =
        !text.isNullOrEmpty() && scriptKey.containsMatchIn(unescape(text))
}
