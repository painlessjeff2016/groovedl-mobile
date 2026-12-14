package org.groovedl.android

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamFormatTest {
    private val flac = JSONObject("""{"codec":"flac","format":"FLAC 16-bit/44.1kHz"}""")

    @Test fun missingManifestFlagStillSelectsDash() {
        val mpd = """<?xml version="1.0"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static"><Period/></MPD>"""
        assertEquals("application/dash+xml", StreamFormat.detect(flac, "application/dash+xml", mpd.toByteArray()))
    }

    @Test fun bytesOverrideIncorrectFlacContentType() {
        assertEquals("application/dash+xml", StreamFormat.detect(flac, "audio/flac", "\uFEFF<?xml version=\"1.0\"?><dash:MPD xmlns:dash=\"urn:mpeg:dash:schema:mpd:2011\">".toByteArray()))
        assertEquals("application/x-mpegURL", StreamFormat.detect(flac, "audio/flac", "#EXTM3U\n#EXT-X-VERSION:7\n".toByteArray()))
    }

    @Test fun rawFlacRemainsProgressive() {
        assertEquals("audio/flac", StreamFormat.detect(flac, "application/octet-stream", "fLaC\u0000\u0000\u0000".toByteArray()))
    }

    @Test fun mp4ContainingFlacIsNotRawFlac() {
        assertEquals("audio/mp4", StreamFormat.detect(flac, "audio/flac", byteArrayOf(0,0,0,24) + "ftypisom".toByteArray()))
    }

    @Test fun mediaContentTypesAreNormalized() {
        assertEquals("application/x-mpegURL", StreamFormat.detect(flac, "Application/Vnd.Apple.MpegURL; charset=UTF-8", byteArrayOf(0)))
        assertEquals("audio/mp4", StreamFormat.detect(JSONObject("""{"codec":"aac"}"""), "audio/mp4", byteArrayOf(0)))
    }

    @Test fun explicitManifestHintStillWorksWhenProbeIsInconclusive() {
        assertEquals("application/dash+xml", StreamFormat.detect(JSONObject("""{"codec":"flac","manifest":"dash"}"""), null, byteArrayOf(0)))
    }

    @Test fun aacContainerHintPrecedesCodec() {
        assertEquals("audio/mp4", StreamFormat.detect(JSONObject("""{"codec":"aac","container":"m4a"}"""), null, byteArrayOf(0)))
    }

    @Test(expected = UserError::class) fun htmlErrorIsNotTreatedAsAudio() {
        StreamFormat.detect(flac, "audio/flac", "<!doctype html><html>Access denied</html>".toByteArray())
    }

    @Test(expected = UserError::class) fun jsonErrorIsNotTreatedAsAudio() {
        StreamFormat.detect(flac, "application/json", "{\"error\":\"expired\"}".toByteArray())
    }
}
