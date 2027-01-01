package io.legado.app.model

import io.legado.app.utils.LruCache
import com.google.gson.reflect.TypeToken
import com.script.CompiledScript
import com.script.ScriptBindings
import com.script.SharedGlobalStateHandle
import com.script.rhino.RhinoScriptEngine
import io.legado.app.constant.AppLog
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.engine.EngineContext
import io.legado.app.help.http.newCallStrResponse
import io.legado.app.help.http.okHttpClient
import io.legado.app.utils.ACache
import io.legado.app.utils.GSON
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.ignoreErrors
import io.legado.app.utils.isAbsUrl
import io.legado.app.utils.isJsonObject
import kotlinx.coroutines.runBlocking
import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Context
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import java.io.File
import java.lang.ref.WeakReference
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext

object SharedJsScope {

    private val cacheFolder by lazy { File(io.legado.app.help.engine.Engine.cacheDir, "shareJs") }
    private val aCache by lazy { ACache.get(cacheFolder) }

    /** 正在下载的远程 jsLib 文件；刷新后旧的下载不再写入缓存 */
    private val downloads = HashMap<String, Lazy<Result<String>>>()
    private val downloadLock = Any()

    /** 编译结果按脚本内容缓存：每个用户的每个书源各运行一次 jsLib，但不必重复编译 */
    private val compiledLibraries = object : LruCache<String, Lazy<CompiledScript>>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Lazy<CompiledScript>) = maxOf(64 * 1024, key.length)
    }
    private const val CRYPTO_JS_ASSET = "scripts/cryptojs.min.js"
    private const val SECURE_RANDOM_BINDING = "__legadoSecureRandomInt"

    @Volatile
    private var cryptoJsText: String? = null
    private val cryptoTextLock = Any()

    @Volatile
    private var cryptoJsScript: CompiledScript? = null
    private val cryptoCompileLock = Any()

    private val cryptoScopeMap = LruCache<CryptoScopeKey, WeakReference<ScriptBindings>>(16)
    private val cryptoScopeLock = Any()
    private val cryptoScopeCreationLocks =
        ConcurrentHashMap<CryptoScopeKey, ScopeCreationLock>()
    private val secureRandom by lazy { SecureRandom() }

    private fun loadCryptoJs(): String? {
        cryptoJsText?.let { return it }
        synchronized(cryptoTextLock) {
            cryptoJsText?.let { return it }
            return try {
                (SharedJsScope::class.java.classLoader.getResourceAsStream(CRYPTO_JS_ASSET)
                    ?: error("$CRYPTO_JS_ASSET not found")).bufferedReader().use { reader ->
                    reader.readText().also { cryptoJsText = it }
                }
            } catch (error: Exception) {
                val message = "加载CryptoJS失败: ${error.message}"
                ignoreErrors {
                    Debug.log(message)
                    AppLog.putDebug(message, error)
                }
                null
            }
        }
    }

    fun getCryptoScope(owner: Any, coroutineContext: CoroutineContext?): ScriptBindings? {
        val cryptoJs = getCompiledCryptoJs() ?: return null
        val key = CryptoScopeKey(owner, Thread.currentThread())
        getCachedCryptoScope(key)?.let { return it }
        val creationLock = acquireScopeCreationLock(cryptoScopeCreationLocks, key)
        try {
            return synchronized(creationLock.monitor) {
                getCachedCryptoScope(key) ?: createScope().also { scope ->
                    evaluateCryptoJs(cryptoJs, scope, coroutineContext)
                    preventExtensions(scope)
                    synchronized(cryptoScopeLock) {
                        cryptoScopeMap.put(key, WeakReference(scope))
                    }
                }
            }
        } finally {
            releaseScopeCreationLock(cryptoScopeCreationLocks, key, creationLock)
        }
    }

    internal fun installCryptoJs(
        scope: ScriptBindings,
        coroutineContext: CoroutineContext?,
    ): Boolean {
        val cryptoJs = getCompiledCryptoJs() ?: return false
        evaluateCryptoJs(cryptoJs, scope, coroutineContext)
        return true
    }

    /** [state] 为当前用户、当前书源的共享状态：不同用户、不同书源的 jsLib 对象和变量互不影响 */
    fun getScope(
        jsLib: String?,
        coroutineContext: CoroutineContext?,
        state: SharedGlobalStateHandle,
    ): ScriptBindings? {
        if (jsLib.isNullOrBlank()) return null
        return state.getOrCreateLibrary {
            createScope().also { scope ->
                installCryptoJs(scope, coroutineContext)
                evaluateJsLib(jsLib, scope, coroutineContext)
                preventExtensions(scope)
            }
        }
    }

    /** 刷新 jsLib：重新下载远程文件，并清除当前用户用到它的书源的状态（其他用户正在使用的不受影响） */
    fun remove(jsLib: String?) {
        if (jsLib.isNullOrBlank()) return
        val files = libraryFiles(jsLib)
        synchronized(downloadLock) {
            files.forEach { file ->
                downloads.remove(file)
                aCache.remove(file)
            }
        }
        val prefix = stateKeyPrefix(jsLib)
        val user = userKey()
        ScriptBindings.removeSharedGlobalStates { key, used ->
            key.startsWith(prefix) || (user in key && used.any { it in files })
        }
    }

    private fun userKey() = ":u${EngineContext.currentUserId}:"

    /** 共享状态的键：jsLib + 用户，后面再加书源 */
    internal fun stateKeyPrefix(jsLib: String) = MD5Utils.md5Encode(jsLib) + userKey()

    internal fun libraryFiles(jsLib: String): Set<String> =
        parseJsLibMap(jsLib)?.values.orEmpty()
            .filter { it.isAbsUrl() }
            .mapTo(mutableSetOf()) { MD5Utils.md5Encode(it) }

    private fun <K : Any> acquireScopeCreationLock(
        locks: ConcurrentHashMap<K, ScopeCreationLock>,
        key: K,
    ): ScopeCreationLock {
        return synchronized(locks) {
            locks.getOrPut(key) { ScopeCreationLock() }
                .also { it.users++ }
        }
    }

    private fun <K : Any> releaseScopeCreationLock(
        locks: ConcurrentHashMap<K, ScopeCreationLock>,
        key: K,
        creationLock: ScopeCreationLock,
    ) {
        synchronized(locks) {
            creationLock.users--
            if (creationLock.users == 0 && locks[key] === creationLock) {
                locks.remove(key)
            }
        }
    }

    private fun getCachedCryptoScope(key: CryptoScopeKey): ScriptBindings? {
        return synchronized(cryptoScopeLock) {
            val reference = cryptoScopeMap[key] ?: return@synchronized null
            reference.get() ?: run {
                cryptoScopeMap.remove(key)
                null
            }
        }
    }

    private fun getCompiledCryptoJs(): CompiledScript? {
        cryptoJsScript?.let { return it }
        val cryptoJs = loadCryptoJs() ?: return null
        synchronized(cryptoCompileLock) {
            cryptoJsScript?.let { return it }
            return RhinoScriptEngine.compile(cryptoJs).also { cryptoJsScript = it }
        }
    }

    private fun createScope(): ScriptBindings {
        return RhinoScriptEngine.getRuntimeScope(ScriptBindings())
    }

    private fun evaluateCryptoJs(
        cryptoJs: CompiledScript,
        scope: ScriptBindings,
        coroutineContext: CoroutineContext?,
    ) {
        cryptoJs.eval(scope, coroutineContext)
        val secureRandomFunction = object : BaseFunction() {
            override fun call(
                cx: Context,
                callScope: Scriptable,
                thisObj: Scriptable?,
                args: Array<Any>,
            ): Any = secureRandom.nextInt().toDouble()
        }.apply {
            parentScope = scope
            prototype = ScriptableObject.getFunctionPrototype(scope)
        }
        ScriptableObject.putProperty(scope, SECURE_RANDOM_BINDING, secureRandomFunction)
        try {
            RhinoScriptEngine.eval(SECURE_RANDOM_PATCH, scope, coroutineContext)
        } finally {
            scope.delete(SECURE_RANDOM_BINDING)
        }
    }

    private fun evaluateJsLib(
        jsLib: String,
        scope: ScriptBindings,
        coroutineContext: CoroutineContext?,
    ) {
        val jsMap = parseJsLibMap(jsLib)
        if (jsMap != null) {
            jsMap.values.forEach { value ->
                if (value.isAbsUrl()) {
                    evaluateLibrary(loadRemoteLibrary(value), scope, coroutineContext)
                }
            }
        } else {
            evaluateLibrary(jsLib, scope, coroutineContext)
        }
    }

    private fun evaluateLibrary(js: String, scope: ScriptBindings, coroutineContext: CoroutineContext?) {
        // 含 let / const 的旧写法要结合作用域里已有的声明转换，不能用缓存的编译结果
        if ("let" in js || "const" in js) {
            RhinoScriptEngine.eval(js, scope, coroutineContext)
            return
        }
        val script = synchronized(compiledLibraries) {
            compiledLibraries[js] ?: lazy { RhinoScriptEngine.compile(js) }.also { compiledLibraries.put(js, it) }
        }
        script.value.eval(scope, coroutineContext)
    }

    private fun loadRemoteLibrary(address: String): String {
        val file = MD5Utils.md5Encode(address)
        val download = synchronized(downloadLock) {
            aCache.getAsString(file)?.let { return it }
            downloads.getOrPut(file) {
                lazy {
                    runCatching {
                        runBlocking { okHttpClient.newCallStrResponse { url(address) }.body }
                            ?: throw NoStackTraceException("下载jsLib-${address}失败")
                    }
                }
            }
        }
        // 下载时不占用锁。期间刷新过的话 downloads 里已经不是这一次，结果只给当前调用者
        val result = download.value
        synchronized(downloadLock) {
            if (downloads[file] === download) {
                downloads.remove(file)
                result.onSuccess { aCache.put(file, it) }
            }
        }
        return result.getOrThrow()
    }

    private fun parseJsLibMap(jsLib: String): Map<String, String>? {
        if (!jsLib.isJsonObject()) return null
        return runCatching {
            GSON.fromJson<Map<String, String>>(
                jsLib,
                TypeToken.getParameterized(
                    Map::class.java,
                    String::class.java,
                    String::class.java,
                ).type,
            )
        }.getOrNull()
    }

    private fun preventExtensions(scope: ScriptBindings) {
        scope.preventExtensions()
    }

    private class CryptoScopeKey(
        private val owner: Any,
        private val thread: Thread,
    ) {
        private val identityHash =
            31 * System.identityHashCode(owner) + System.identityHashCode(thread)

        override fun hashCode(): Int = identityHash

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            return other is CryptoScopeKey &&
                identityHash == other.identityHash &&
                owner === other.owner &&
                thread === other.thread
        }
    }

    private class ScopeCreationLock {
        val monitor = Any()
        var users = 0
    }

    private const val SECURE_RANDOM_PATCH = """
        CryptoJS.lib.WordArray.random = (function(nextInt) {
            return function(nBytes) {
                var words = [];
                for (var i = 0; i < nBytes; i += 4) {
                    words.push(nextInt());
                }
                return CryptoJS.lib.WordArray.create(words, nBytes);
            };
        })(__legadoSecureRandomInt);
    """
}
