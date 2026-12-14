package org.groovedl.android

import org.json.JSONObject
import java.util.Locale

/** Source audio properties, never an estimate of the phone's output or PCM bitrate. */
data class QualityReport(
    val codec: String = "", val bitDepth: Int = 0, val sampleRate: Int = 0,
    val bitrate: Int = 0, val channels: Int = 0, val transport: String = ""
) {
    val lossless get() = codec in setOf("FLAC", "ALAC", "PCM")
    val badge get() = when {
        lossless && (bitDepth > 16 || sampleRate > 48000) -> "Hi-Res Lossless"
        lossless -> "Lossless"
        codec.isNotEmpty() -> codec
        else -> "Audio"
    }
    val rateLabel get() = if (sampleRate > 0) {
        val khz = sampleRate / 1000.0
        (if (sampleRate % 1000 == 0) String.format(Locale.ROOT, "%.0f", khz) else String.format(Locale.ROOT, "%.1f", khz)) + " kHz"
    } else ""
    val summary get() = listOf(codec, listOf(if (bitDepth > 0) "$bitDepth-bit" else "", rateLabel).filter { it.isNotEmpty() }.joinToString(" / "))
        .filter { it.isNotEmpty() }.joinToString(" · ")
    val details get() = listOf(
        "Codec" to codec,
        "Bit depth" to if (bitDepth > 0) "$bitDepth-bit" else "",
        "Sample rate" to rateLabel,
        "Stream bitrate" to if (bitrate > 0) "${(bitrate / 1000.0).toInt()} kbps" else "",
        "Channels" to when (channels) { 1 -> "Mono"; 2 -> "Stereo"; in 3..32 -> "$channels channels"; else -> "" },
        "Transport" to transport
    ).filter { it.second.isNotEmpty() }

    fun withSelectedFormat(mime: String?, rate: Int, bits: Int, bps: Int, channelCount: Int): QualityReport = copy(
        codec = codecName(mime).ifEmpty { codec },
        sampleRate = rate.takeIf { it in 8000..768000 } ?: sampleRate,
        bitDepth = bits.takeIf { it in 8..64 } ?: bitDepth,
        bitrate = bps.takeIf { it > 0 } ?: bitrate,
        channels = channelCount.takeIf { it in 1..32 } ?: channels
    )
    companion object {
        fun codecName(value: String?): String = when (value?.lowercase()) {
            "flac", "audio/flac" -> "FLAC"
            "alac", "audio/alac" -> "ALAC"
            "aac", "audio/aac", "audio/mp4a-latm" -> "AAC"
            "mp3", "audio/mpeg" -> "MP3"
            "opus", "audio/opus" -> "Opus"
            "vorbis", "audio/vorbis" -> "Vorbis"
            "pcm", "audio/raw" -> "PCM"
            else -> ""
        }
        fun fromProvider(json: JSONObject, mime: String?): QualityReport = QualityReport(
            codec = codecName(json.optString("codec")),
            bitDepth = json.optInt("bitDepth").takeIf { it in 8..64 && codecName(json.optString("codec")) in setOf("FLAC", "ALAC", "PCM") } ?: 0,
            sampleRate = json.optInt("sampleRate").takeIf { it in 8000..768000 } ?: 0,
            channels = json.optInt("channels").takeIf { it in 1..32 } ?: 0,
            transport = when (mime) { "application/dash+xml" -> "DASH"; "application/x-mpegURL" -> "HLS"; "audio/mp4" -> "MP4"; else -> "Direct audio" }
        )
    }
}
