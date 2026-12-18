package org.groovedl.server

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

class ProtocolFailure : Exception("Invalid GrooveDL Server response.")

/** Opaque objects never become numbers because of a user-controlled property name. */
sealed class JsonValue {
    final override fun toString() = "[JSON value]"
    data class Obj(val fields: Map<String, JsonValue>) : JsonValue()
    data class Arr(val items: List<JsonValue>) : JsonValue()
    data class Str(val value: String) : JsonValue()
    data class Num(val raw: String) : JsonValue()
    data class Bool(val value: Boolean) : JsonValue()
    object Null : JsonValue()
}

object ExactJson {
    fun parse(bytes: ByteArray, maxNodes:Int = Int.MAX_VALUE, maxNumberLength:Int = Int.MAX_VALUE): JsonValue {
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) { throw ProtocolFailure() }
        return parse(text,maxNodes,maxNumberLength)
    }
    fun parse(text: String, maxNodes:Int = Int.MAX_VALUE, maxNumberLength:Int = Int.MAX_VALUE): JsonValue {
        require(maxNodes>0 && maxNumberLength>0)
        var at = 0
        var nodes = 0
        fun fail(): Nothing = throw ProtocolFailure()
        fun white() { while (at < text.length && text[at] in " \t\r\n") at++ }
        fun string(): String {
            if (at >= text.length || text[at++] != '"') fail()
            val out = StringBuilder()
            while (at < text.length) {
                val c = text[at++]
                if (c == '"') {
                    val s = out.toString()
                    var i = 0
                    while (i < s.length) {
                        if (s[i].isHighSurrogate()) {
                            if (i + 1 >= s.length || !s[i + 1].isLowSurrogate()) fail()
                            i += 2
                        } else { if (s[i].isLowSurrogate()) fail(); i++ }
                    }
                    return s
                }
                if (c < ' ') fail()
                if (c != '\\') { out.append(c); continue }
                if (at >= text.length) fail()
                when (val e = text[at++]) {
                    '"', '\\', '/' -> out.append(e)
                    'b' -> out.append('\b')
                    'f' -> out.append('\u000c')
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    'u' -> {
                        if (at + 4 > text.length) fail()
                        val digits = text.substring(at, at + 4)
                        if (digits.any { it !in "0123456789abcdefABCDEF" }) fail()
                        out.append(digits.toInt(16).toChar()); at += 4
                    }
                    else -> fail()
                }
            }
            fail()
        }
        fun value(depth: Int): JsonValue {
            if (depth > 128 || ++nodes > maxNodes) fail()
            white()
            if (at >= text.length) fail()
            return when (text[at]) {
                '{' -> {
                    at++; white(); val fields = linkedMapOf<String, JsonValue>()
                    if (at < text.length && text[at] == '}') { at++; JsonValue.Obj(fields) }
                    else {
                        while (true) {
                            white(); val k = string(); if (fields.containsKey(k)) fail()
                            white(); if (at >= text.length || text[at++] != ':') fail()
                            fields[k] = value(depth + 1); white()
                            if (at >= text.length) fail()
                            val sep = text[at++]; if (sep == '}') break
                            if (sep != ',') fail()
                        }
                        JsonValue.Obj(fields)
                    }
                }
                '[' -> {
                    at++; white(); val items = mutableListOf<JsonValue>()
                    if (at < text.length && text[at] == ']') { at++; JsonValue.Arr(items) }
                    else {
                        while (true) {
                            items += value(depth + 1); white()
                            if (at >= text.length) fail()
                            val sep = text[at++]; if (sep == ']') break
                            if (sep != ',') fail()
                        }
                        JsonValue.Arr(items)
                    }
                }
                '"' -> JsonValue.Str(string())
                't' -> { if (!text.startsWith("true", at)) fail(); at += 4; JsonValue.Bool(true) }
                'f' -> { if (!text.startsWith("false", at)) fail(); at += 5; JsonValue.Bool(false) }
                'n' -> { if (!text.startsWith("null", at)) fail(); at += 4; JsonValue.Null }
                else -> {
                    // Android ICU's regex matcher copies the entire input on reset. Matching
                    // every number against a multi-MiB playlist makes parsing quadratic.
                    val start=at
                    if(text[at]=='-')at++
                    if(at>=text.length)fail()
                    if(text[at]=='0')at++ else {
                        if(text[at] !in '1'..'9')fail()
                        while(at<text.length&&text[at] in '0'..'9')at++
                    }
                    if(at<text.length&&text[at]=='.') {
                        at++;val digits=at
                        while(at<text.length&&text[at] in '0'..'9')at++
                        if(at==digits)fail()
                    }
                    if(at<text.length&&text[at] in "eE") {
                        at++;if(at<text.length&&text[at] in "+-")at++
                        val digits=at
                        while(at<text.length&&text[at] in '0'..'9')at++
                        if(at==digits)fail()
                    }
                    text.substring(start,at).also { if(it.length>maxNumberLength)fail() }.let { JsonValue.Num(it) }
                }
            }
        }
        val result = value(0); white(); if (at != text.length) fail()
        return result
    }
    fun encode(v: JsonValue): String = when (v) {
        is JsonValue.Obj -> v.fields.entries.joinToString(",", "{", "}") { quote(it.key) + ":" + encode(it.value) }
        is JsonValue.Arr -> v.items.joinToString(",", "[", "]") { encode(it) }
        is JsonValue.Str -> quote(v.value)
        is JsonValue.Num -> {
            if (!Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?").matches(v.raw)) throw ProtocolFailure()
            v.raw
        }
        is JsonValue.Bool -> v.value.toString()
        JsonValue.Null -> "null"
    }
    private fun quote(s: String): String = buildString {
        append('"')
        for (c in s) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\u000c' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c < ' ') append("\\u" + c.code.toString(16).padStart(4, '0')) else append(c)
        }
        append('"')
    }
    fun obj(vararg pairs: Pair<String, JsonValue>) = JsonValue.Obj(linkedMapOf(*pairs))
    fun text(s: String) = JsonValue.Str(s)
    fun int64(v: JsonValue, positive: Boolean = false): Long {
        val raw = (v as? JsonValue.Num)?.raw ?: throw ProtocolFailure()
        if (!Regex("0|[1-9][0-9]*").matches(raw)) throw ProtocolFailure()
        val n = raw.toLongOrNull() ?: throw ProtocolFailure()
        if (positive && n == 0L) throw ProtocolFailure()
        return n
    }
}

