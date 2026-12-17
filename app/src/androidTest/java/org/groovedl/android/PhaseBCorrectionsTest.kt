package org.groovedl.android

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.groovedl.server.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PhaseBCorrectionsTest {
    private val row=Row("track","native:fixture","Fixture 🎵")
    private fun fixture()=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
    private fun scope(db:LocalMusicDatabase,account:String="A")=db.partition(PartitionKey(ServerOrigin.parse("https://example.test"),"00000000-0000-4000-8000-000000000001",account,"00000000-0000-4000-8000-000000000002"))
    private fun reject(block:()->Unit){try{block();fail("Conflicting or incomplete state was accepted")}catch(_:UserError){}}
    private fun record(db:LocalMusicDatabase,scope:String,e:QualifiedListen)=db.recordHistory(scope,e.id,e.row,e.at,e.heardMs,e.durationMs,queueContext=e.context)
    private fun cursor(e:QualifiedListen)=ListeningCheckpoint(e.id,e.row,e.heardMs,e.durationMs,e.context,pending=listOf(e))
    private fun sql(c:Context,block:(SQLiteDatabase)->Unit){LocalMusicDatabase.closeOpenHandles(c);SQLiteDatabase.openDatabase(LocalMusicDatabase.file(c).path,null,SQLiteDatabase.OPEN_READWRITE).use(block)}
    private fun descendants(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{descendants(v.getChildAt(it))}else emptyList())

    @Test fun mixedOversizedLibraryRetainsSupportedSiblingsAndBlocksWholePlaylist() {
        val c=fixture()
        try {
            val first=row.copy(id="first",title="Review First").storageJson()
            val huge=row.copy(id="large",title="Blocked Value").storageJson().dropLast(1)+",\"opaque\":\""+"x".repeat(600*1024)+"\"}"
            val last=row.copy(id="last",title="Review Last").storageJson().dropLast(1)+",\"future\":{\"n\":9007199254740993,\"zero\":-0}}"
            val raw="[$first,$huge,$last]"
            c.getSharedPreferences("library",0).edit().putString("favorites",raw).commit()
            val id=uuid();val playlist="{\"id\":\"$id\",\"title\":\"Blocked Whole Playlist\",\"createdAt\":1,\"tracks\":$raw}"
            File(c.filesDir,"saved-playlists").apply{mkdirs()}.resolve("$id.json").writeText(playlist)
            val library=LibraryStore(c);val db=library.database
            assertEquals(listOf("first","last"),library.list("favorites").map{it.id})
            val entries=db.entries(LocalMusicDatabase.UNOWNED,"library","favorites")
            assertEquals(listOf(first,last).map{ExactJson.encode(ExactJson.parse(it))},entries.map{it.payload})
            val item=db.recovery().single{it.source=="library/favorites"}
            assertTrue(item.reason.contains("index 1"));assertArrayEquals(raw.toByteArray(),db.sourceBytes(item.source,item.digest))
            val blocked=db.recovery().single{it.source=="playlist/$id.json"}
            assertTrue(blocked.reason.startsWith("Blocked playlist"));assertTrue(blocked.reason.contains("entire snapshot retained"))
            assertArrayEquals(playlist.toByteArray(),db.sourceBytes(blocked.source,blocked.digest))
            val saved=SavedPlaylists(c);assertNull(saved.get(id));assertTrue(saved.list().isEmpty())
            LocalMusicDatabase.closeOpenHandles(c)
            val reopened=LibraryStore(c)
            assertEquals(entries,reopened.database.entries(LocalMusicDatabase.UNOWNED,"library","favorites"))
            assertEquals(2,reopened.database.recovery().size)
            // Exercise the actual page renderer with the migrated facade result, without copying
            // fixture data into the application's normal library or making catalogue requests.
            val inst=InstrumentationRegistry.getInstrumentation();val app=inst.targetContext.applicationContext as GrooveApplication
            val automatic=app.updates.automatic;app.updates.automatic=false
            val activity=inst.startActivitySync(Intent(inst.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
            try{inst.runOnMainSync {
                val type=Class.forName("org.groovedl.android.MainActivity\$Page")
                val constructor=type.declaredConstructors.single{it.parameterCount==7}.apply{isAccessible=true}
                val page=constructor.newInstance("Recovered library",reopened.list("favorites"),null,"library",false,null,null)
                MainActivity::class.java.getDeclaredMethod("showPage",type).apply{isAccessible=true}.invoke(activity,page)
                val text=descendants(activity.window.decorView).filterIsInstance<TextView>().map{it.text.toString()}
                assertTrue("Review First" in text);assertTrue("Review Last" in text);assertFalse("Blocked Value" in text)
            }}finally{inst.runOnMainSync{activity.finish()};app.updates.automatic=automatic}
        }finally{c.dispose()}
    }

    @Test fun frozenPayloadReservesUuidAndStaleJournalWritesCannotResurrectIt() {
        val c=fixture()
        try {
            var db=LocalMusicDatabase(c);val a=scope(db)
            val original=QualifiedListen(uuid(),row,System.currentTimeMillis(),30000,null,"queue")
            val conflict=original.copy(heardMs=30001)
            reject{db.saveListening(a,cursor(original).copy(pending=listOf(original,conflict)))}
            assertTrue(db.pendingListening(a).isEmpty());assertNull(db.listening(a,"queue"))
            db.saveListening(a,cursor(original));db.close();db=LocalMusicDatabase(c)
            reject{record(db,a,conflict)}
            assertEquals(listOf(original),db.pendingListening(a));assertTrue(db.records(a,"history").isEmpty());assertTrue(db.outbox(a).isEmpty())
            db.saveListening(a,cursor(original));assertEquals(listOf(original),db.pendingListening(a))
            record(db,a,original);val operations=db.outbox(a);assertEquals(1,operations.size)
            db.close();db=LocalMusicDatabase(c)
            record(db,a,original);db.saveListening(a,cursor(original))
            assertTrue(db.pendingListening(a).isEmpty());assertEquals(operations,db.outbox(a))
            reject{db.saveListening(a,cursor(conflict))};reject{record(db,a,conflict)}
            assertEquals(operations,db.outbox(a));assertTrue(db.pendingListening(a).isEmpty());db.close()
        }finally{c.dispose()}
    }

    @Test fun quarantineIsTerminalAcrossReopenAndDoesNotReserveAnotherAccountsUuid() {
        val c=fixture()
        try {
            var db=LocalMusicDatabase(c);val a=scope(db);val b=scope(db,"B")
            val invalid=QualifiedListen(uuid(),row,System.currentTimeMillis(),999,null,"queue")
            record(db,a,invalid)
            val item=db.recovery().single{it.source=="unqualified-event/$a/${invalid.id}"}
            val evidence=db.sourceBytes(item.source,item.digest)
            db.close();db=LocalMusicDatabase(c)
            record(db,a,invalid);db.saveListening(a,cursor(invalid))
            val valid=invalid.copy(heardMs=30000)
            reject{record(db,a,valid)};reject{db.saveListening(a,cursor(valid))}
            assertTrue(db.records(a,"history").isEmpty());assertTrue(db.outbox(a).isEmpty());assertTrue(db.pendingListening(a).isEmpty())
            assertEquals(listOf(item),db.recovery());assertArrayEquals(evidence,db.sourceBytes(item.source,item.digest))
            record(db,b,valid);record(db,b,valid)
            assertEquals(1,db.outbox(b).size);assertTrue(db.outbox(a).isEmpty());db.close()
        }finally{c.dispose()}
    }

    @Test fun inconsistentPreCorrectionHistoryAndJournalAreFrozenWithoutDeletingEvidence() {
        val c=fixture()
        try {
            var db=LocalMusicDatabase(c);val a=scope(db)
            val committed=QualifiedListen(uuid(),row,System.currentTimeMillis(),30000,null,"queue")
            record(db,a,committed);val operations=db.outbox(a)
            val frozen=committed.copy(heardMs=30001)
            sql(c){it.execSQL("INSERT INTO meta VALUES(?,?)",arrayOf("listen-pending/$a/${frozen.id}",JSONObject().put("id",frozen.id).put("track",row.json()).put("at",frozen.at).put("heard",frozen.heardMs).put("duration",JSONObject.NULL).put("context",frozen.context).toString()))}
            db=LocalMusicDatabase(c)
            reject{record(db,a,committed)};reject{record(db,a,frozen)};reject{db.saveListening(a,cursor(frozen))}
            assertEquals(operations,db.outbox(a));assertEquals(listOf(frozen),db.pendingListening(a))
            assertEquals(30000L,jsonObject(db.get(a,"history",committed.id)!!.payload).number("heard_ms"));db.close()
        }finally{c.dispose()}
    }

    @Test fun everyNonPristineSurfaceWithoutMarkerStopsBeforeIdentityReplacementOrImport() {
        val cases=listOf("outbox","outbox_entries","partitions","entries","identity","retry","cursor","sources","source_chunks","recovery","sqlite_sequence")
        val tables=listOf("meta","partitions","records","entries","outbox","outbox_entries","sources","source_chunks","recovery","sqlite_sequence")
        for(case in cases) {
            val c=fixture()
            try {
                LocalMusicDatabase(c).close()
                val identity=File(c.noBackupFilesDir,"groovedl-server-v1/installation");val before=identity.readBytes()
                val id=uuid()
                sql(c){db->
                    db.beginTransaction()
                    try {
                        tables.forEach{db.execSQL("DELETE FROM $it")}
                        when(case){
                            "outbox"->db.execSQL("INSERT INTO outbox(id,scope,collection,document,revision,payload,deleted) VALUES(?,?,?,?,?,?,?)",arrayOf<Any>(id,"retained-scope","playlist",uuid(),1,"{}",0))
                            "outbox_entries"->db.execSQL("INSERT INTO outbox_entries VALUES(?,?,?,?)",arrayOf<Any>(id,uuid(),0,row.storageJson()))
                            "partitions"->db.execSQL("INSERT INTO partitions VALUES(?,?,?,?,?)",arrayOf(id,"https://example.test",uuid(),"retained-account",uuid()))
                            "entries"->db.execSQL("INSERT INTO entries VALUES(?,?,?,?,?,?)",arrayOf<Any>("retained-scope","playlist",id,uuid(),0,row.storageJson()))
                            "identity"->db.execSQL("INSERT INTO meta VALUES('installation','retained-original-identity')")
                            "retry"->db.execSQL("INSERT INTO meta VALUES('listen-pending/retained/id','retained-frozen-payload')")
                            "cursor"->db.execSQL("INSERT INTO meta VALUES('listen-cursor/retained/queue','retained-cursor')")
                            "sources"->db.execSQL("INSERT INTO sources VALUES('retained','digest')")
                            "source_chunks"->db.execSQL("INSERT INTO source_chunks VALUES(?,?,?,?)",arrayOf<Any>("retained","digest",0,byteArrayOf(1,2,3)))
                            "recovery"->db.execSQL("INSERT INTO recovery VALUES('retained','digest','review')")
                            "sqlite_sequence"->db.execSQL("INSERT INTO sqlite_sequence VALUES('outbox',7)")
                        }
                        db.setTransactionSuccessful()
                    }finally{db.endTransaction()}
                }
                fun counts():Map<String,Long> {var result=emptyMap<String,Long>();sql(c){db->result=tables.associateWith{t->db.rawQuery("SELECT COUNT(*) FROM $t",null).use{it.moveToFirst();it.getLong(0)}}};return result}
                val retained=counts()
                c.getSharedPreferences("library",0).edit().putString("favorites",JSONArray().put(row.json()).toString()).commit()
                reject{LocalMusicDatabase(c)}
                assertEquals(case,retained,counts());assertArrayEquals(before,identity.readBytes())
                sql(c){db->
                    db.rawQuery("SELECT value FROM meta WHERE key='migration'",null).use{assertFalse(it.moveToFirst())}
                    if(case=="identity")db.rawQuery("SELECT value FROM meta WHERE key='installation'",null).use{assertTrue(it.moveToFirst());assertEquals("retained-original-identity",it.getString(0))}
                }
            }finally{c.dispose()}
        }
    }

    @Test fun unreadableExistingPlaylistDirectoryCannotBeTreatedAsMissing() {
        val c=fixture();val directory=File(c.filesDir,"saved-playlists").apply{mkdirs()}
        try {
            val id=uuid();File(directory,"$id.json").writeText(JSONObject().put("id",id).put("title","Retained").put("createdAt",1).put("tracks",JSONArray().put(row.json())).toString())
            val identity=AndroidServerStorage(c).installationId()
            c.getSharedPreferences("library",0).edit().putString("favorites",JSONArray().put(row.json()).toString()).commit()
            Os.chmod(directory.path,0)
            assertTrue(directory.exists());assertTrue(directory.isDirectory);assertNull(directory.listFiles())
            try{LocalMusicDatabase(c);fail("Unreadable directory was treated as empty")}catch(_:java.io.IOException){}
            assertFalse(LocalMusicDatabase.file(c).exists());assertEquals(identity,AndroidServerStorage(c).installationId())
            Os.chmod(directory.path,448)
            val db=LocalMusicDatabase(c);assertEquals(1,db.library(LocalMusicDatabase.UNOWNED,"favorites").size);assertEquals(1,db.records(LocalMusicDatabase.UNOWNED,"playlist").size);db.close()
        }finally{Os.chmod(directory.path,448);c.dispose()}
    }

    @Test fun knownOutboxOperationCannotBeReadThroughAnotherScope() {
        val c=fixture()
        try {
            val db=LocalMusicDatabase(c);val a=scope(db);val b=scope(db,"B")
            val entries=listOf(LocalEntry(uuid(),row.storageJson()),LocalEntry(uuid(),row.storageJson()),LocalEntry(uuid(),row.copy(id="last").storageJson()))
            db.replace(a,"playlist",uuid(),"{}",entries)
            val op=db.outbox(a).single()
            assertEquals(entries,db.outboxEntries(a,op.id));assertTrue(db.outboxEntries(b,op.id).isEmpty())
            assertTrue(db.outboxEntries(LocalMusicDatabase.UNOWNED,op.id).isEmpty());assertTrue(db.outboxEntries(a,uuid()).isEmpty())
            db.close();val again=LocalMusicDatabase(c);assertEquals(entries,again.outboxEntries(a,op.id));assertTrue(again.outboxEntries(b,op.id).isEmpty());again.close()
        }finally{c.dispose()}
    }
}
