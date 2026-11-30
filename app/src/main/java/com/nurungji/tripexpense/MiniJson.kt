package com.nurungji.tripexpense

/**
 * 아주 작은 JSON 읽기·쓰기.
 *
 * 백업 파일(data.json)을 JVM 단위 테스트에서도 그대로 읽고 쓸 수 있도록
 * 안드로이드(org.json)에 기대지 않고 직접 둔다. 지원 범위는 백업에 쓰는 만큼만이다.
 */
object MiniJson {

    fun write(value: Any?): String {
        val sb = StringBuilder()
        emit(sb, value)
        return sb.toString()
    }

    private fun emit(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is String -> emitString(sb, value)
            is Boolean -> sb.append(if (value) "true" else "false")
            is Int, is Long, is Short -> sb.append(value.toString())
            is Double -> {
                if (value == Math.floor(value) && !value.isInfinite()) sb.append(value.toLong().toString())
                else sb.append(value.toString())
            }
            is Float -> emit(sb, value.toDouble())
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(',')
                    first = false
                    emitString(sb, k.toString())
                    sb.append(':')
                    emit(sb, v)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (v in value) {
                    if (!first) sb.append(',')
                    first = false
                    emit(sb, v)
                }
                sb.append(']')
            }
            else -> emitString(sb, value.toString())
        }
    }

    private fun emitString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c)
            }
        }
        sb.append('"')
    }

    /** Map<String, Any?> / List<Any?> / String / Double / Boolean / null 로 돌려준다. */
    fun parse(text: String): Any? {
        val p = Parser(text)
        p.skipSpace()
        val v = p.value()
        p.skipSpace()
        return v
    }

    // ---------------------------------------------------------------- 읽기 도우미

    @Suppress("UNCHECKED_CAST")
    fun objOf(value: Any?): Map<String, Any?> =
        value as? Map<String, Any?> ?: emptyMap()

    @Suppress("UNCHECKED_CAST")
    fun listOf(value: Any?): List<Any?> =
        value as? List<Any?> ?: emptyList()

    fun str(map: Map<String, Any?>, key: String, def: String = ""): String =
        (map[key] as? String) ?: def

    fun int(map: Map<String, Any?>, key: String, def: Int = 0): Int = when (val v = map[key]) {
        is Double -> v.toInt()
        is Int -> v
        is Long -> v.toInt()
        is String -> v.toIntOrNull() ?: def
        else -> def
    }

    fun long(map: Map<String, Any?>, key: String, def: Long = 0L): Long = when (val v = map[key]) {
        is Double -> v.toLong()
        is Int -> v.toLong()
        is Long -> v
        is String -> v.toLongOrNull() ?: def
        else -> def
    }

    private class Parser(private val s: String) {
        private var i = 0

        fun skipSpace() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun value(): Any? {
            if (i >= s.length) return null
            return when (s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> { expect("true"); true }
                'f' -> { expect("false"); false }
                'n' -> { expect("null"); null }
                else -> num()
            }
        }

        private fun expect(word: String) {
            if (!s.startsWith(word, i)) throw IllegalArgumentException("JSON: ${word} 기대 (위치 $i)")
            i += word.length
        }

        private fun obj(): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            i++ // {
            skipSpace()
            if (i < s.length && s[i] == '}') { i++; return out }
            while (i < s.length) {
                skipSpace()
                val key = str()
                skipSpace()
                if (i >= s.length || s[i] != ':') throw IllegalArgumentException("JSON: ':' 기대 (위치 $i)")
                i++
                skipSpace()
                out[key] = value()
                skipSpace()
                if (i < s.length && s[i] == ',') { i++; continue }
                if (i < s.length && s[i] == '}') { i++; return out }
                throw IllegalArgumentException("JSON: '}' 기대 (위치 $i)")
            }
            return out
        }

        private fun arr(): List<Any?> {
            val out = ArrayList<Any?>()
            i++ // [
            skipSpace()
            if (i < s.length && s[i] == ']') { i++; return out }
            while (i < s.length) {
                skipSpace()
                out.add(value())
                skipSpace()
                if (i < s.length && s[i] == ',') { i++; continue }
                if (i < s.length && s[i] == ']') { i++; return out }
                throw IllegalArgumentException("JSON: ']' 기대 (위치 $i)")
            }
            return out
        }

        private fun str(): String {
            if (i >= s.length || s[i] != '"') throw IllegalArgumentException("JSON: 문자열 기대 (위치 $i)")
            i++
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) break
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
                                val hex = s.substring(i, minOf(i + 4, s.length))
                                i += hex.length
                                sb.append(hex.toInt(16).toChar())
                            }
                            else -> sb.append(e)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            return sb.toString()
        }

        private fun num(): Any {
            val start = i
            if (i < s.length && (s[i] == '-' || s[i] == '+')) i++
            while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '-' || s[i] == '+')) i++
            val text = s.substring(start, i)
            return text.toDoubleOrNull() ?: 0.0
        }
    }
}