internal fun JsonValue.objectFields(): Map<String, JsonValue> = (this as? JsonValue.Obj)?.fields ?: throw ProtocolFailure()
internal fun JsonValue.string(): String = (this as? JsonValue.Str)?.value ?: throw ProtocolFailure()
internal fun JsonValue.boolean(): Boolean = (this as? JsonValue.Bool)?.value ?: throw ProtocolFailure()
internal fun Map<String, JsonValue>.required(k: String) = this[k] ?: throw ProtocolFailure()
internal fun Map<String, JsonValue>.string(k: String) = required(k).string()
internal fun Map<String, JsonValue>.long(k: String) = ExactJson.int64(required(k))
internal fun Map<String, JsonValue>.bool(k: String) = required(k).boolean()

object RetryAfter {
    fun seconds(raw: String?): Long {
        if (raw == null || raw.isEmpty() || raw.any { it !in '0'..'9' }) return 300
        val significant = raw.trimStart('0').ifEmpty { "0" }
        if (significant.length > 19) return Long.MAX_VALUE
        return BigInteger(significant).min(BigInteger.valueOf(Long.MAX_VALUE)).toLong().coerceAtLeast(300)
    }
    fun add(a: Long, b: Long): Long {
        require(a >= 0 && b >= 0)
        return if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
    }
    fun deadline(nowMillis: Long, seconds: Long): Long =
        add(nowMillis, if (seconds > Long.MAX_VALUE / 1000) Long.MAX_VALUE else seconds * 1000)
}
