package com.script.rhino

import io.legado.app.utils.LruCache
import com.script.CompiledScript
import com.script.RealmScope
import com.script.ScriptBindings
import com.script.ScriptException
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import org.mozilla.javascript.Callable
import org.mozilla.javascript.ConsString
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.ContinuationPending
import org.mozilla.javascript.JavaScriptException
import org.mozilla.javascript.RhinoException
import org.mozilla.javascript.Script
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import org.mozilla.javascript.Wrapper
import java.io.IOException
import java.io.Reader
import java.io.StringReader
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext

/**
 * Rhino 求值引擎单例:eval/compile 唯一入口。首次触达装配全局 ContextFactory
 * (ES6/解释模式/ClassShutter/WrapFactory/指令观察);doTopCall 两个重载统一落
 * allowScriptRun 闸门与协程取消检查——脚本只能经本引擎入口运行。
 */
object RhinoScriptEngine {

    private const val UNKNOWN_SOURCE_NAME = "<Unknown source>"
    private val sourceId = AtomicLong()
    // ponytail: 256 recent scripts; use size-weighted eviction if large sources cause pressure.
    private val sourceCache = LruCache<String, String>(256)

    fun initialize() = Unit

    fun eval(js: String, bindingsConfig: ScriptBindings.() -> Unit = {}): Any? {
        val bindings = ScriptBindings()
        Context.enter()
        try {
            bindings.apply(bindingsConfig)
        } finally {
            Context.exit()
        }
        return eval(js, bindings)
    }

    @Throws(ScriptException::class)
    fun eval(js: String, scope: Scriptable): Any? {
        return eval(StringReader(js), scope, null)
    }

    @Throws(ScriptException::class)
    fun eval(js: String, scope: Scriptable, coroutineContext: CoroutineContext?): Any? {
        return eval(StringReader(js), scope, coroutineContext)
    }

    @Throws(ScriptException::class)
    fun eval(
        reader: Reader,
        scope: Scriptable,
        coroutineContext: CoroutineContext? = null
    ): Any? {
        val cx = Context.enter() as RhinoContext
        val previousCoroutineContext = cx.coroutineContext
        if (coroutineContext != null && coroutineContext[Job] != null) {
            cx.coroutineContext = coroutineContext
        }
        cx.allowScriptRun = true
        val previousCallScope = cx.currentCallScope
        cx.currentCallScope = scope
        cx.recursiveCount++
        val ret: Any?
        var source = ""
        var sourceName = UNKNOWN_SOURCE_NAME
        try {
            cx.checkRecursive()
            source = reader.readText()
            sourceName = registerSource(source)
            val script = cx.compileWithCompatibility(source, sourceName, 1, scope)
            ret = script.exec(cx, scope, scope)
        } catch (re: RhinoException) {
            throw createScriptException(re, source, sourceName)
        } catch (var14: IOException) {
            throw ScriptException(var14)
        } finally {
            cx.coroutineContext = previousCoroutineContext
            cx.allowScriptRun = false
            cx.currentCallScope = previousCallScope
            cx.recursiveCount--
            Context.exit()
        }
        return unwrapReturnValue(ret)
    }

    @Throws(ScriptException::class)
    suspend fun evalSuspend(js: String, scope: Scriptable): Any? {
        return evalSuspend(StringReader(js), scope)
    }

    @Throws(ContinuationPending::class)
    suspend fun evalSuspend(reader: Reader, scope: Scriptable): Any? {
        val cx = Context.enter() as RhinoContext
        Context.exit()
        var ret: Any?
        withContext(RhinoContextElement(cx)) {
            cx.allowScriptRun = true
            val previousCallScope = cx.currentCallScope
            cx.currentCallScope = scope
            cx.recursiveCount++
            var source = ""
            var sourceName = UNKNOWN_SOURCE_NAME
            try {
                cx.checkRecursive()
                source = reader.readText()
                sourceName = registerSource(source)
                val script = cx.compileWithCompatibility(source, sourceName, 1, scope)
                try {
                    ret = cx.executeScriptWithContinuations(script, scope)
                } catch (e: ContinuationPending) {
                    var pending = e
                    while (true) {
                        try {
                            @Suppress("UNCHECKED_CAST")
                            val suspendFunction = pending.applicationState as suspend () -> Any?
                            val continuation = pending.continuation
                            ret = cx.resumeContinuation(continuation, scope, suspendFunction())
                            break
                        } catch (e: ContinuationPending) {
                            pending = e
                        }
                    }
                }
            } catch (re: RhinoException) {
                throw createScriptException(re, source, sourceName)
            } catch (var14: IOException) {
                throw ScriptException(var14)
            } finally {
                cx.allowScriptRun = false
                cx.currentCallScope = previousCallScope
                cx.recursiveCount--
            }
        }
        return unwrapReturnValue(ret)
    }

    /** 在 [block] 里新建的 JS 对象使用线程安全的属性表 */
    fun <T> withThreadSafeObjects(block: () -> T): T {
        val cx = Context.enter() as RhinoContext
        val previous = cx.threadSafeObjects
        cx.threadSafeObjects = true
        try {
            return block()
        } finally {
            cx.threadSafeObjects = previous
            Context.exit()
        }
    }

    /** 全新一套标准对象顶层作用域,可作 chainTo 的父层复用 */
    fun newStandardTopLevel(): ScriptableObject = RealmScope.create()

    /** 对齐旧语义:每次调用挂接一套全新标准对象,脚本对内建原型的改动不跨调用泄漏 */
    fun getRuntimeScope(bindings: ScriptBindings): ScriptBindings {
        bindings.chainTo(newStandardTopLevel())
        return bindings
    }

