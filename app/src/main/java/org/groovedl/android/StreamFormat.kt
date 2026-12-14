package org.groovedl.android

import org.json.JSONObject

/** Codec metadata describes the audio, not necessarily its transport container. */
object StreamFormat {
    fun detect(metadata: JSONObject, contentType: String?, prefix: ByteArray): String? {
        val text = prefix.toString(Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        // Actual bytes take precedence even when the provider labels a manifest audio/flac.
        if (text.startsWith("#EXTM3U")) return "application/x-mpegURL"
        if (Regex("<(?:[A-Za-z_][\\w.-]*:)?MPD(?:\\s|>)").containsMatchIn(text)) return "application/dash+xml"
        if (prefix.take(4).toByteArray().contentEquals("fLaC".toByteArray())) return "audio/flac"
        if (prefix.size >= 8 && prefix.copyOfRange(4, 8).toString(Charsets.US_ASCII) in setOf("ftyp", "styp")) return "audio/mp4"
        if (text.startsWith("<") || text.startsWith("{") || text.startsWith("[")) throw UserError("Tido returned a document instead of a supported audio stream.")

        val type = contentType?.substringBefore(';')?.trim()?.lowercase()
        when (type) {
            "application/dash+xml" -> return type
            "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl" -> return "application/x-mpegURL"
            "audio/mp4", "video/mp4", "application/mp4" -> return "audio/mp4"
            "audio/flac", "audio/x-flac" -> return "audio/flac"
            "audio/mpeg", "audio/aac", "audio/ogg", "audio/webm" -> return type
            "text/html", "application/json" -> throw UserError("Tido did not return an audio stream.")
        }
        return when (metadata.optString("manifest").lowercase()) {
            "hls" -> "application/x-mpegURL"
            "dash" -> "application/dash+xml"
            else -> when (metadata.optString("container").lowercase()) {
                "mp4", "m4a", "fmp4" -> "audio/mp4"
                else -> when (metadata.optString("codec").lowercase()) {
                    "flac" -> "audio/flac"
                    "mp3" -> "audio/mpeg"
                    "aac" -> "audio/aac"
                    else -> null
                }
            }
        }
    }
}
