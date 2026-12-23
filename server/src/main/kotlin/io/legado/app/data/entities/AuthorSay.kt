package io.legado.app.data.entities

import io.legado.app.model.analyzeRule.ReviewRuleParser
import io.legado.app.utils.GSON
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.fromJsonObject
import org.apache.commons.text.StringEscapeUtils

/**
 * 作家说：作者在这一章末尾写的话，每章最多一条，不属于正文。
 * 由正文规则的 authorSay（或纯 JS 书源的 getAuthorSay）返回，可以是文字，也可以是
 * {"text":"","name":"","avatar":"","time":"","img":""} 格式的 JSON。text 里可以夹带 <img> 小图
 */
data class AuthorSay(
    val text: String? = null,
    val name: String? = null,
    val avatar: String? = null,
    val time: String? = null,
    val img: String? = null,
) {
    companion object {
        private val lineTag = Regex("""</?(?:div|p|br|hr|h\d|article|dd|dl|li)\b[^>]*>""", RegexOption.IGNORE_CASE)
        private val otherTag = Regex("""</?(?!img\b)[a-z][^<>]*>|<!--.*?-->""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        private val jsonStart = Regex("^\\{\\s*\"")

        internal fun isJsonObject(value: String) = jsonStart.containsMatchIn(value) && value.endsWith("}")

        /** 没有内容时返回 null */
        fun parse(raw: String?, baseUrl: String): AuthorSay? {
            val value = raw?.trim().orEmpty()
            if (value.isEmpty() || value == "null" || value == "undefined") return null
            // 对象里没有 text 和 img 也算没有内容；其他 {…} 是普通文字
            val map = if (value == "{}" || isJsonObject(value)) {
                GSON.fromJsonObject<Map<String, Any?>>(value).getOrNull()
            } else null
            if (map == null) return text(value, baseUrl)?.let { AuthorSay(it) }
            fun str(key: String) = map[key]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            fun url(key: String) = str(key)?.let { NetworkUtils.getAbsoluteURL(baseUrl, it) }
            val say = AuthorSay(str("text")?.let { text(it, baseUrl) }, str("name"), url("avatar"), str("time"), url("img"))
            return say.takeIf { it.text != null || it.img != null }
        }

        /** 整理成按行分隔的文字，只保留 <img> */
        private fun text(html: String, baseUrl: String): String? {
            val s = StringEscapeUtils.unescapeHtml4(html.replace(lineTag, "\n").replace(otherTag, ""))
            val lines = s.lines().map { it.trim { c -> c.isWhitespace() || c == '\u3000' } }.filter { it.isNotEmpty() }
            return ReviewRuleParser.absoluteInlineImages(lines.joinToString("\n"), baseUrl)?.takeIf { it.isNotEmpty() }
        }
    }
}
