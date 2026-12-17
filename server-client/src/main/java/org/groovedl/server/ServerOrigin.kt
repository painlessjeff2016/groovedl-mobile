package org.groovedl.server

import java.net.IDN
import java.net.Inet6Address
import java.net.InetAddress
import java.text.Normalizer
import java.util.Locale

class InvalidOrigin : Exception("Use an unambiguous root HTTPS origin.")

/** A credential scope, never a provider/addon URL. Construction performs no DNS or I/O. */
class ServerOrigin private constructor(val value: String) {
    override fun equals(other: Any?) = other is ServerOrigin && value == other.value
    override fun hashCode() = value.hashCode()
    override fun toString() = value
    companion object {
        fun parse(input: String): ServerOrigin {
            fun bad(): Nothing = throw InvalidOrigin()
            if (input.any { it <= ' ' || it == '\u007f' || Character.isWhitespace(it) ||
                    Character.isSpaceChar(it) || Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt() ||
                    it in "\\?#%@" }) bad()
            val m = Regex("https://([^/]+)/?", RegexOption.IGNORE_CASE).matchEntire(input) ?: bad()
            val authority = m.groupValues[1]
            val host: String
            val portText: String?
            if (authority.startsWith("[")) {
                val close = authority.indexOf(']')
                if (close < 0) bad()
                val literal = authority.substring(1, close)
                if (!literal.contains(':') || literal.any { it !in "0123456789abcdefABCDEF:." }) bad()
                val address = try { InetAddress.getByName(literal) } catch (_: Exception) { bad() }
                if (address !is Inet6Address) bad() // Reject unsupported mapped forms rather than re-scope.
                host = "[" + ipv6(address.address) + "]"
                val rest = authority.substring(close + 1)
                portText = if (rest.isEmpty()) null else if (rest.startsWith(":")) rest.substring(1) else bad()
            } else {
                if (authority.count { it == ':' } > 1) bad()
                val split = authority.split(':', limit = 2)
                val raw = split[0]
                portText = split.getOrNull(1)
                if (raw.isEmpty() || raw.endsWith('.')) bad()
                val pieces = raw.split('.')
                if (pieces.all { p -> p.isNotEmpty() && p.all { it in '0'..'9' } }) {
                    if (pieces.size != 4 || pieces.any { it.length > 1 && it.startsWith('0') || (it.toIntOrNull() ?: 999) > 255 }) bad()
                    host = raw
                } else {
                    if (pieces.last().all { it in '0'..'9' } || pieces.last().startsWith("0x", true)) bad()
                    val nfc = Normalizer.normalize(raw, Normalizer.Form.NFC).lowercase(Locale.ROOT)
                    host = try { IDN.toASCII(nfc, IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT) } catch (_: Exception) { bad() }
                    if (host.isEmpty() || host.endsWith('.') || host.length > 253) bad()
                    // Platform IDNA versions differ. Do not silently map e.g. sharp-s to another host.
                    if (nfc.any { it.code > 127 } && IDN.toUnicode(host).lowercase(Locale.ROOT) != nfc) bad()
                }
            }
            val port = portText?.let {
                if (it.isEmpty() || it.any { c -> c !in '0'..'9' }) bad()
                it.toIntOrNull()?.takeIf { n -> n in 1..65535 } ?: bad()
            }
            return ServerOrigin("https://" + host + if (port == null || port == 443) "" else ":" + port)
        }
        private fun ipv6(bytes: ByteArray): String {
            val groups = (0..7).map { ((bytes[it * 2].toInt() and 255) shl 8) or (bytes[it * 2 + 1].toInt() and 255) }
            var start = -1; var count = 0; var i = 0
            while (i < 8) {
                if (groups[i] != 0) { i++; continue }
                val begin = i
                while (i < 8 && groups[i] == 0) i++
                if (i - begin > count && i - begin >= 2) { start = begin; count = i - begin }
            }
            if (start < 0) return groups.joinToString(":") { it.toString(16) }
            return groups.take(start).joinToString(":") { it.toString(16) } + "::" +
                groups.drop(start + count).joinToString(":") { it.toString(16) }
        }
    }
}
