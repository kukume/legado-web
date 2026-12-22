package com.script.rhino

import org.mozilla.javascript.NativeJavaClass
import org.mozilla.javascript.Scriptable

/** Rhino 允许用 obj["name(参数类型)"] 指定重载：判断要不要屏蔽时只看括号前的方法名 */
internal fun memberName(name: String) = name.substringBefore('(').trim()

/** [isProtected] 返回 true 的静态成员对脚本不可见 */
class ProtectedNativeJavaClass(
    scope: Scriptable,
    javaClass: Class<*>,
    private val isProtected: (String) -> Boolean = { false }
) : NativeJavaClass(scope, javaClass) {

    private val methodCache = CatchableJavaMethodCache(this)

    override fun has(
        name: String,
        start: Scriptable?
    ): Boolean {
        if (isProtected(memberName(name))) {
            return false
        }
        return super.has(name, start)
    }

    override fun get(name: String, start: Scriptable?): Any? {
        if (isProtected(memberName(name))) {
            return NOT_FOUND
        }
        return catchJavaInvocation {
            methodCache.wrap(name, super.get(name, start))
        }
    }

    override fun put(
        name: String,
        start: Scriptable?,
        value: Any?
    ) {
        if (isProtected(memberName(name))) {
            return
        }
        catchJavaInvocation {
            super.put(name, start, value)
        }
    }

    override fun unwrap(): Any? {
        return javaObject.toString()
    }

}
