package org.groovedl.android

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class PlaybackStoreTest {
    private lateinit var context:Context
    private val stores=ArrayList<PlaybackStore>()
    private val row=Row("track","store-fixture","Fixture","Fixture artist",duration=100000)
    private fun store(legacy:List<Row> = emptyList())=PlaybackStore(context){legacy}.also { stores.add(it) }
    @Before fun setup(){context=InstrumentationRegistry.getInstrumentation().targetContext.createDeviceProtectedStorageContext();removeFiles()}
    @After fun cleanup(){stores.forEach { it.flush().get(10,TimeUnit.SECONDS);it.close() };removeFiles()}
    private fun removeFiles(){for(suffix in listOf("",".bak",".new"))File(context.filesDir,"playback-state.json$suffix").delete()}
    @Test fun stateSurvivesStoreRecreationWithoutTouchingTheLibrary() {
        val state=PlaybackSnapshot(listOf(PlaybackEntry(row,RadioSeed.song(row)),PlaybackEntry(row)),1,23456,true,1,listOf(1,0))
        val original=store();original.save(state);original.flush().get(10,TimeUnit.SECONDS)
        assertEquals(state,store().latest)
    }
    @Test fun clearingTheQueueCannotResurrectTheOldLegacyQueue() {
        val original=store(listOf(row));assertEquals(row,original.latest.entries.single().track)
        original.save(PlaybackSnapshot.EMPTY);original.flush().get(10,TimeUnit.SECONDS)
        assertTrue(store(listOf(row)).latest.entries.isEmpty())
    }
    @Test fun rapidSeeksAndClearAreWrittenInOrder() {
        val original=store()
        for(position in 0L..20L)original.save(PlaybackSnapshot(listOf(PlaybackEntry(row)),positionMs=position*1000))
        original.save(PlaybackSnapshot.EMPTY);original.flush().get(10,TimeUnit.SECONDS)
        assertEquals(PlaybackSnapshot.EMPTY,store().latest)
    }
    @Test fun aCorruptCheckpointDoesNotResurrectStaleLegacyData() {
        File(context.filesDir,"playback-state.json").writeText("incomplete fixture")
        assertTrue(store(listOf(row)).latest.entries.isEmpty())
    }
}
