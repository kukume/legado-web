package com.script

import com.script.rhino.RhinoScriptEngine
import org.mozilla.javascript.Context
import org.mozilla.javascript.NativeObject
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import java.lang.ref.SoftReference

/**
 * 一个用户的一个书源的共享状态：jsLib 运行后的作用域（对象、闭包）和规则之间共享的 globalThis。
 * 清除后（刷新 jsLib、内存不足时回收）重新创建，仍在执行的规则继续使用旧的
 */
class SharedGlobalStateHandle internal constructor(
    internal val key: String,
    /** jsLib 引用的远程文件，刷新时据此清除引用同一文件的其他书源 */
    internal val libraryFiles: Set<String>,
) {
    internal var global: Scriptable? = null
    private var library: ScriptBindings? = null

    fun getOrCreateLibrary(create: () -> ScriptBindings): ScriptBindings = synchronized(this) {
        library ?: create().also { library = it }
    }
}

/**
 * 脚本求值作用域：作用域对象本身就是这次求值的全局对象（Rhino 1.8 没有独立的 globalThis），
 * 原型链指向标准对象。顶层声明和注入绑定保留在当前作用域；指定共享键时，显式
 * globalThis/global 指向来源级真实全局对象，恢复旧版书源跨规则保存配置状态的语义。
 */
class ScriptBindings : NativeObject() {

    init {
        prototype = root
        parentScope = null
        defineGlobalAliases(this, this)
    }

    /** 本作用域即全局对象 */
    val globalThis: Scriptable get() = this

    /**
     * 把本作用域挂到 [parent] 之下:父层定义(jsLib/CryptoJS 共享库或
     * 全新标准对象)对本作用域可读,写入仍落本作用域。
     */
    fun chainTo(parent: Scriptable, sharedGlobalState: SharedGlobalStateHandle? = null) {
        if (sharedGlobalState == null) {
            prototype = parent
            return
        }

        val sharedGlobal = getSharedGlobal(sharedGlobalState, parent)
        prototype = sharedGlobal
        defineGlobalAliases(this, sharedGlobal)
    }

    operator fun set(key: String, value: Any?) {
        Context.enter()
        try {
            put(key, this, Context.javaToJS(value, this))
        } finally {
            Context.exit()
        }
    }

    operator fun set(index: Int, value: Any?) {
        Context.enter()
        try {
            put(index, this, Context.javaToJS(value, this))
        } finally {
            Context.exit()
        }
    }

    fun put(key: String, value: Any?) {
        set(key, value)
    }

    companion object {

        private val sharedGlobalLock = Any()

        /** 每个来源一份完整的运行环境，内存不足时可以回收；最近使用的保持强引用 */
        private val sharedStates = HashMap<String, SoftReference<SharedGlobalStateHandle>>()
        private val recentStates = LinkedHashSet<SharedGlobalStateHandle>()
        private const val RECENT_STATES = 32

        private val root: ScriptableObject by lazy {
            RhinoScriptEngine.initialize()
            val cx = Context.enter()
            try {
                cx.initStandardObjects()
            } finally {
                Context.exit()
            }
        }

        fun getSharedGlobalStateHandle(
            key: String,
            libraryFiles: () -> Set<String> = { emptySet() },
        ): SharedGlobalStateHandle {
            synchronized(sharedGlobalLock) { cachedState(key)?.let { return it } }
            val files = libraryFiles()
            return synchronized(sharedGlobalLock) {
                cachedState(key) ?: SharedGlobalStateHandle(key, files).also {
                    sharedStates.values.removeIf { ref -> ref.get() == null }
                    sharedStates[key] = SoftReference(it)
                    remember(it)
                }
            }
        }

        private fun cachedState(key: String): SharedGlobalStateHandle? =
            sharedStates[key]?.get()?.also(::remember)

        private fun remember(state: SharedGlobalStateHandle) {
            recentStates.remove(state)
            recentStates.add(state)
            if (recentStates.size > RECENT_STATES) recentStates.remove(recentStates.first())
        }

        fun removeSharedGlobalStates(matches: (key: String, libraryFiles: Set<String>) -> Boolean) {
            synchronized(sharedGlobalLock) {
                sharedStates.values.removeIf { ref ->
                    val state = ref.get() ?: return@removeIf true
                    matches(state.key, state.libraryFiles).also { if (it) recentStates.remove(state) }
                }
            }
        }

        fun removeSharedGlobalState(handle: SharedGlobalStateHandle) {
            removeSharedGlobalStates { key, _ -> key == handle.key }
        }

        fun removeSharedGlobalStatesBySource(
            sourceClassName: String,
            sourceHash: String,
        ) {
            val keySuffix = ":$sourceClassName:$sourceHash"
            removeSharedGlobalStates { key, _ -> key.endsWith(keySuffix) }
        }

        fun clearSharedGlobalStates() {
            removeSharedGlobalStates { _, _ -> true }
        }

        private fun getSharedGlobal(
            handle: SharedGlobalStateHandle,
            parent: Scriptable,
        ): Scriptable = synchronized(sharedGlobalLock) {
            handle.global ?: newSharedGlobal(parent, handle).also { handle.global = it }
        }

        private fun defineGlobalAliases(target: ScriptableObject, value: Scriptable) {
            target.put("globalThis", target, value)
            target.setAttributes("globalThis", ScriptableObject.DONTENUM)
            target.put("global", target, value)
            target.setAttributes("global", ScriptableObject.DONTENUM)
        }

        /** 共享全局对象会被多个线程同时读写，用官方 Rhino 的线程安全属性表创建 */
        private fun newSharedGlobal(parent: Scriptable, handle: SharedGlobalStateHandle): SharedGlobalObject {
            return RhinoScriptEngine.withThreadSafeObjects { SharedGlobalObject(parent, handle) }
        }

        private class SharedGlobalObject(
            parent: Scriptable,
            /** 规则执行期间保留状态，避免被回收后同一来源出现两份 */
            @Suppress("unused") private val handle: SharedGlobalStateHandle,
        ) : NativeObject() {

            init {
                prototype = parent
                parentScope = null
                defineGlobalAliases(this, this)
            }
        }
    }
}
