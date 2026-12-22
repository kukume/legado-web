package com.script.rhino

import io.legado.web.security.NetworkGuard
import org.jsoup.Connection
import org.jsoup.internal.StringUtil
import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Context
import org.mozilla.javascript.ScriptRuntime
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.lc.type.TypeInfo
import java.io.IOException
import java.net.InetSocketAddress

/**
 * 脚本里 org.jsoup.Jsoup.connect(..) 得到的连接。jsoup 自己发请求，不经过 OkHttp 的 NetworkGuard.socketFactory，
 * 所以把发请求的 execute / get / post 换成先检查目标主机的版本；重定向也在这里跟随，每一跳都检查。
 *
 * 检查时解析出的地址会进 JVM 的 DNS 缓存，紧接着 jsoup 连接时用的是同一个结果（与 JsExtensions.guardedJsoup 相同）
 */
class GuardedJsoupConnection(scope: Scriptable?, private val connection: Connection) :
    CatchableNativeJavaObject(scope, connection, Connection::class.java) {

    override fun get(name: String, start: Scriptable): Any? = when (memberName(name)) {
        "execute" -> function { execute() }
        "get" -> function { connection.method(Connection.Method.GET); execute().parse() }
        "post" -> function { connection.method(Connection.Method.POST); execute().parse() }
        else -> super.get(name, start)
    }

    private fun function(block: () -> Any): BaseFunction = object : BaseFunction() {
        override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable?, args: Array<out Any?>): Any? {
            val result = try {
                block()
            } catch (e: IOException) {
                throw Context.throwAsScriptRuntimeEx(e)
            }
            return cx.wrapFactory.wrap(cx, scope, result, TypeInfo.NONE)
        }
    }.also { f -> parentScope?.let { ScriptRuntime.setFunctionProtoAndParent(f, Context.getCurrentContext(), it) } }

    private fun execute(): Connection.Response {
        val request = connection.request()
        val follow = request.followRedirects()
        request.followRedirects(false)
        try {
            repeat(MAX_REDIRECTS) {
                NetworkGuard.checkHost(request.url().host)
                (request.proxy()?.address() as? InetSocketAddress)?.let { NetworkGuard.checkHost(it.hostString) }
                val response = connection.execute()
                val location = response.header("Location")
                if (!follow || location == null) return response
                // 与 jsoup 自己跟随重定向时相同：307 以外改用 GET，不再带请求体
                if (response.statusCode() != 307) {
                    request.method(Connection.Method.GET)
                    request.data().clear()
                    request.requestBody(null)
                    request.removeHeader("Content-Type")
                }
                request.url(StringUtil.resolve(request.url(), location))
            }
            throw IOException("重定向次数过多")
        } finally {
            request.followRedirects(follow)
        }
    }

    private companion object {
        const val MAX_REDIRECTS = 20
    }
}
