package io.legado.web.service

import io.legado.app.utils.ChineseUtils
import io.legado.web.db.UserPrefs
import io.legado.web.db.dbQuery
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll

/**
 * 正文和章节名的简繁转换，与 App 的“中文简繁体转换”相同（App 的设置项 chineseConverterType），
 * 每个用户一个设置，对所有书生效
 */
enum class ChineseConvert(private val transform: (String) -> String) {
    OFF({ it }),
    /** 繁体转简体 */
    T2S(ChineseUtils::t2s),
    /** 简体转繁体 */
    S2T(ChineseUtils::s2t);

    /** 图片标签里的地址和参数不转换，否则图片打不开 */
    fun convert(text: String): String {
        if (this == OFF || text.isEmpty()) return text
        return buildString(text.length) {
            var last = 0
            for (m in imgTag.findAll(text)) {
                append(plain(text.substring(last, m.range.first))).append(m.value)
                last = m.range.last + 1
            }
            append(plain(if (last == 0) text else text.substring(last)))
        }
    }

    private fun plain(text: String) = if (text.isEmpty()) text else runCatching { transform(text) }.getOrDefault(text)

    companion object {
        /** 用户偏好的 key，值为 0 关闭、1 繁体转简体、2 简体转繁体 */
        const val PREF_KEY = "chineseConverterType"

        private val imgTag = Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE)

        private val lineBreak = Regex("[\\r\\n]")

        fun parse(value: String?): ChineseConvert = entries.getOrNull(value?.trim()?.toIntOrNull() ?: 0) ?: OFF

        /**
         * 阅读进度里的章节名 [shown] 是转换后的，和书源的目录比较时要用目录里的原名 [original]。
         * 两者不是同一章（目录更新后章节移动了）时仍用进度里的
         */
        fun originalTitle(shown: String?, original: String?): String? {
            if (shown == null || original == null) return shown ?: original
            val name = original.replace(lineBreak, "").trim()
            return if (entries.any { it.convert(name) == shown.trim() }) name else shown
        }

        suspend fun of(userId: Long): ChineseConvert = parse(
            dbQuery {
                UserPrefs.selectAll().where { (UserPrefs.userId eq userId) and (UserPrefs.key eq PREF_KEY) }
                    .firstOrNull()?.get(UserPrefs.value)
            },
        )
    }
}
