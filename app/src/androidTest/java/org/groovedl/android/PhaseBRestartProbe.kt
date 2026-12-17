package org.groovedl.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.groovedl.server.PartitionKey
import org.groovedl.server.ServerOrigin
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Invoke seed, force-stop only the disposable test app, then invoke verify in a new process. */
@RunWith(AndroidJUnit4::class)
class PhaseBRestartProbe {
    @Test fun committedIdsAndPendingOperationsSurviveActualProcessStop() {
        val mode=InstrumentationRegistry.getArguments().getString("phaseB")
        assumeTrue(mode in setOf("seed","verify"))
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        if(mode=="seed")MusicFixtureContext(base,"phase-b-restart").dispose()
        val c=MusicFixtureContext(base,"phase-b-restart")
        val db=LocalMusicDatabase(c)
        val p=db.partition(PartitionKey(ServerOrigin.parse("https://example.test"),"00000000-0000-4000-8000-000000000002","synthetic-account","00000000-0000-4000-8000-000000000001"))
        val marker=File(c.filesDir,"assertions.json")
        if(mode=="seed") {
            val store=SavedPlaylists(c,p);val row=Row("track","native:unmapped","Synthetic 🎵")
            val saved=store.save("Durable repeated occurrences",List(2000){row})
            LibraryStore(c,p).save("favorites",List(501){row.copy(id="native:$it")})
            val event=uuid();db.saveListening(p,ListeningCheckpoint(event,row,1000,1999,"process-resume"))
            db.recordHistory(p,event,row,System.currentTimeMillis(),1000,1999,queueContext="process-resume")
            marker.writeText(JSONObject().put("playlist",saved.id).put("entries",JSONArray(saved.occurrenceIds))
                .put("outbox",JSONArray(db.outbox(p).map{it.id})).put("event",event).put("installation",db.installationId()).toString())
            if(InstrumentationRegistry.getArguments().getString("hold")=="1") {
                InstrumentationRegistry.getInstrumentation().sendStatus(0,android.os.Bundle().apply{putString("phaseB","committed")})
                Thread.sleep(45000) // External runner force-stops this disposable process with its WAL open.
                fail("Expected the disposable process to be externally stopped after commit")
            }
            db.close();store.database.close()
        }else {
            val expected=JSONObject(marker.readText());val store=SavedPlaylists(c,p);val saved=store.get(expected.getString("playlist"))!!
            assertEquals((0 until expected.getJSONArray("entries").length()).map{expected.getJSONArray("entries").getString(it)},saved.occurrenceIds)
            assertEquals(2000,saved.tracks.size);assertEquals(501,db.library(p,"favorites").size)
            assertEquals((0 until expected.getJSONArray("outbox").length()).map{expected.getJSONArray("outbox").getString(it)},db.outbox(p).map{it.id})
            assertEquals(1999L,jsonObject(db.get(p,"history",expected.getString("event"))!!.payload).number("duration_ms"))
            val cursor=db.listening(p,"process-resume")!!;assertTrue(cursor.qualified);assertEquals(expected.getString("event"),cursor.id)
            val resumed=ListeningTracker.durable(initial=cursor){throw AssertionError("Resumed occurrence qualified twice")}
            resumed.state(cursor.row,1999,true,0,System.currentTimeMillis(),queueContext="process-resume")
            (1..5).forEach{resumed.tick(it*1000L,System.currentTimeMillis())}
            assertEquals(expected.getString("installation"),db.installationId());db.close();store.database.close();c.dispose()
        }
    }
}
