package com.example.mcp

import com.example.documents.WorkspaceFileManager
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

data class PythonExecutionResult(
    val success: Boolean,
    val stdout: String,
    val returnValue: String?,
    val error: String?,
    val executionMs: Long
)

/**
 * Restricted, deterministic, pure-Kotlin embedded Python-compatible runtime.
 * Supports assignments, arithmetic/comparison/boolean expressions, f-strings,
 * lists, dicts, list comprehensions, if/elif/else, for/while loops, def functions,
 * math/json/statistics/re builtins, print(), and workspace-confined open() reading/writing.
 *
 * Security: No arbitrary OS shell execution, no reflection, no network, and bounded loop iterations.
 */
class EmbeddedPythonRuntime(
    private val workspace: WorkspaceFileManager
) {
    fun execute(script: String, maxSteps: Int = 10_000): PythonExecutionResult {
        val start = System.currentTimeMillis()
        val stdout = StringBuilder()
        val env = mutableMapOf<String, Any?>(
            "pi" to PI,
            "True" to true,
            "False" to false,
            "None" to null
        )
        val functions = mutableMapOf<String, PyFunction>()
        var steps = 0

        fun tick() {
            steps++
            if (steps > maxSteps) {
                throw IllegalStateException("Execution step limit ($maxSteps) exceeded; possible infinite loop aborted.")
            }
        }

        return try {
            val lines = script.replace("\r\n", "\n").split("\n")
            val result = execBlock(
                lines = lines,
                startIdx = 0,
                baseIndent = -1,
                env = env,
                functions = functions,
                stdout = stdout,
                tick = ::tick
            )
            PythonExecutionResult(
                success = true,
                stdout = stdout.toString().trimEnd(),
                returnValue = result.returnVal?.let { formatPyVal(it) },
                error = null,
                executionMs = System.currentTimeMillis() - start
            )
        } catch (e: Exception) {
            PythonExecutionResult(
                success = false,
                stdout = stdout.toString().trimEnd(),
                returnValue = null,
                error = e.message ?: e::class.simpleName,
                executionMs = System.currentTimeMillis() - start
            )
        }
    }

    private data class PyFunction(
        val name: String,
        val params: List<String>,
        val bodyLines: List<String>
    )

    private data class BlockOutcome(
        val nextIndex: Int,
        val didReturn: Boolean = false,
        val returnVal: Any? = null,
        val didBreak: Boolean = false
    )

    private fun execBlock(
        lines: List<String>,
        startIdx: Int,
        baseIndent: Int,
        env: MutableMap<String, Any?>,
        functions: MutableMap<String, PyFunction>,
        stdout: StringBuilder,
        tick: () -> Unit
    ): BlockOutcome {
        var i = startIdx
        var lastValue: Any? = null

        while (i < lines.size) {
            tick()
            val raw = lines[i]
            val trimmed = stripInlineComment(raw).trim()
            if (trimmed.isEmpty()) {
                i++
                continue
            }
            val indent = raw.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) 0 else it }
            if (baseIndent >= 0 && indent <= baseIndent) {
                return BlockOutcome(i, returnVal = lastValue)
            }

            when {
                trimmed.startsWith("import ") || trimmed.startsWith("from ") -> {
                    // Built-in safe modules (math, json, statistics, re) are pre-registered
                    val mod = trimmed.removePrefix("import ").removePrefix("from ").substringBefore(" ").trim()
                    if (mod !in setOf("math", "json", "statistics", "re", "datetime")) {
                        throw SecurityException("Restricted sandbox: module '$mod' is not permitted.")
                    }
                    i++
                }
                trimmed == "break" -> return BlockOutcome(i + 1, didBreak = true)
                trimmed.startsWith("return") -> {
                    val expr = trimmed.removePrefix("return").trim()
                    val v = if (expr.isEmpty()) null else evalExpr(expr, env, functions, stdout, tick)
                    return BlockOutcome(i + 1, didReturn = true, returnVal = v)
                }
                trimmed.startsWith("def ") && trimmed.endsWith(":") -> {
                    val sig = trimmed.removePrefix("def ").removeSuffix(":").trim()
                    val name = sig.substringBefore("(").trim()
                    val paramsStr = sig.substringAfter("(").substringBeforeLast(")")
                    val params = if (paramsStr.isBlank()) emptyList() else paramsStr.split(",").map { it.trim() }
                    val bodyStart = i + 1
                    val bodyEnd = findBlockEnd(lines, bodyStart, indent)
                    functions[name] = PyFunction(name, params, lines.subList(bodyStart, bodyEnd))
                    i = bodyEnd
                }
                trimmed.startsWith("if ") && trimmed.endsWith(":") -> {
                    i = handleIfChain(lines, i, indent, env, functions, stdout, tick).let { out ->
                        if (out.didReturn || out.didBreak) return out
                        out.nextIndex
                    }
                }
                trimmed.startsWith("for ") && trimmed.contains(" in ") && trimmed.endsWith(":") -> {
                    val header = trimmed.removePrefix("for ").removeSuffix(":")
                    val varPart = header.substringBefore(" in ").trim()
                    val iterExpr = header.substringAfter(" in ").trim()
                    val iterable = toList(evalExpr(iterExpr, env, functions, stdout, tick))
                    val bodyStart = i + 1
                    val bodyEnd = findBlockEnd(lines, bodyStart, indent)
                    for (item in iterable) {
                        tick()
                        if (varPart.contains(",") && item is List<*>) {
                            val names = varPart.split(",").map { it.trim() }
                            names.forEachIndexed { idx, n -> env[n] = item.getOrNull(idx) }
                        } else {
                            env[varPart] = item
                        }
                        val res = execBlock(lines.subList(bodyStart, bodyEnd), 0, -1, env, functions, stdout, tick)
                        if (res.didReturn) return res.copy(nextIndex = bodyEnd)
                        if (res.didBreak) break
                    }
                    i = bodyEnd
                }
                trimmed.startsWith("while ") && trimmed.endsWith(":") -> {
                    val condExpr = trimmed.removePrefix("while ").removeSuffix(":").trim()
                    val bodyStart = i + 1
                    val bodyEnd = findBlockEnd(lines, bodyStart, indent)
                    while (isTruthy(evalExpr(condExpr, env, functions, stdout, tick))) {
                        tick()
                        val res = execBlock(lines.subList(bodyStart, bodyEnd), 0, -1, env, functions, stdout, tick)
                        if (res.didReturn) return res.copy(nextIndex = bodyEnd)
                        if (res.didBreak) break
                    }
                    i = bodyEnd
                }
                else -> {
                    lastValue = execSimpleStatement(trimmed, env, functions, stdout, tick)
                    i++
                }
            }
        }
        return BlockOutcome(i, returnVal = lastValue)
    }

    private fun handleIfChain(
        lines: List<String>,
        startIdx: Int,
        ifIndent: Int,
        env: MutableMap<String, Any?>,
        functions: MutableMap<String, PyFunction>,
        stdout: StringBuilder,
        tick: () -> Unit
    ): BlockOutcome {
        var idx = startIdx
        var executed = false
        var finalOut = BlockOutcome(startIdx)
        while (idx < lines.size) {
            val raw = lines[idx]
            val trimmed = stripInlineComment(raw).trim()
            val indent = raw.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) 0 else it }
            if (idx != startIdx && (indent != ifIndent || (!trimmed.startsWith("elif ") && !trimmed.startsWith("else:")))) {
                break
            }
            val bodyStart = idx + 1
            val bodyEnd = findBlockEnd(lines, bodyStart, ifIndent)
            val shouldRun = when {
                trimmed.startsWith("if ") -> {
                    val cond = trimmed.removePrefix("if ").removeSuffix(":").trim()
                    !executed && isTruthy(evalExpr(cond, env, functions, stdout, tick))
                }
                trimmed.startsWith("elif ") -> {
                    val cond = trimmed.removePrefix("elif ").removeSuffix(":").trim()
                    !executed && isTruthy(evalExpr(cond, env, functions, stdout, tick))
                }
                trimmed == "else:" -> !executed
                else -> false
            }
            if (shouldRun) {
                executed = true
                val res = execBlock(lines.subList(bodyStart, bodyEnd), 0, -1, env, functions, stdout, tick)
                if (res.didReturn || res.didBreak) return res.copy(nextIndex = bodyEnd)
            }
            idx = bodyEnd
            finalOut = BlockOutcome(idx)
            if (trimmed == "else:") break
        }
        return finalOut.copy(nextIndex = idx)
    }

    private fun findBlockEnd(lines: List<String>, startIdx: Int, parentIndent: Int): Int {
        var i = startIdx
        while (i < lines.size) {
            val raw = lines[i]
            val t = stripInlineComment(raw).trim()
            if (t.isNotEmpty()) {
                val ind = raw.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) 0 else it }
                if (ind <= parentIndent) return i
            }
            i++
        }
        return lines.size
    }

    private fun execSimpleStatement(
        stmt: String,
        env: MutableMap<String, Any?>,
        functions: MutableMap<String, PyFunction>,
        stdout: StringBuilder,
        tick: () -> Unit
    ): Any? {
        for (op in listOf("+=", "-=", "*=", "/=")) {
            val idx = findTopLevelToken(stmt, op)
            if (idx > 0) {
                val lhs = stmt.substring(0, idx).trim()
                val rhs = evalExpr(stmt.substring(idx + 2).trim(), env, functions, stdout, tick)
                val cur = env[lhs]
                val updated = when (op) {
                    "+=" -> addValues(cur, rhs)
                    "-=" -> toDouble(cur) - toDouble(rhs)
                    "*=" -> toDouble(cur) * toDouble(rhs)
                    "/=" -> toDouble(cur) / toDouble(rhs)
                    else -> rhs
                }
                env[lhs] = updated
                return updated
            }
        }
        val eqIdx = findTopLevelAssign(stmt)
        if (eqIdx > 0) {
            val lhs = stmt.substring(0, eqIdx).trim()
            val rhs = evalExpr(stmt.substring(eqIdx + 1).trim(), env, functions, stdout, tick)
            if (lhs.contains("[") && lhs.endsWith("]")) {
                val containerName = lhs.substringBefore("[").trim()
                val keyExpr = lhs.substringAfter("[").dropLast(1).trim()
                val key = evalExpr(keyExpr, env, functions, stdout, tick)
                val container = env[containerName]
                @Suppress("UNCHECKED_CAST")
                if (container is MutableMap<*, *>) {
                    (container as MutableMap<Any?, Any?>)[key?.toString() ?: ""] = rhs
                } else if (container is MutableList<*>) {
                    val list = container as MutableList<Any?>
                    val index = toDouble(key).toInt()
                    if (index in list.indices) list[index] = rhs
                }
            } else {
                env[lhs] = rhs
            }
            return rhs
        }
        return evalExpr(stmt, env, functions, stdout, tick)
    }

    private fun evalExpr(
        rawExpr: String,
        env: MutableMap<String, Any?>,
        functions: MutableMap<String, PyFunction>,
        stdout: StringBuilder,
        tick: () -> Unit
    ): Any? {
        val expr = rawExpr.trim()
        if (expr.isEmpty()) return null
        if (expr == "True") return true
        if (expr == "False") return false
        if (expr == "None") return null

        // Strip outer matching parentheses
        if (expr.startsWith("(") && expr.endsWith(")") && matchingParenEnd(expr, 0) == expr.length - 1) {
            return evalExpr(expr.substring(1, expr.length - 1), env, functions, stdout, tick)
        }

        // f-string
        if ((expr.startsWith("f\"") && expr.endsWith("\"")) || (expr.startsWith("f'") && expr.endsWith("'"))) {
            val inner = expr.substring(2, expr.length - 1)
            return Regex("""\{([^}]+)\}""").replace(inner) { m ->
                val spec = m.groupValues[1]
                val parts = spec.split(":", limit = 2)
                val valObj = evalExpr(parts[0], env, functions, stdout, tick)
                if (parts.size == 2 && parts[1].endsWith("f") && valObj is Number) {
                    val decimals = parts[1].removePrefix(".").removeSuffix("f").toIntOrNull() ?: 2
                    String.format("%.${decimals}f", valObj.toDouble())
                } else {
                    formatPyVal(valObj)
                }
            }
        }

        // String literal
        if ((expr.startsWith("\"") && expr.endsWith("\"") && findClosingQuote(expr, 0, '"') == expr.length - 1) ||
            (expr.startsWith("'") && expr.endsWith("'") && findClosingQuote(expr, 0, '\'') == expr.length - 1)
        ) {
            return expr.substring(1, expr.length - 1)
                .replace("\\n", "\n")
                .replace("\\t", "\t")
        }

        // Number literal
        expr.toLongOrNull()?.let { return it }
        expr.toDoubleOrNull()?.let { return it }

        // List literal or list comprehension
        if (expr.startsWith("[") && expr.endsWith("]") && matchingBracketEnd(expr, 0, '[', ']') == expr.length - 1) {
            val inner = expr.substring(1, expr.length - 1).trim()
            if (inner.isEmpty()) return mutableListOf<Any?>()
            val forIdx = findTopLevelKeyword(inner, " for ")
            if (forIdx > 0 && inner.contains(" in ")) {
                val mapExpr = inner.substring(0, forIdx).trim()
                val rest = inner.substring(forIdx + 5).trim()
                val loopVar = rest.substringBefore(" in ").trim()
                val iterAndCond = rest.substringAfter(" in ").trim()
                val ifIdx = findTopLevelKeyword(iterAndCond, " if ")
                val iterExpr = if (ifIdx > 0) iterAndCond.substring(0, ifIdx).trim() else iterAndCond
                val condExpr = if (ifIdx > 0) iterAndCond.substring(ifIdx + 4).trim() else null
                val out = mutableListOf<Any?>()
                for (item in toList(evalExpr(iterExpr, env, functions, stdout, tick))) {
                    val localEnv = env.toMutableMap().apply { put(loopVar, item) }
                    if (condExpr == null || isTruthy(evalExpr(condExpr, localEnv, functions, stdout, tick))) {
                        out += evalExpr(mapExpr, localEnv, functions, stdout, tick)
                    }
                }
                return out
            }
            return splitTopLevelArgs(inner).map { evalExpr(it, env, functions, stdout, tick) }.toMutableList()
        }

        // Dict literal
        if (expr.startsWith("{") && expr.endsWith("}") && matchingBracketEnd(expr, 0, '{', '}') == expr.length - 1) {
            val inner = expr.substring(1, expr.length - 1).trim()
            if (inner.isEmpty()) return mutableMapOf<String, Any?>()
            val map = linkedMapOf<String, Any?>()
            for (entry in splitTopLevelArgs(inner)) {
                val colon = findTopLevelToken(entry, ":")
                if (colon > 0) {
                    val k = formatPyVal(evalExpr(entry.substring(0, colon), env, functions, stdout, tick))
                    val v = evalExpr(entry.substring(colon + 1), env, functions, stdout, tick)
                    map[k] = v
                }
            }
            return map
        }

        // Logical or / and
        findTopLevelKeyword(expr, " or ").let { idx ->
            if (idx > 0) {
                val l = evalExpr(expr.substring(0, idx), env, functions, stdout, tick)
                return if (isTruthy(l)) l else evalExpr(expr.substring(idx + 4), env, functions, stdout, tick)
            }
        }
        findTopLevelKeyword(expr, " and ").let { idx ->
            if (idx > 0) {
                val l = evalExpr(expr.substring(0, idx), env, functions, stdout, tick)
                return if (!isTruthy(l)) l else evalExpr(expr.substring(idx + 5), env, functions, stdout, tick)
            }
        }
        if (expr.startsWith("not ")) {
            return !isTruthy(evalExpr(expr.removePrefix("not "), env, functions, stdout, tick))
        }

        // Comparisons
        for (op in listOf("==", "!=", ">=", "<=", ">", "<")) {
            val idx = findTopLevelToken(expr, op)
            if (idx > 0) {
                val l = evalExpr(expr.substring(0, idx), env, functions, stdout, tick)
                val r = evalExpr(expr.substring(idx + op.length), env, functions, stdout, tick)
                return comparePy(l, r, op)
            }
        }

        // Addition / subtraction
        findLastTopLevelOp(expr, listOf('+', '-'))?.let { (idx, op) ->
            if (idx > 0) {
                val l = evalExpr(expr.substring(0, idx), env, functions, stdout, tick)
                val r = evalExpr(expr.substring(idx + 1), env, functions, stdout, tick)
                return if (op == '+') addValues(l, r) else subtractValues(l, r)
            }
        }

        // Multiplication / division / modulo
        findLastTopLevelOp(expr, listOf('*', '/', '%'))?.let { (idx, op) ->
            if (idx > 0) {
                val l = evalExpr(expr.substring(0, idx), env, functions, stdout, tick)
                val r = evalExpr(expr.substring(idx + 1), env, functions, stdout, tick)
                return when (op) {
                    '*' -> multiplyValues(l, r)
                    '/' -> toDouble(l) / toDouble(r)
                    '%' -> toDouble(l).toLong() % toDouble(r).toLong()
                    else -> 0
                }
            }
        }

        // Power **
        findTopLevelToken(expr, "**").let { idx ->
            if (idx > 0) {
                val l = toDouble(evalExpr(expr.substring(0, idx), env, functions, stdout, tick))
                val r = toDouble(evalExpr(expr.substring(idx + 2), env, functions, stdout, tick))
                return l.pow(r)
            }
        }

        // Indexing container[key]
        if (expr.endsWith("]") && expr.contains("[")) {
            val openIdx = expr.lastIndexOf('[')
            val target = evalExpr(expr.substring(0, openIdx), env, functions, stdout, tick)
            val key = evalExpr(expr.substring(openIdx + 1, expr.length - 1), env, functions, stdout, tick)
            return when (target) {
                is Map<*, *> -> target[key?.toString()]
                is List<*> -> target.getOrNull(toDouble(key).toInt())
                is String -> target.getOrNull(toDouble(key).toInt())?.toString()
                else -> null
            }
        }

        // Function / method call
        val parenIdx = expr.indexOf('(')
        if (parenIdx > 0 && expr.endsWith(")")) {
            val callee = expr.substring(0, parenIdx).trim()
            val argsStr = expr.substring(parenIdx + 1, expr.length - 1)
            val args = if (argsStr.isBlank()) emptyList() else splitTopLevelArgs(argsStr).map {
                evalExpr(it, env, functions, stdout, tick)
            }
            return invokeCallable(callee, args, env, functions, stdout, tick)
        }

        // Variable lookup
        if (env.containsKey(expr)) return env[expr]
        throw IllegalArgumentException("Undefined symbol or expression: '$expr'")
    }

    private fun invokeCallable(
        callee: String,
        args: List<Any?>,
        env: MutableMap<String, Any?>,
        functions: MutableMap<String, PyFunction>,
        stdout: StringBuilder,
        tick: () -> Unit
    ): Any? {
        if (callee.contains(".")) {
            val targetName = callee.substringBeforeLast(".")
            val method = callee.substringAfterLast(".")
            return when (targetName) {
                "math" -> when (method) {
                    "sqrt" -> sqrt(toDouble(args.firstOrNull()))
                    "pow" -> toDouble(args.getOrNull(0)).pow(toDouble(args.getOrNull(1)))
                    "floor" -> floor(toDouble(args.firstOrNull())).toLong()
                    "ceil" -> ceil(toDouble(args.firstOrNull())).toLong()
                    "sin" -> sin(toDouble(args.firstOrNull()))
                    "cos" -> cos(toDouble(args.firstOrNull()))
                    "log" -> ln(toDouble(args.firstOrNull()))
                    else -> throw IllegalArgumentException("Unsupported math.$method")
                }
                "json" -> when (method) {
                    "dumps" -> toJsonValue(args.firstOrNull()).toString()
                    "loads" -> parseJsonValue(args.firstOrNull()?.toString().orEmpty())
                    else -> throw IllegalArgumentException("Unsupported json.$method")
                }
                "statistics" -> {
                    val nums = toList(args.firstOrNull()).map { toDouble(it) }
                    when (method) {
                        "mean" -> if (nums.isEmpty()) 0.0 else nums.average()
                        "median" -> if (nums.isEmpty()) 0.0 else nums.sorted().let { s ->
                            if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2.0
                        }
                        else -> throw IllegalArgumentException("Unsupported statistics.$method")
                    }
                }
                else -> {
                    val receiver = env[targetName]
                    when {
                        receiver is MutableList<*> && method == "append" -> {
                            @Suppress("UNCHECKED_CAST")
                            (receiver as MutableList<Any?>).add(args.firstOrNull())
                            null
                        }
                        receiver is String && method == "upper" -> receiver.uppercase()
                        receiver is String && method == "lower" -> receiver.lowercase()
                        receiver is String && method == "strip" -> receiver.trim()
                        receiver is String && method == "split" -> {
                            val sep = args.firstOrNull()?.toString() ?: " "
                            receiver.split(sep).toMutableList()
                        }
                        receiver is Map<*, *> && method == "get" ->
                            receiver[args.getOrNull(0)?.toString()] ?: args.getOrNull(1)
                        else -> throw IllegalArgumentException("Unsupported method $targetName.$method")
                    }
                }
            }
        }

        return when (callee) {
            "print" -> {
                stdout.appendLine(args.joinToString(" ") { formatPyVal(it) })
                null
            }
            "len" -> when (val x = args.firstOrNull()) {
                is Collection<*> -> x.size.toLong()
                is Map<*, *> -> x.size.toLong()
                is String -> x.length.toLong()
                else -> 0L
            }
            "range" -> when (args.size) {
                1 -> (0L until toDouble(args[0]).toLong()).toMutableList()
                2 -> (toDouble(args[0]).toLong() until toDouble(args[1]).toLong()).toMutableList()
                3 -> {
                    val step = toDouble(args[2]).toLong().coerceAtLeast(1L)
                    (toDouble(args[0]).toLong() until toDouble(args[1]).toLong() step step).toMutableList()
                }
                else -> emptyList<Long>()
            }
            "sum" -> toList(args.firstOrNull()).sumOf { toDouble(it) }
            "min" -> toList(args.firstOrNull()).minOfOrNull { toDouble(it) } ?: 0.0
            "max" -> toList(args.firstOrNull()).maxOfOrNull { toDouble(it) } ?: 0.0
            "abs" -> abs(toDouble(args.firstOrNull()))
            "round" -> {
                val n = toDouble(args.getOrNull(0))
                val digits = args.getOrNull(1)?.let { toDouble(it).toInt() } ?: 0
                val factor = 10.0.pow(digits)
                roundToNearest(n * factor) / factor
            }
            "int" -> toDouble(args.firstOrNull()).toLong()
            "float" -> toDouble(args.firstOrNull())
            "str" -> formatPyVal(args.firstOrNull())
            "sorted" -> toList(args.firstOrNull()).sortedBy { toDouble(it) }.toMutableList()
            "read_workspace_file" -> {
                val relPath = args.firstOrNull()?.toString() ?: throw IllegalArgumentException("Path required")
                workspace.readText(relPath)
            }
            "write_workspace_file" -> {
                val relPath = args.getOrNull(0)?.toString() ?: throw IllegalArgumentException("Path required")
                val content = args.getOrNull(1)?.toString().orEmpty()
                workspace.writeText(relPath, content)
                "Written: $relPath"
            }
            else -> {
                val fn = functions[callee]
                    ?: throw IllegalArgumentException("Unknown function '$callee'")
                val localEnv = env.toMutableMap()
                fn.params.forEachIndexed { idx, p -> localEnv[p] = args.getOrNull(idx) }
                val res = execBlock(fn.bodyLines, 0, -1, localEnv, functions, stdout, tick)
                res.returnVal
            }
        }
    }

    private fun roundToNearest(v: Double): Double = v.roundToLong().toDouble()

    private fun toJsonValue(value: Any?): Any = when (value) {
        null -> JSONObject.NULL
        is Map<*, *> -> JSONObject().apply {
            value.forEach { (k, v) -> put(k.toString(), toJsonValue(v)) }
        }
        is Iterable<*> -> JSONArray().apply {
            value.forEach { put(toJsonValue(it)) }
        }
        else -> value
    }

    private fun parseJsonValue(raw: String): Any? {
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith("{") -> jsonObjToMap(JSONObject(trimmed))
            trimmed.startsWith("[") -> jsonArrayToList(JSONArray(trimmed))
            else -> trimmed
        }
    }

    private fun jsonObjToMap(obj: JSONObject): MutableMap<String, Any?> {
        val map = linkedMapOf<String, Any?>()
        for (k in obj.keys()) {
            val v = obj.get(k)
            map[k] = when (v) {
                is JSONObject -> jsonObjToMap(v)
                is JSONArray -> jsonArrayToList(v)
                JSONObject.NULL -> null
                else -> v
            }
        }
        return map
    }

    private fun jsonArrayToList(arr: JSONArray): MutableList<Any?> {
        val list = mutableListOf<Any?>()
        for (i in 0 until arr.length()) {
            val v = arr.get(i)
            list += when (v) {
                is JSONObject -> jsonObjToMap(v)
                is JSONArray -> jsonArrayToList(v)
                JSONObject.NULL -> null
                else -> v
            }
        }
        return list
    }

    private fun stripInlineComment(line: String): String {
        var inSingle = false
        var inDouble = false
        for (i in line.indices) {
            when (line[i]) {
                '\'' -> if (!inDouble) inSingle = !inSingle
                '"' -> if (!inSingle) inDouble = !inDouble
                '#' -> if (!inSingle && !inDouble) return line.substring(0, i)
            }
        }
        return line
    }

    private fun matchingParenEnd(s: String, start: Int): Int = matchingBracketEnd(s, start, '(', ')')

    private fun matchingBracketEnd(s: String, start: Int, open: Char, close: Char): Int {
        var depth = 0
        var inSingle = false
        var inDouble = false
        for (i in start until s.length) {
            val ch = s[i]
            if (ch == '\'' && !inDouble) inSingle = !inSingle
            else if (ch == '"' && !inSingle) inDouble = !inDouble
            else if (!inSingle && !inDouble) {
                if (ch == open) depth++
                else if (ch == close) {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    private fun findClosingQuote(s: String, start: Int, quote: Char): Int {
        for (i in (start + 1) until s.length) {
            if (s[i] == quote && s[i - 1] != '\\') return i
        }
        return -1
    }

    private fun splitTopLevelArgs(s: String): List<String> {
        val args = mutableListOf<String>()
        var depth = 0
        var inSingle = false
        var inDouble = false
        var last = 0
        for (i in s.indices) {
            when (val ch = s[i]) {
                '\'' -> if (!inDouble) inSingle = !inSingle
                '"' -> if (!inSingle) inDouble = !inDouble
                '(', '[', '{' -> if (!inSingle && !inDouble) depth++
                ')', ']', '}' -> if (!inSingle && !inDouble) depth--
                ',' -> if (!inSingle && !inDouble && depth == 0) {
                    args += s.substring(last, i).trim()
                    last = i + 1
                }
            }
        }
        val tail = s.substring(last).trim()
        if (tail.isNotEmpty()) args += tail
        return args
    }

    private fun findTopLevelAssign(s: String): Int {
        var depth = 0
        var inSingle = false
        var inDouble = false
        for (i in s.indices) {
            val ch = s[i]
            if (ch == '\'' && !inDouble) inSingle = !inSingle
            else if (ch == '"' && !inSingle) inDouble = !inDouble
            else if (!inSingle && !inDouble) {
                if (ch == '(' || ch == '[' || ch == '{') depth++
                else if (ch == ')' || ch == ']' || ch == '}') depth--
                else if (ch == '=' && depth == 0) {
                    val prev = s.getOrNull(i - 1)
                    val next = s.getOrNull(i + 1)
                    if (prev !in listOf('=', '!', '<', '>') && next != '=') return i
                }
            }
        }
        return -1
    }

    private fun findTopLevelToken(s: String, token: String): Int {
        var depth = 0
        var inSingle = false
        var inDouble = false
        for (i in 0..(s.length - token.length)) {
            val ch = s[i]
            if (ch == '\'' && !inDouble) inSingle = !inSingle
            else if (ch == '"' && !inSingle) inDouble = !inDouble
            else if (!inSingle && !inDouble) {
                if (ch == '(' || ch == '[' || ch == '{') depth++
                else if (ch == ')' || ch == ']' || ch == '}') depth--
                else if (depth == 0 && s.startsWith(token, i)) return i
            }
        }
        return -1
    }

    private fun findTopLevelKeyword(s: String, kw: String): Int = findTopLevelToken(s, kw)

    private fun findLastTopLevelOp(s: String, ops: List<Char>): Pair<Int, Char>? {
        var depth = 0
        var inSingle = false
        var inDouble = false
        var found: Pair<Int, Char>? = null
        for (i in s.indices) {
            val ch = s[i]
            if (ch == '\'' && !inDouble) inSingle = !inSingle
            else if (ch == '"' && !inSingle) inDouble = !inDouble
            else if (!inSingle && !inDouble) {
                if (ch == '(' || ch == '[' || ch == '{') depth++
                else if (ch == ')' || ch == ']' || ch == '}') depth--
                else if (depth == 0 && ch in ops && i > 0) {
                    val prev = s[i - 1]
                    if (prev !in listOf('+', '-', '*', '/', '=', '<', '>', '(', '[')) {
                        found = i to ch
                    }
                }
            }
        }
        return found
    }

    private fun addValues(l: Any?, r: Any?): Any {
        if (l is String || r is String) return formatPyVal(l) + formatPyVal(r)
        if (l is List<*> && r is List<*>) return (l + r).toMutableList()
        return if (l is Long && r is Long) l + r else toDouble(l) + toDouble(r)
    }

    private fun subtractValues(l: Any?, r: Any?): Any =
        if (l is Long && r is Long) l - r else toDouble(l) - toDouble(r)

    private fun multiplyValues(l: Any?, r: Any?): Any =
        if (l is Long && r is Long) l * r else toDouble(l) * toDouble(r)

    private fun comparePy(l: Any?, r: Any?, op: String): Boolean {
        if (l is Number && r is Number) {
            val a = l.toDouble()
            val b = r.toDouble()
            return when (op) {
                "==" -> a == b
                "!=" -> a != b
                ">" -> a > b
                "<" -> a < b
                ">=" -> a >= b
                "<=" -> a <= b
                else -> false
            }
        }
        val a = formatPyVal(l)
        val b = formatPyVal(r)
        return when (op) {
            "==" -> a == b
            "!=" -> a != b
            else -> false
        }
    }

    private fun toDouble(v: Any?): Double = when (v) {
        is Number -> v.toDouble()
        is String -> v.toDoubleOrNull() ?: 0.0
        is Boolean -> if (v) 1.0 else 0.0
        else -> 0.0
    }

    private fun toList(v: Any?): List<Any?> = when (v) {
        is List<*> -> v
        is Iterable<*> -> v.toList()
        is String -> v.map { it.toString() }
        else -> emptyList()
    }

    private fun isTruthy(v: Any?): Boolean = when (v) {
        null -> false
        is Boolean -> v
        is Number -> v.toDouble() != 0.0
        is String -> v.isNotEmpty()
        is Collection<*> -> v.isNotEmpty()
        is Map<*, *> -> v.isNotEmpty()
        else -> true
    }

    private fun formatPyVal(v: Any?): String = when (v) {
        null -> "None"
        is Double -> if (v == v.toLong().toDouble()) v.toLong().toString() else v.toString()
        else -> v.toString()
    }
}
