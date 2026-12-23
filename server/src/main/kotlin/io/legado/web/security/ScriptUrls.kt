package io.legado.web.security

import io.legado.app.constant.AppPattern
import io.legado.app.model.analyzeRule.OptionInjection
import java.util.concurrent.ConcurrentHashMap

/**
 * 带脚本的书源网址（{{js}}、<js></js>、@js:、网址参数里的 js / bodyJs，图片参数里的 click）：引擎请求时会执行其中的 js。
 *
 * 这些网址本应只来自书源规则（搜索、发现、详情、正文的结果）。前端传回的网址如果带脚本，必须是服务器之前
 * 交给这个用户的（记在这里），否则不能交给引擎，防止没有“添加书源”权限的用户借公共书源执行自己写的 js。
 * 只记带脚本的网址（很少），每个用户最多 [MAX_PER_USER] 条，超过时丢弃最早的。
 */
object ScriptUrls {

    private const val MAX_PER_USER = 20_000

    /**
     * 网址参数里出现 js / bodyJs / click 这几个词就算带脚本，不要求写法规范：引擎用宽松模式解析参数，
     * 冒号写成等号、中间夹注释、用 \u006a 转义都能生效。误判没有影响：书源返回的网址会被记下来
     */
    private val optionScript = Regex("""(?<![\w$])(js|bodyJs|click)(?![\w$])""", RegexOption.IGNORE_CASE)

    fun hasScript(url: String?): Boolean {
        if (url.isNullOrEmpty()) return false
        if (url.contains("{{") && url.contains("}}")) return true
        if (AppPattern.JS_PATTERN.matcher(url).find()) return true
        val option = url.indexOf('{')
        return option >= 0 && optionScript.containsMatchIn(OptionInjection.unescape(url.substring(option)))
    }

    /** (用户, 是否来自他自己的书源) -> 网址 */
    private val trusted = ConcurrentHashMap<Pair<Long, Boolean>, MutableSet<String>>()

    /**
     * 记下服务器交给用户的网址（只记带脚本的）。
     * [own] 表示来自用户自己的书源：里面的脚本是用户能随意写的，不能拿去给公共书源执行
     */
    fun remember(userId: Long, urls: Iterable<String?>, own: Boolean = false) {
        val list = urls.filter { hasScript(it) }
        if (list.isEmpty()) return
        val set = trusted.computeIfAbsent(userId to own) {
            java.util.Collections.newSetFromMap(object : LinkedHashMap<String, Boolean>() {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > MAX_PER_USER
            })
        }
        synchronized(set) { list.forEach { set.add(it!!) } }
    }

    fun remember(userId: Long, vararg urls: String?, own: Boolean = false) = remember(userId, urls.asIterable(), own)

    /** [own] 为 true 时（给用户自己的书源用）两种来源的都算，为 false 时只算公共书源返回的 */
    fun isRemembered(userId: Long, url: String, own: Boolean = false): Boolean =
        contains(userId to false, url) || (own && contains(userId to true, url))

    private fun contains(key: Pair<Long, Boolean>, url: String): Boolean {
        val set = trusted[key] ?: return false
        return synchronized(set) { url in set }
    }

    private val actions = ConcurrentHashMap<Long, MutableSet<String>>()

    /**
     * 书源登录界面、发现页按钮的脚本（action）：前端点击时会传回服务器执行。
     * 和网址一样，只执行服务器交给过这个用户的（按书源区分）
     */
    fun rememberActions(userId: Long, sourceId: Long, list: Iterable<String?>) {
        val items = list.filterNot { it.isNullOrBlank() }.map { "$sourceId\u0000$it" }
        if (items.isEmpty()) return
        val set = actions.computeIfAbsent(userId) {
            java.util.Collections.newSetFromMap(object : LinkedHashMap<String, Boolean>() {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > MAX_PER_USER
            })
        }
        synchronized(set) { items.forEach { set.add(it) } }
    }

    fun isActionRemembered(userId: Long, sourceId: Long, action: String): Boolean {
        val set = actions[userId] ?: return false
        return synchronized(set) { "$sourceId\u0000$action" in set }
    }

    private val imgSrc = Regex("""<img[^>]*?\ssrc\s*=\s*(["'])(.*?)\1""", RegexOption.IGNORE_CASE)

    /** 正文里的图片地址（前端会拿它请求图片代理） */
    fun rememberContentImages(userId: Long, content: String?, own: Boolean = false) {
        if (content.isNullOrEmpty() || !content.contains("<img", true)) return
        // 前端拿到的是浏览器解码后的地址：原文和解码后的都记下
        remember(userId, imgSrc.findAll(content).flatMap { m ->
            val raw = m.groupValues[2]
            sequenceOf(raw, raw.replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&"))
        }.asIterable(), own)
    }
}
