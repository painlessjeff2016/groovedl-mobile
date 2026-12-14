package org.groovedl.android

import android.os.Bundle

object QualityExtras {
    const val TRACK = "groovedl.quality.track"
    fun encode(track: String, quality: QualityReport) = Bundle().apply {
        putString(TRACK, track)
        putString("codec", quality.codec); putInt("bits", quality.bitDepth)
        putInt("rate", quality.sampleRate); putInt("bps", quality.bitrate)
        putInt("channels", quality.channels); putString("transport", quality.transport)
    }
    fun decode(extras: Bundle, track: String): QualityReport? {
        if (track.isEmpty() || extras.getString(TRACK) != track) return null
        return QualityReport(extras.getString("codec").orEmpty(), extras.getInt("bits"), extras.getInt("rate"),
            extras.getInt("bps"), extras.getInt("channels"), extras.getString("transport").orEmpty())
    }
}
