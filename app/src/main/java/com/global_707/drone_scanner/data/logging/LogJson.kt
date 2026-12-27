package com.global_707.drone_scanner.data.logging

/**
 * 小而自包含的 JSON 编解码器。
 *
 * 不依赖 Android 的 org.json（JVM 单测里是桩），只处理日志需要的对象/数组/字符串/数字/布尔/null。
 */
object LogJson {
    class ParseException(message: String) : Exception(message)

    fun stringify(value: Any?): String = buildString { write(value, this) }

    fun encodeEvent(event: LogEvent): String = stringify(
        linkedMapOf(
            "ts" to event.ts,
            "schemaVersion" to event.schemaVersion,
            "level" to event.level.name,
            "runId" to event.runId,
            "scanId" to event.scanId,
            "scope" to event.scope,
            "event" to event.event,
            "result" to event.result,
            "errorCode" to event.errorCode,
            "elapsedMs" to event.elapsedMs,
            "data" to event.data,
        ),
    )

    @Suppress("UNCHECKED_CAST")
    fun decodeEvent(line: String): LogEvent? {
        return try {
            val raw = parse(line) as? Map<String, Any?> ?: return null
            val level = LogLevel.parse(raw["level"] as? String) ?: return null
            val ts = raw["ts"] as? String ?: return null
            val schema = (raw["schemaVersion"] as? Number)?.toInt() ?: return null
            if (schema != LOG_SCHEMA_VERSION) return null
            val runId = raw["runId"] as? String ?: return null
            val scope = raw["scope"] as? String ?: return null
            val event = raw["event"] as? String ?: return null
            val data = (raw["data"] as? Map<String, Any?>)
                ?.let { normalizeDecodedMap(it) }
                ?: emptyMap()
            LogEvent(
                ts = ts,
                schemaVersion = schema,
                level = level,
                runId = runId,
                scanId = raw["scanId"] as? String,
                scope = scope,
                event = event,
                result = raw["result"] as? String,
                errorCode = raw["errorCode"] as? String,
                elapsedMs = (raw["elapsedMs"] as? Number)?.toLong(),
                data = data,
            )
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun normalizeDecodedMap(map: Map<String, Any?>): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        map.forEach { (key, value) ->
            out[key] = when (value) {
                is Map<*, *> -> normalizeDecodedMap(value as Map<String, Any?>)
                is List<*> -> value
                else -> value
            }
        }
        return out
    }

    fun parse(text: String): Any? {
        val parser = Parser(text)
        val value = parser.value()
        parser.space()
        if (!parser.done()) throw ParseException("JSON 末尾存在多余内容")
        return value
    }

    private fun write(value: Any?, out: StringBuilder) {
        when (value) {
            null -> out.append("null")
            is String -> writeString(value, out)
            is Boolean -> out.append(value)
            is Int, is Long, is Short, is Byte -> out.append(value.toString())
            is Float -> {
                require(value.isFinite()) { "日志数字必须为有限值" }
                out.append(value.toString())
            }
            is Double -> {
                require(value.isFinite()) { "日志数字必须为有限值" }
                out.append(value.toString())
            }
            is Number -> out.append(value.toString())
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((key, item) in value) {
                    if (!first) out.append(',')
                    first = false
                    writeString(key.toString(), out)
                    out.append(':')
                    write(item, out)
                }
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                var first = true
                for (item in value) {
                    if (!first) out.append(',')
                    first = false
                    write(item, out)
                }
                out.append(']')
            }
            is Array<*> -> write(value.asList(), out)
            else -> writeString(value.toString(), out)
        }
    }

    private fun writeString(value: String, out: StringBuilder) {
        out.append('"')
        for (c in value) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (c < ' ') {
                    out.append("\\u")
                    out.append(c.code.toString(16).padStart(4, '0'))
                } else {
                    out.append(c)
                }
            }
        }
        out.append('"')
    }

    private class Parser(private val source: String) {
        private var pos = 0

        fun done(): Boolean = pos >= source.length

        fun space() {
            while (!done() && source[pos].isWhitespace()) pos++
        }

        fun value(): Any? {
            space()
            if (done()) throw ParseException("JSON 意外结束")
            return when (source[pos]) {
                '{' -> obj()
                '[' -> array()
                '"' -> string()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                '-', in '0'..'9' -> number()
                else -> throw ParseException("非法 JSON 字符：${source[pos]}")
            }
        }

        private fun literal(word: String, result: Any?): Any? {
            if (!source.startsWith(word, pos)) throw ParseException("非法 JSON 字面量")
            pos += word.length
            return result
        }

        private fun obj(): Map<String, Any?> {
            expect('{')
            val result = LinkedHashMap<String, Any?>()
            space()
            if (peek() == '}') {
                pos++
                return result
            }
            while (true) {
                space()
                val key = string()
                space()
                expect(':')
                result[key] = value()
                space()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return result
                    }
                    else -> throw ParseException("JSON 对象缺少逗号或右花括号")
                }
            }
        }

        private fun array(): List<Any?> {
            expect('[')
            val result = ArrayList<Any?>()
            space()
            if (peek() == ']') {
                pos++
                return result
            }
            while (true) {
                result.add(value())
                space()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return result
                    }
                    else -> throw ParseException("JSON 数组缺少逗号或右方括号")
                }
            }
        }

        private fun string(): String {
            expect('"')
            val out = StringBuilder()
            while (!done()) {
                val c = source[pos++]
                when (c) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (done()) throw ParseException("JSON 转义意外结束")
                        when (val escaped = source[pos++]) {
                            '"', '\\', '/' -> out.append(escaped)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (pos + 4 > source.length) throw ParseException("不完整的 Unicode 转义")
                                val hex = source.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: throw ParseException("非法 Unicode 转义")
                                out.append(code.toChar())
                                pos += 4
                            }
                            else -> throw ParseException("非法 JSON 转义")
                        }
                    }
                    else -> {
                        if (c < ' ') throw ParseException("字符串含未转义控制字符")
                        out.append(c)
                    }
                }
            }
            throw ParseException("JSON 字符串未结束")
        }

        private fun number(): Number {
            val start = pos
            if (peek() == '-') pos++
            if (peek() == '0') {
                pos++
            } else {
                val digits = pos
                while (peek() in '0'..'9') pos++
                if (pos == digits) throw ParseException("非法 JSON 数字")
            }
            var floating = false
            if (peek() == '.') {
                floating = true
                pos++
                val digits = pos
                while (peek() in '0'..'9') pos++
                if (pos == digits) throw ParseException("非法 JSON 小数")
            }
            if (peek() == 'e' || peek() == 'E') {
                floating = true
                pos++
                if (peek() == '+' || peek() == '-') pos++
                val digits = pos
                while (peek() in '0'..'9') pos++
                if (pos == digits) throw ParseException("非法 JSON 指数")
            }
            val token = source.substring(start, pos)
            return if (floating) token.toDoubleOrNull() ?: throw ParseException("非法 JSON 数字")
            else token.toLongOrNull() ?: token.toDoubleOrNull() ?: throw ParseException("非法 JSON 数字")
        }

        private fun peek(): Char = if (done()) '\u0000' else source[pos]

        private fun expect(c: Char) {
            if (peek() != c) throw ParseException("期望 $c")
            pos++
        }
    }
}
