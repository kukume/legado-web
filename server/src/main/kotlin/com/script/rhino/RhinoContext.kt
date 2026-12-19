package com.script.rhino

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import org.mozilla.javascript.CompilerEnvirons
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.ErrorReporter
import org.mozilla.javascript.Parser
import org.mozilla.javascript.Script
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Token
import org.mozilla.javascript.ast.AstNode
import org.mozilla.javascript.ast.BreakStatement
import org.mozilla.javascript.ast.CatchClause
import org.mozilla.javascript.ast.ContinueStatement
import org.mozilla.javascript.ast.FunctionNode
import org.mozilla.javascript.ast.Name
import org.mozilla.javascript.ast.NodeVisitor
import org.mozilla.javascript.ast.ObjectProperty
import org.mozilla.javascript.ast.ParenthesizedExpression
import org.mozilla.javascript.ast.PropertyGet
import org.mozilla.javascript.ast.Scope
import org.mozilla.javascript.ast.UnaryExpression
import org.mozilla.javascript.ast.VariableDeclaration
import org.mozilla.javascript.ast.VariableInitializer
import org.mozilla.javascript.ast.WithStatement
import kotlin.coroutines.CoroutineContext

class RhinoContext(factory: ContextFactory) : Context(factory) {

    var coroutineContext: CoroutineContext? = null
    var allowScriptRun = false
    var recursiveCount = 0
    /** 正在执行的这次调用的作用域，供标准对象领域转发变量（见 RealmScope） */
    var currentCallScope: Scriptable? = null
    /** 为 true 时新建的对象使用线程安全的属性表（FEATURE_THREAD_SAFE_OBJECTS） */
    var threadSafeObjects = false

    override fun initStandardObjects(scope: ScriptableObject?, sealed: Boolean): ScriptableObject {
        return super.initStandardObjects(scope, sealed).also {
            // JSON 的延迟初始化会提前发布对象；在共享作用域前先装齐 parse/stringify。
            ScriptableObject.getProperty(it, "JSON")
        }
    }

    /**
     * 编译入口：先做旧书源 let/const 兼容改写再编译。
     * 官方 Rhino 的 compileString 带编译器参数的重载是包内可见的 final 方法，
     * eval 与 Function 构造器走的内部编译不经过这里，这两条路径不做改写。
     */
    fun compileWithCompatibility(
        source: String,
        sourceName: String,
        lineNumber: Int,
        scope: Scriptable? = null,
    ): Script {
        val normalizedSource = normalizeLegacySource(
            source,
            sourceName,
            lineNumber,
            errorReporter,
            scope,
        )
        return compileString(normalizedSource, sourceName, lineNumber, null)
    }

