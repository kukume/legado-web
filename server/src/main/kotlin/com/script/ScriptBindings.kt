package com.script

import com.script.rhino.RhinoScriptEngine
import org.mozilla.javascript.Context
import org.mozilla.javascript.NativeObject
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject

class SharedGlobalStateHandle internal constructor(
    internal val key: String,
    internal val generation: Long,
)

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
        private val sharedGlobals = HashMap<String, SharedGlobalObject>()
        private val sharedGlobalGenerations = HashMap<String, Long>()

        private val root: ScriptableObject by lazy {
            RhinoScriptEngine.initialize()
            val cx = Context.enter()
            try {
                cx.initStandardObjects()
            } finally {
                Context.exit()
            }
        }

        fun getSharedGlobalStateHandle(key: String): SharedGlobalStateHandle {
            return synchronized(sharedGlobalLock) {
                SharedGlobalStateHandle(
                    key,
                    sharedGlobalGenerations.getOrPut(key) { 0L },
                )
            }
        }

        fun removeSharedGlobalStates(keyPrefix: String) {
            invalidateSharedGlobals { it.startsWith(keyPrefix) }
        }

        fun removeSharedGlobalState(handle: SharedGlobalStateHandle) {
            invalidateSharedGlobals { it == handle.key }
        }

        fun removeSharedGlobalStatesBySource(
            sourceClassName: String,
            sourceHash: String,
        ) {
            val keySuffix = ":$sourceClassName:$sourceHash"
            invalidateSharedGlobals { it.endsWith(keySuffix) }
        }

        fun clearSharedGlobalStates() {
            invalidateSharedGlobals { true }
        }

        private fun getSharedGlobal(
            handle: SharedGlobalStateHandle,
            parent: Scriptable,
        ): SharedGlobalObject {
            return synchronized(sharedGlobalLock) {
                val generation = sharedGlobalGenerations.getOrPut(handle.key) { 0L }
                if (generation != handle.generation) {
                    newSharedGlobal(parent)
                } else {
                    sharedGlobals.getOrPut(handle.key) { newSharedGlobal(parent) }
                }
            }
        }

        private inline fun invalidateSharedGlobals(matches: (String) -> Boolean) {
            synchronized(sharedGlobalLock) {
                (sharedGlobalGenerations.keys + sharedGlobals.keys)
                    .filter(matches)
                    .toSet()
                    .forEach { key ->
                        sharedGlobalGenerations[key] =
                            (sharedGlobalGenerations[key] ?: 0L) + 1L
                        sharedGlobals.remove(key)
                    }
            }
        }

        private fun defineGlobalAliases(target: ScriptableObject, value: Scriptable) {
            target.put("globalThis", target, value)
            target.setAttributes("globalThis", ScriptableObject.DONTENUM)
            target.put("global", target, value)
            target.setAttributes("global", ScriptableObject.DONTENUM)
        }

        /** 共享全局对象会被多个线程同时读写，用官方 Rhino 的线程安全属性表创建 */
        private fun newSharedGlobal(parent: Scriptable): SharedGlobalObject {
            return RhinoScriptEngine.withThreadSafeObjects { SharedGlobalObject(parent) }
        }

        private class SharedGlobalObject(parent: Scriptable) : NativeObject() {

            init {
                prototype = parent
                parentScope = null
                defineGlobalAliases(this, this)
            }
        }
    }
}