    @Throws(ScriptException::class)
    fun compile(script: String): CompiledScript {
        return this.compile(StringReader(script) as Reader)
    }

    @Throws(ScriptException::class)
    fun compile(script: Reader): CompiledScript {
        val cx = Context.enter()
        val ret: RhinoCompiledScript
        var source = ""
        var sourceName = UNKNOWN_SOURCE_NAME
        try {
            source = script.readText()
            sourceName = registerSource(source)
            val scr = (cx as RhinoContext).compileWithCompatibility(source, sourceName, 1)
            ret = RhinoCompiledScript(scr, source, sourceName)
        } catch (error: RhinoException) {
            val message = if (error is JavaScriptException) {
                error.value.toString()
            } else {
                error.details()
            }
            throw createScriptException(
                error,
                source,
                sourceName,
                message,
                includeColumn = true,
            )
        } catch (var9: Exception) {
            throw ScriptException(var9)
        } finally {
            Context.exit()
        }
        return ret
    }

    private fun registerSource(source: String): String {
        val sourceName = "<script-${sourceId.incrementAndGet()}>"
        sourceCache.put(sourceName, source)
        return sourceName
    }

    internal fun createScriptException(
        exception: RhinoException,
        fallbackSource: String,
        fallbackSourceName: String,
        baseMessage: String = if (exception is JavaScriptException) {
            exception.value.toString()
        } else {
            exception.toString()
        },
        includeColumn: Boolean = false,
    ): ScriptException {
        val line = exception.lineNumber().takeIf { it > 0 } ?: -1
        val column = exception.columnNumber().takeIf { it > 0 } ?: -1
        val sourceName = exception.sourceName()
        val source = sourceName?.let { sourceCache[it] }
            ?: fallbackSource.takeIf { sourceName == fallbackSourceName }
        val message = source?.let {
            buildErrorMessage(baseMessage, it, line, column)
        } ?: baseMessage
        val scriptException = if (includeColumn) {
            ScriptException(message, sourceName, line, column)
        } else {
            ScriptException(message, sourceName, line)
        }
        return scriptException.also {
            it.initCause(exception)
        }
    }

    fun unwrapReturnValue(result: Any?): Any? {
        var result1 = result
        if (result1 is Wrapper) {
            result1 = result1.unwrap()
        }
        if (result1 is ConsString) {
            result1 = result1.toString()
        }
        return if (result1 is Undefined) null else result1
    }

    private fun buildErrorMessage(
        baseMessage: String,
        source: String,
        errorLine: Int,
        errorColumn: Int,
    ): String {
        if (errorLine <= 0) return baseMessage
        val lines = source.split('\n')
        val errorIndex = errorLine - 1
        if (errorIndex !in lines.indices) return baseMessage

        val startIndex = maxOf(0, errorIndex - 1)
        val endIndex = minOf(lines.lastIndex, errorIndex + 1)
        val lineNumberWidth = (endIndex + 1).toString().length
        return buildString {
            append(baseMessage)
            append("\nSource context:\n")
            for (index in startIndex..endIndex) {
                val marker = if (index == errorIndex) ">" else " "
                val lineContent = lines[index].removeSuffix("\r")
                append(marker)
                    .append(' ')
                    .append((index + 1).toString().padStart(lineNumberWidth))
                    .append(": ")
                    .append(lineContent)
                    .append('\n')
                if (index == errorIndex && errorColumn > 0) {
                    append(" ".repeat(4 + lineNumberWidth + (errorColumn - 1).coerceAtMost(400)))
                        .append('^')
                        .append('\n')
                }
            }
        }.trimEnd()
    }

    init {
        ContextFactory.initGlobal(object : ContextFactory() {

            override fun makeContext(): Context {
                val cx = RhinoContext(this)
                cx.languageVersion = Context.VERSION_ES6
                cx.setInterpretedMode(true)
                cx.setClassShutter(RhinoClassShutter)
                cx.wrapFactory = RhinoWrapFactory
                cx.instructionObserverThreshold = 10000
                cx.maximumInterpreterStackDepth = 1000
                return cx
            }

            override fun hasFeature(cx: Context, featureIndex: Int): Boolean {
                @Suppress("UNUSED_EXPRESSION")
                return when (featureIndex) {
                    Context.FEATURE_E4X -> true
                    Context.FEATURE_ENABLE_JAVA_MAP_ACCESS -> true
                    Context.FEATURE_THREAD_SAFE_OBJECTS -> (cx as? RhinoContext)?.threadSafeObjects == true
                    else -> super.hasFeature(cx, featureIndex)
                }
            }

            override fun observeInstructionCount(cx: Context, instructionCount: Int) {
                if (cx is RhinoContext) {
                    cx.ensureActive()
                }
            }

            override fun doTopCall(
                callable: Callable,
                cx: Context,
                scope: Scriptable,
                thisObj: Scriptable?,
                args: Array<Any>
            ): Any? {
                try {
                    ensureScriptRunAllowed(cx)
                    return super.doTopCall(callable, cx, scope, thisObj, args)
                } catch (e: RhinoInterruptError) {
                    throw e.cause
                }
            }

            override fun doTopCall(
                script: Script,
                cx: Context,
                scope: Scriptable,
                thisObj: Scriptable?
            ): Any? {
                try {
                    ensureScriptRunAllowed(cx)
                    return super.doTopCall(script, cx, scope, thisObj)
                } catch (e: RhinoInterruptError) {
                    throw e.cause
                }
            }

            private fun ensureScriptRunAllowed(cx: Context) {
                if (cx is RhinoContext) {
                    if (!cx.allowScriptRun) {
                        error("Not allow run script in unauthorized way.")
                    }
                    cx.ensureActive()
                }
            }
        })
    }

}
