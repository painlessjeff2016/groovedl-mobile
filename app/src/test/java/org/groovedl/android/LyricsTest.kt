package org.groovedl.android

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LyricsTest {
    @Test fun timestampsFractionsRepeatedLinesAndWordTimesAreParsed() {
        val lines=LyricsDocument.lrc("[ar:Fixture artist]\n[00:01.2][00:03.045]<00:01.20>Fixture <00:01.50>words\n[00:02]Second line")
        assertEquals(listOf(1200L,2000L,3045L),lines.map { it.timeMs })
        assertEquals(listOf("Fixture words","Second line","Fixture words"),lines.map { it.text })
    }
    @Test fun offsetAndEmptyTimedLinesArePreserved() {
        val lines=LyricsDocument.lrc("[offset:-500]\n[00:00.100]Opening\n[00:04.00]\n[00:99.00]Invalid")
        assertEquals(listOf(LyricLine(0,"Opening"),LyricLine(3500,"")),lines)
    }
    @Test fun activeLineHandlesSeekingAndTimeBeforeTheFirstLine() {
        val doc=LyricsDocument(listOf(LyricLine(1000,"A"),LyricLine(3000,"B")),"","Fixture")
        assertEquals(-1,doc.activeLine(999));assertEquals(0,doc.activeLine(1000));assertEquals(1,doc.activeLine(5000));assertEquals(0,doc.activeLine(2000))
    }
    @Test fun structuredTimingFallbackRejectsInvalidTimes() {
        val doc=LyricsDocument.parse(JSONObject("""{"found":true,"source":"fixture","lines":[{"t":3,"text":"Later"},{"t":1.25,"text":"First"},{"t":-1,"text":"Bad"},{"t":"oops","text":"Bad"}]}"""))
        assertEquals(listOf(1250L,3000L),doc.lines.map { it.timeMs });assertEquals("fixture",doc.source)
    }
    @Test fun plainAndInstrumentalAndMissingResultsAreDistinct() {
        val plain=LyricsDocument.parse(JSONObject("""{"found":true,"plain":"Fixture text"}"""));assertTrue(plain.lines.isEmpty());assertEquals("Fixture text",plain.plain)
        assertTrue(LyricsDocument.parse(JSONObject("""{"found":true,"instrumental":true}""")).instrumental)
        val absent=LyricsDocument.parse(JSONObject("""{"found":false,"plain":"Ignore stale data"}"""));assertEquals("",absent.plain)
    }
}
