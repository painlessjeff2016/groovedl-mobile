package org.groovedl.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QualityExtrasTest {
    @Test fun reportsRemainBoundToTheCurrentRecording() {
        val report=QualityReport("FLAC",24,96000,channels=2,transport="DASH")
        val extras=QualityExtras.encode("track:one",report)
        assertEquals(report,QualityExtras.decode(extras,"track:one"))
        assertNull(QualityExtras.decode(extras,"track:two"))
        assertNull(QualityExtras.decode(extras,""))
    }
}
