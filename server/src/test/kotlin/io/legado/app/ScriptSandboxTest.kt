package io.legado.app

import com.script.ScriptBindings
import com.script.rhino.RhinoScriptEngine
import com.sun.net.httpserver.HttpServer
import io.legado.web.security.NetworkGuard
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 书源脚本不能读写服务器文件、环境变量，也不能绕过内网防护 */
class ScriptSandboxTest {

    private val dir = Files.createTempDirectory("sandbox").toFile()
    private val secret = dir.resolve("secret.txt").apply { writeText("SECRET") }
    private lateinit var server: HttpServer
    private var hits = 0
    private var allow = ""
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @BeforeTest
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { x ->
            hits++
            if (x.requestURI.path == "/redirect") {
                x.responseHeaders.add("Location", "/page?m=" + x.requestMethod)
                x.sendResponseHeaders(302, -1)
            } else {
                x.responseHeaders.add("Content-Type", "text/html")
                val body = "<p>${x.requestMethod} ${x.requestURI.query}</p>".toByteArray()
                x.sendResponseHeaders(200, body.size.toLong())
                x.responseBody.write(body)
            }
            x.close()
        }
        server.start()
        NetworkGuard.configure { allow }
    }

    @AfterTest
    fun stop() {
        server.stop(0)
        NetworkGuard.resetForTests()
        dir.deleteRecursively()
    }

    private fun eval(js: String): Any? =
        RhinoScriptEngine.eval(js, RhinoScriptEngine.getRuntimeScope(ScriptBindings()))

    private fun blocked(js: String) {
        val r = runCatching { eval(js) }
        assertTrue(r.isFailure, "应该被屏蔽：$js -> ${r.getOrNull()}")
    }

    @Test
    fun filesAndEnvironmentAreNotReachable() {
        val lookup = "Packages.org.apache.commons.text.lookup.StringLookupFactory.INSTANCE"
        blocked("Packages.org.apache.commons.text.StringSubstitutor.createInterpolator().replace('\${file:UTF-8:$secret}')")
        blocked("$lookup.fileStringLookup().lookup('UTF-8:$secret')")
        blocked("$lookup.environmentVariableStringLookup().lookup('PATH')")
        blocked("new Packages.java.util.logging.FileHandler('$dir/x.log')")
        blocked("new java.util.zip.ZipFile('$secret')")
        blocked("new java.util.Scanner(new java.io.File('$secret'))")
        blocked("new Packages.javax.swing.ImageIcon('$secret')")
        blocked("Packages.kotlin.io.FilesKt.readText(null)")
        blocked("Packages.io.legado.app.utils.ACache.Companion.get('..').clear()")
        blocked("Packages.cn.hutool.core.util.URLUtil.getStream(new java.net.URL('$base'))")
        blocked("Packages.cn.hutool.core.io.FileUtil.readUtf8String('$secret')")
        assertFalse(dir.resolve("x.log").exists())
    }

    @Test
    fun systemOnlyExposesHarmlessMembers() {
        // 指定重载的写法和属性写法都不能绕过
        blocked("java.lang.System['getProperty(java.lang.String)']('user.dir')")
        blocked("java.lang.System['getenv()']()")
        blocked("java.lang.System.properties.toString()")
        blocked("java.lang.System.env.toString()")
        blocked("java.lang.System['exit(int)'](0)")
        assertTrue((eval("java.lang.System.currentTimeMillis()") as Number).toLong() > 0)
    }

    @Test
    fun scriptRequestsGoThroughTheNetworkGuard() {
        blocked("new java.net.URL('$base')['openStream()']()")
        blocked("new java.net.URL('$base').content.toString()")
        blocked("org.jsoup.Jsoup.connect('$base').get()")
        blocked("org.jsoup.Jsoup.connect('$base')['execute()']()")
        blocked("org.jsoup.Jsoup.newSession().url('$base').execute()")
        val request = "new Packages.okhttp3.Request.Builder().url('$base/').build()"
        blocked("new Packages.okhttp3.OkHttpClient().newCall($request).execute()")
        blocked("new Packages.okhttp3.OkHttpClient.Builder().build().newCall($request).execute()")
        blocked("new Packages.okhttp3.OkHttpClient().newBuilder().build().newCall($request).execute()")
        assertEquals(0, hits)
    }

    @Test
    fun allowedRequestsStillWork() {
        allow = "127.0.0.1"
        assertEquals("GET a=1", eval("String(org.jsoup.Jsoup.connect('$base/?a=1').get().select('p').text())"))
        assertEquals("POST null", eval("String(org.jsoup.Jsoup.connect('$base/').data('k','v').post().text())"))
        // 重定向：改用 GET，与 jsoup 自己跟随时相同
        assertEquals("GET m=POST", eval("String(org.jsoup.Jsoup.connect('$base/redirect').data('k','v').post().text())"))
        assertEquals(302, (eval("org.jsoup.Jsoup.connect('$base/redirect').followRedirects(false).execute().statusCode()") as Number).toInt())
        assertEquals(
            "<p>GET null</p>",
            eval("String(new Packages.okhttp3.OkHttpClient().newCall(new Packages.okhttp3.Request.Builder().url('$base/').build()).execute().body().string())"),
        )
    }

    @Test
    fun redirectsAreCheckedOnEveryHop() {
        // 第一跳允许，跳转到的地址不允许
        allow = "localhost"
        server.createContext("/hop") { x ->
            x.responseHeaders.add("Location", "$base/page")
            x.sendResponseHeaders(302, -1)
            x.close()
        }
        blocked("org.jsoup.Jsoup.connect('http://localhost:${server.address.port}/hop').get()")
        assertEquals(0, hits)
    }

    /** 真实书源里出现过的写法 */
    @Test
    fun commonClassesStillWork() {
        val ok = mapOf(
            "new java.math.BigInteger('12').toString()" to "12",
            "java.util.Arrays.copyOf(new java.lang.String('abc').getBytes(), 2).length" to "2",
            "java.util.Base64.getEncoder().encodeToString(new java.lang.String('abc').getBytes('UTF-8'))" to "YWJj",
            "Packages.android.util.Base64.encodeToString(new java.lang.String('abc').getBytes(), 2)" to "YWJj",
            "java.security.MessageDigest.getInstance('MD5').digest(new java.lang.String('a').getBytes()).length" to "16",
            "Packages.cn.hutool.crypto.digest.DigestUtil.md5Hex('a')" to "0cc175b9c0f1b6a831c399e269772661",
            "org.jsoup.Jsoup.parse('<a>x</a>').select('a').text()" to "x",
            "org.jsoup.Jsoup.parseBodyFragment('<a>x</a>').body().child(0).tagName()" to "a",
            "org.jsoup.Connection.Method.DELETE.name()" to "DELETE",
            "Packages.okhttp3.HttpUrl.parse('http://a.com/b?c=1').queryParameter('c')" to "1",
            "java.nio.ByteBuffer.allocate(4).capacity()" to "4",
            "new java.text.SimpleDateFormat('yyyy').format(new java.util.Date(0)).length()" to "4",
            "Packages.com.google.gson.JsonParser.parseString('{\"a\":1}').getAsJsonObject().get('a').getAsInt()" to "1",
            "new Packages.com.google.gson.Gson().toJson(new java.util.ArrayList())" to "[]",
            "Packages.com.jayway.jsonpath.JsonPath.parse('{\"a\":[1,2]}').read('$.a').size()" to "2",
            "new java.net.URL('http://a.com/x').getHost()" to "a.com",
            "java.net.URLEncoder.encode('中', 'UTF-8')" to "%E4%B8%AD",
            "java.util.concurrent.TimeUnit.SECONDS.toMillis(1)" to "1000",
            "new java.util.concurrent.ConcurrentHashMap().size()" to "0",
            "var r=new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.ByteArrayInputStream(new java.lang.String('hi').getBytes()))); r.readLine()" to "hi",
            "var c=javax.crypto.Cipher.getInstance('AES/CBC/PKCS5Padding'); var k=new javax.crypto.spec.SecretKeySpec(new java.lang.String('1234567890123456').getBytes(),'AES'); c.init(javax.crypto.Cipher.ENCRYPT_MODE,k,new javax.crypto.spec.IvParameterSpec(k.getEncoded())); c.doFinal(new java.lang.String('a').getBytes()).length" to "16",
            "var J=new JavaImporter(Packages.org.jsoup.nodes.Element,Packages.org.jsoup.Jsoup,Packages.org.jsoup.select.Elements); with(J){ Jsoup.parse('<i>1</i>').text() }" to "1",
            "new java.lang.Runnable({run:function(){}}) != null" to "true",
        )
        ok.forEach { (js, expected) -> assertEquals(expected, eval("String((function(){ return eval(${com.google.gson.Gson().toJson(js)}) })())"), js) }
    }
}