    private fun normalizeLegacySource(
        source: String,
        sourceName: String,
        lineNumber: Int,
        reporter: ErrorReporter,
        runtimeScope: Scriptable?,
        functionSource: Boolean = false,
    ): String {
        val hasConst = source.contains("const")
        val hasLet = source.contains("let")
        if (!hasConst && !hasLet) return source

        val environs = CompilerEnvirons().apply {
            initFromContext(this@RhinoContext)
        }
        val root = Parser(environs, reporter).parse(source, sourceName, lineNumber)
        val outerFunction = if (functionSource) root.firstChild as? FunctionNode else null
        val replacements = linkedMapOf<Int, String>()
        val declarations = arrayListOf<LegacyBlockDeclaration>()
        val references = arrayListOf<Name>()
        val hasLegacyWithConst = hasConst && source.contains("with")
        val visitor = object : NodeVisitor {
            override fun visit(node: AstNode): Boolean {
                if (node is CatchClause) {
                    node.varName?.visit(this)
                    node.catchCondition?.visit(this)
                    node.body.visit(this)
                    return false
                }
                if (hasLegacyWithConst && node is WithStatement) {
                    when (val body = node.statement) {
                        is VariableDeclaration -> body.addConstReplacement(replacements, source)
                        else -> body.filterIsInstance<VariableDeclaration>()
                            .forEach { it.addConstReplacement(replacements, source) }
                    }
                }
                if (node is VariableDeclaration) {
                    val scope = node.parent as? Scope
                    val function = node.enclosingFunction
                    val names = node.variables.mapNotNull {
                        (it.target as? Name)?.identifier
                    }.toSet()
                    val replacement = node.declarationReplacement(source)
                    val inOuterScope = if (functionSource) {
                        function === outerFunction
                    } else {
                        function == null
                    }
                    val inLegacyFunction = runtimeScope != null &&
                        hasLegacyWithConst &&
                        function != null &&
                        replacement?.second == "var  "
                    if (
                        scope?.type == Token.BLOCK &&
                        (inOuterScope || inLegacyFunction) &&
                        names.isNotEmpty() &&
                        replacement != null
                    ) {
                        declarations += LegacyBlockDeclaration(
                            replacement.first,
                            replacement.second,
                            scope,
                            function,
                            names,
                        )
                    }
                }
                if (
                    node is Name &&
                    node.definingScope == null &&
                    node.isRequiredReference()
                ) {
                    val function = node.enclosingFunction
                    val inOuterScope = if (functionSource) {
                        function === outerFunction
                    } else {
                        function == null
                    }
                    if (
                        inOuterScope ||
                        runtimeScope != null && hasLegacyWithConst && function != null
                    ) {
                        references += node
                    }
                }
                return true
            }
        }
        root.visit(visitor)
        // 旧书源会在块外读取 let/const；仅在同一执行层的未解析真实读取时恢复可见性。
        references.forEach { reference ->
            if (runtimeScope != null &&
                ScriptableObject.hasProperty(runtimeScope, reference.identifier)
            ) {
                return@forEach
            }
            val matches = declarations.filter { declaration ->
                declaration.function === reference.enclosingFunction &&
                    reference.identifier in declaration.names &&
                    reference.absolutePosition >
                        declaration.scope.absolutePosition + declaration.scope.length
            }
            if (matches.size == 1) {
                val declaration = matches.single()
                replacements[declaration.position] = declaration.replacement
            }
        }
        if (replacements.isEmpty()) return source

        val result = source.toCharArray()
        replacements.forEach { (position, replacement) ->
            replacement.toCharArray(result, position)
        }
        return result.concatToString()
    }

    private data class LegacyBlockDeclaration(
        val position: Int,
        val replacement: String,
        val scope: Scope,
        val function: FunctionNode?,
        val names: Set<String>,
    )

    private fun VariableDeclaration.addConstReplacement(
        replacements: MutableMap<Int, String>,
        source: String,
    ) {
        val position = absolutePosition
        if (
            position >= 0 &&
            source.regionMatches(position, "const", 0, 5)
        ) {
            replacements[position] = "var  "
        }
    }

    private fun VariableDeclaration.declarationReplacement(
        source: String,
    ): Pair<Int, String>? {
        val position = absolutePosition
        return when {
            position >= 0 && source.regionMatches(position, "const", 0, 5) -> {
                position to "var  "
            }

            type == Token.LET -> {
                if (position >= 0 && source.regionMatches(position, "let", 0, 3)) {
                    return position to "var"
                }
                var keywordEnd = position - 1
                while (keywordEnd >= 0 && source[keywordEnd].isWhitespace()) {
                    keywordEnd--
                }
                val keywordPosition = keywordEnd - 2
                if (
                    keywordPosition >= 0 &&
                    source.regionMatches(keywordPosition, "let", 0, 3)
                ) {
                    keywordPosition to "var"
                } else {
                    null
                }
            }

            else -> null
        }
    }

    private fun Name.isRequiredReference(): Boolean {
        var expression: AstNode = this
        var owner = parent
        while (owner is ParenthesizedExpression) {
            expression = owner
            owner = owner.parent
        }
        if (owner is UnaryExpression && owner.type == Token.TYPEOF && owner.operand === expression) {
            return false
        }
        return when (val directOwner = parent) {
            is VariableInitializer -> directOwner.target !== this
            is PropertyGet -> directOwner.property !== this
            is ObjectProperty -> directOwner.value === this
            is FunctionNode, is BreakStatement, is ContinueStatement -> false
            else -> true
        }
    }

    @Throws(RhinoInterruptError::class)
    fun ensureActive() {
        try {
            coroutineContext?.ensureActive()
        } catch (e: CancellationException) {
            throw RhinoInterruptError(e)
        }
    }

    @Throws(RhinoRecursionError::class)
    fun checkRecursive() {
        if (recursiveCount >= 10) {
            throw RhinoRecursionError()
        }
    }

}
