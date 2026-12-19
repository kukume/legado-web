package com.script

import org.mozilla.javascript.Scriptable

import kotlin.coroutines.CoroutineContext

abstract class CompiledScript {

    @Throws(ScriptException::class)
    fun eval(scope: Scriptable): Any? {
        return eval(scope, null)
    }

    @Throws(ScriptException::class)
    abstract fun eval(scope: Scriptable, coroutineContext: CoroutineContext?): Any?

    @Throws(ScriptException::class)
    abstract suspend fun evalSuspend(scope: Scriptable): Any?

}
