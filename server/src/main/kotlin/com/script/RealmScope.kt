package com.script

import com.script.rhino.RhinoContext
import org.mozilla.javascript.Context
import org.mozilla.javascript.NativeObject
import org.mozilla.javascript.Scriptable

/**
 * 一套标准对象（一个“领域”），书源每次调用和 jsLib 共享作用域都挂在它下面。
 *
 * 按 JS 规范，间接 eval（`(0,eval)`、`var e = eval`）和 Function 构造器在 eval / Function
 * 所属领域的全局环境里执行，也就是这里，看不到当次调用才注入的 java / source / book 等变量。
 * 阅读的书源依赖 Rhino 旧行为（在当次调用的作用域里执行），所以这里在自己没有某个名字时，
 * 转到“当前这次调用”的那一串作用域上找（代理变量）：
 *
 * - 读：当前调用那一串作用域里（调用自己的变量、共享状态、jsLib 定义的函数）有这个名字就用它，
 *   否则用自己的内建对象。所以 java 取到的是阅读的工具对象，而不是 Rhino 自带的 java 包。
 * - 写：从这里直接写入的新名字（间接 eval 里的 `var x`）落到当前调用上；内建名字照常写。
 *
 * “当前调用”由 [RhinoContext.currentCallScope] 提供，只认原型链能走到本对象的调用。
 */
class RealmScope private constructor() : NativeObject() {

    /** 内建名字（含 Rhino 自带的 java 包）；装完标准对象后才有，之前不做转发 */
    @Volatile
    private var builtinNames: Set<String>? = null

    override fun get(name: String, start: Scriptable?): Any? {
        if (name !in NOT_FORWARDED && builtinNames != null) {
            // 先看当前调用：不去碰自己那份，免得触发 java 包等内建对象的延迟加载
            callerHolder(name)?.let { return it.get(name, it) }
        }
        return super.get(name, start)
    }

    override fun has(name: String, start: Scriptable?): Boolean {
        return super.has(name, start) ||
            name !in NOT_FORWARDED && builtinNames != null && callerHolder(name) != null
    }

    override fun put(name: String, start: Scriptable?, value: Any?) {
        if (start === this && name !in NOT_FORWARDED && builtinNames != null &&
            !super.has(name, this)
        ) {
            val caller = currentCaller()
            if (caller != null) {
                val target = callerHolder(name) ?: caller
                target.put(name, target, value)
                return
            }
        }
        super.put(name, start, value)
    }

    /** 当前调用的作用域；它的原型链要能走到本对象，否则不是挂在这里的调用 */
    private fun currentCaller(): Scriptable? {
        val cx = Context.getCurrentContext() as? RhinoContext ?: return null
        val caller = cx.currentCallScope ?: return null
        var cur: Scriptable? = caller
        while (cur != null) {
            if (cur === this) return if (caller === this) null else caller
            cur = cur.prototype
        }
        return null
    }

    /** 从当前调用的作用域往上，到本对象之前，找自己有 [name] 的那一层 */
    private fun callerHolder(name: String): Scriptable? {
        var cur = currentCaller() ?: return null
        while (cur !== this) {
            if (cur.has(name, cur)) return cur
            cur = cur.prototype ?: return null
        }
        return null
    }

    companion object {

        /** 指向作用域自身的名字，不转发 */
        private val NOT_FORWARDED = setOf("globalThis", "global")

        /** 新建一套标准对象 */
        fun create(): RealmScope {
            val scope = RealmScope()
            val cx = Context.enter()
            try {
                cx.initStandardObjects(scope, false)
            } finally {
                Context.exit()
            }
            scope.builtinNames = scope.allIds.filterIsInstance<String>().toHashSet()
            return scope
        }
    }
}
