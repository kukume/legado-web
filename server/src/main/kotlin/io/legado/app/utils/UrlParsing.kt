package io.legado.app.utils

import java.net.MalformedURLException
import java.net.URL

/**
 * 解析书源中的地址。
 * JDK 建议改用 URI.toURL()，但 URI 会拒绝未编码的空格、“|”、“{}”等字符，
 * 书源里这样的地址很常见，所以仍使用宽松的 URL 构造函数，只在这里忽略弃用警告。
 */
@Suppress("DEPRECATION")
@Throws(MalformedURLException::class)
fun parseUrl(url: String): URL = URL(url)

/** 以 [base] 为基准解析相对地址 */
@Suppress("DEPRECATION")
@Throws(MalformedURLException::class)
fun parseUrl(base: URL?, url: String): URL = URL(base, url)
