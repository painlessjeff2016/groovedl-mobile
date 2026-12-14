package org.groovedl.android

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class QualityReportTest {
    @Test fun currentSourcePropertiesDriveTheLabel() {
        val report=QualityReport.fromProvider(JSONObject("""{"codec":"flac","sampleRate":44100,"bitDepth":16,"quality":"MAX"}"""),"application/dash+xml")
        assertEquals("FLAC · 16-bit / 44.1 kHz",report.summary)
        assertEquals("Lossless",report.badge)
        assertEquals("DASH",report.transport)
    }
    @Test fun highResolutionPropertiesAreShownPrecisely() {
        val report=QualityReport("FLAC",24,96000)
        assertEquals("Hi-Res Lossless",report.badge)
        assertEquals("FLAC · 24-bit / 96 kHz",report.summary)
    }
    @Test fun compressedBitrateIsNeverInventedFromPcmProperties() {
        val report=QualityReport("FLAC",24,192000,channels=2)
        assertEquals(0,report.bitrate)
        assertFalse(report.details.any { it.first=="Stream bitrate" })
    }
    @Test fun activeFormatOverridesProviderCodecAndSampleRate() {
        val report=QualityReport("FLAC",16,44100).withSelectedFormat("audio/flac",96000,24,960000,2)
        assertEquals("FLAC · 24-bit / 96 kHz",report.summary)
        assertTrue(report.details.contains("Stream bitrate" to "960 kbps"))
        assertTrue(report.details.contains("Channels" to "Stereo"))
    }
    @Test fun absentActivePropertiesKeepKnownProviderValues() {
        val report=QualityReport("FLAC",24,88200).withSelectedFormat(null,-1,-1,-1,-1)
        assertEquals("FLAC · 24-bit / 88.2 kHz",report.summary)
    }
    @Test fun unknownPropertiesAreOmitted() {
        val report=QualityReport.fromProvider(JSONObject("""{"codec":"unknown","sampleRate":-1,"bitDepth":0}"""),null)
        assertEquals("",report.summary)
        assertFalse(report.lossless)
    }
    @Test fun aacIsNeverMarkedAsLossless() {
        val report=QualityReport.fromProvider(JSONObject("""{"codec":"aac","sampleRate":48000,"bitDepth":16}"""),"audio/mp4")
        assertEquals("AAC",report.badge)
        assertEquals(0,report.bitDepth)
        assertEquals("AAC · 48 kHz",report.summary)
    }
}
