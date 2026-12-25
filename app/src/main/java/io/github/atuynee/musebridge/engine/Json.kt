package io.github.atuynee.musebridge.engine

/**
 * Tiny dependency-free JSON reader/writer.
 *
 * The engine package must stay free of Android imports so it can be unit tested on a plain JVM
 * (android.jar's org.json is stubbed out in local unit tests). Objects parse to
 * LinkedHashMap<String, Any?>, arrays to ArrayList<Any?>, integers to Long, decimals to Double.
 */
object Json {
    fun parse(text: String): Any? = Parser(text).parseTop()

    fun parseObject(text: String): JObj =
        asObj(parse(text)) ?: throw IllegalArgumentException("JSON value is not an object")

    fun stringify(value: Any?): String = StringBuilder().also { write(it, value) }.toString()

    private fun write(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is String -> quote(sb, v)
            is Boolean -> sb.append(if (v) "true" else "false")
            is Int, is Long, is Short, is Byte -> sb.append(v.toString())
            is Double -> writeDouble(sb, v)
            is Float -> writeDouble(sb, v.toDouble())
            is Number -> writeDouble(sb, v.toDouble())
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, value) in v) {
                    if (!first) sb.append(',')
                    first = false
                    quote(sb, k.toString())
                    sb.append(':')
                    write(sb, value)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (item in v) {
                    if (!first) sb.append(',')
                    first = false
                    write(sb, item)
                }
                sb.append(']')
            }
            is Array<*> -> write(sb, v.asList())
            is IntArray -> write(sb, v.asList())
            is DoubleArray -> write(sb, v.asList())
            else -> quote(sb, v.toString())
        }
    }

    private fun writeDouble(sb: StringBuilder, d: Double) {
        if (d.isNaN() || d.isInfinite()) {
            sb.append("null")
        } else if (d == Math.floor(d) && Math.abs(d) < 1e15) {
            sb.append(d.toLong().toString())
        } else {
            sb.append(d.toString())
        }
    }

    private fun quote(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ' || c == '\u2028' || c == '\u2029') {
                    sb.append(String.format("\\u%04x", c.code))
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val s: String) {
        private var i = 0

        fun parseTop(): Any? {
            skipWs()
            val v = value(0)
            skipWs()
            if (i != s.length) fail("trailing characters")
            return v
        }

        private fun fail(msg: String): Nothing = throw IllegalArgumentException("JSON: $msg at $i")

        private fun skipWs() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        }

        private fun value(depth: Int): Any? {
            if (depth > 200) fail("nesting too deep")
            if (i >= s.length) fail("unexpected end")
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c in '0'..'9') num() else fail("unexpected '$c'")
            }
        }

        private fun literal(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) fail("bad literal")
            i += word.length
            return v
        }

        private fun obj(depth: Int): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            i++
            skipWs()
            if (i < s.length && s[i] == '}') { i++; return m }
            while (true) {
                skipWs()
                if (i >= s.length || s[i] != '"') fail("expected key")
                val k = str()
                skipWs()
                if (i >= s.length || s[i] != ':') fail("expected ':'")
                i++
                skipWs()
                m[k] = value(depth + 1)
                skipWs()
                if (i >= s.length) fail("unterminated object")
                when (s[i]) {
                    ',' -> i++
                    '}' -> { i++; return m }
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        private fun arr(depth: Int): List<Any?> {
            val l = ArrayList<Any?>()
            i++
            skipWs()
            if (i < s.length && s[i] == ']') { i++; return l }
            while (true) {
                skipWs()
                l.add(value(depth + 1))
                skipWs()
                if (i >= s.length) fail("unterminated array")
                when (s[i]) {
                    ',' -> i++
                    ']' -> { i++; return l }
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        private fun str(): String {
            val sb = StringBuilder()
            i++
            while (true) {
                if (i >= s.length) fail("unterminated string")
                val c = s[i++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (i >= s.length) fail("bad escape")
                        when (val e = s[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) fail("bad unicode escape")
                                sb.append(s.substring(i, i + 4).toInt(16).toChar())
                                i += 4
                            }
                            else -> fail("bad escape '$e'")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun num(): Any {
            val start = i
            if (s[i] == '-') i++
            var decimal = false
            while (i < s.length) {
                val c = s[i]
                if (c in '0'..'9') {
                    i++
                } else if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                    decimal = true; i++
                } else {
                    break
                }
            }
            val t = s.substring(start, i)
            if (t == "-" || t.isEmpty()) fail("bad number")
            return try {
                if (decimal) t.toDouble() else t.toLongOrNull() ?: t.toDouble()
            } catch (e: NumberFormatException) {
                fail("bad number '$t'")
            }
        }
    }
}

typealias JObj = Map<String, Any?>

@Suppress("UNCHECKED_CAST")
fun asObj(any: Any?): JObj? = any as? Map<String, Any?>

fun JObj.str(k: String, def: String = ""): String = (this[k] as? String) ?: def
fun JObj.strOrNull(k: String): String? = this[k] as? String
fun JObj.num(k: String, def: Double): Double = (this[k] as? Number)?.toDouble() ?: def
fun JObj.numOrNull(k: String): Double? = (this[k] as? Number)?.toDouble()
fun JObj.long(k: String, def: Long): Long = (this[k] as? Number)?.toLong() ?: def
fun JObj.int(k: String, def: Int): Int = (this[k] as? Number)?.toInt() ?: def
fun JObj.intOrNull(k: String): Int? = (this[k] as? Number)?.toInt()
fun JObj.bool(k: String, def: Boolean): Boolean = (this[k] as? Boolean) ?: def
fun JObj.obj(k: String): JObj? = asObj(this[k])
@Suppress("UNCHECKED_CAST")
fun JObj.list(k: String): List<Any?> = (this[k] as? List<Any?>) ?: emptyList()
fun JObj.objList(k: String): List<JObj> = list(k).mapNotNull { asObj(it) }
fun JObj.strList(k: String): List<String> = list(k).mapNotNull { it as? String }

/** Round to 4 decimals for compact wire output of normalized coordinates. */
fun r4(v: Double): Double = Math.round(v * 10000.0) / 10000.0
