package org.groovedl.android

import android.content.Context
import android.database.sqlite.SQLiteFullException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.groovedl.server.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class LocalPersistenceTest {
    @Test fun listeningCursorAndFrozenRetryJournalSurviveReopenWithoutDuplicateCredit() {
        val c=fixture()
        try {
            val db=LocalMusicDatabase(c);val a=scope(db);val lib=LibraryStore(c,a);val id=uuid();val at=System.currentTimeMillis()
            db.saveListening(a,ListeningCheckpoint(id,row,20000,null,"queue"))
            val tracker=ListeningTracker.durable(initial=db.listening(a,"queue"),checkpoint={db.saveListening(a,it)}){lib.record(it);true}
            tracker.state(row,0,true,0,at,queueContext="queue");(1..10).forEach{tracker.tick(it*1000L,at+it*1000L)}
            assertEquals(id,db.records(a,"history").single().id);assertTrue(db.listening(a,"queue")!!.qualified)
            LocalMusicDatabase.closeOpenHandles(c)
            val reopened=LocalMusicDatabase(c);val resumed=ListeningTracker.durable(initial=reopened.listening(a,"queue")){throw AssertionError("Duplicate resumed play")}
            resumed.state(row,0,true,0,at+100000,queueContext="queue");(1..30).forEach{resumed.tick(it*1000L,at+100000+it*1000L)}
            assertEquals(1,reopened.outbox(a).size)
            val retry=ListeningTracker.durable(checkpoint={reopened.saveListening(a,it)}){false}
            retry.state(row,0,true,0,at,queueContext="retry");(1..30).forEach{retry.tick(it*1000L,at+it*1000L)}
            val frozen=reopened.pendingListening(a).single();reopened.close()
            val third=LocalMusicDatabase(c);val restored=ListeningTracker.durable(initial=third.listening(a,"retry"),pending=third.pendingListening(a),checkpoint={third.saveListening(a,it)}){e->third.recordHistory(a,e.id,e.row,e.at,e.heardMs,e.durationMs,queueContext=e.context);true}
            restored.tick(0,at+1000000)
            assertTrue(third.pendingListening(a).isEmpty());assertEquals(2,third.outbox(a).size)
            assertEquals(frozen.at,jsonObject(third.get(a,"history",frozen.id)!!.payload).number("at_ms"));third.close()
        }finally{c.dispose()}
    }
    @Test fun restoringDatabaseWithoutItsInstallationIdentityRequiresReview() {
        val c=fixture()
        try {
            val db=LocalMusicDatabase(c);val a=scope(db);LibraryStore(c,a).save("favorites",listOf(row));val pending=db.outbox(a);db.close()
            LocalMusicDatabase.closeOpenHandles(c)
            val identity=File(c.noBackupFilesDir,"groovedl-server-v1/installation");val original=identity.readBytes()
            identity.writeText(uuid())
            try{LocalMusicDatabase(c);fail("Restored database silently reused a foreign installation identity")}catch(_:UserError){}
            identity.writeBytes(original)
            val reopened=LocalMusicDatabase(c);assertEquals(pending,reopened.outbox(a));reopened.close()
        }finally{c.dispose()}
    }
    @Test fun incompleteDatabaseRestoreCannotOverwriteExistingEditsWithLegacyInput() {
        val c=fixture()
        try {
            val db=LocalMusicDatabase(c);db.saveLibrary(LocalMusicDatabase.UNOWNED,"favorites",listOf(row));db.close()
            android.database.sqlite.SQLiteDatabase.openDatabase(LocalMusicDatabase.file(c).path,null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use{it.execSQL("DELETE FROM meta WHERE key='migration'")}
            prefs(c,"favorites",rows(5))
            try{LocalMusicDatabase(c);fail("Incomplete restore was automatically rebased")}catch(_:UserError){}
            android.database.sqlite.SQLiteDatabase.openDatabase(LocalMusicDatabase.file(c).path,null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use{sql->
                sql.rawQuery("SELECT COUNT(*) FROM entries",null).use{assertTrue(it.moveToFirst());assertEquals(1,it.getInt(0))}
            }
        }finally{c.dispose()}
    }
    @Test fun copiesWithExplicitOccurrenceIdsKeepThemButRemainUnowned() {
        val ids=listOf(uuid(),uuid());val id=uuid()
        val raw=JSONObject().put("id",id).put("title","Retained identities").put("createdAt",123)
            .put("tracks",JSONArray().put(row.json()).put(row.json())).put("occurrenceIds",JSONArray(ids)).toString()
        repeat(2) {
            val c=fixture()
            try {
                File(c.filesDir,"saved-playlists").apply{mkdirs()}.resolve("$id.json").writeText(raw)
                val store=SavedPlaylists(c);assertEquals(ids,store.get(id)!!.occurrenceIds)
                assertTrue(store.database.outbox(scope(store.database)).isEmpty());store.database.close()
            }finally{c.dispose()}
        }
    }
    @Test fun serverLogoutAndKeystoreLossDoNotChangeLocalPendingPartitions() {
        val c=fixture()
        try {
            val db=LocalMusicDatabase(c);val a=scope(db);LibraryStore(c,a).save("favorites",listOf(row))
            val pending=db.outbox(a);val key=PartitionKey(ServerOrigin.parse("https://example.test"),"00000000-0000-4000-8000-000000000002","account-A","00000000-0000-4000-8000-000000000001")
            val vault=AndroidServerStorage(c).vault
            // Synthetic fixture token via issuance parser, never a real account or provider token.
            val issued=Issuance.parse(ExactJson.parse("{\"token\":\"${"a".repeat(64)}\",\"user_id\":\"account-A\",\"device_id\":\"00000000-0000-4000-8000-000000000003\",\"session_kind\":\"app\",\"expires_at\":null}"),false)
            val credential=ServerCredential(ServerIdentity(key,issued.device),issued.token)
            assertTrue(vault.save(vault.header().revision,credential))
            val neverNetwork=ServerTransport {throw AssertionError("Unexpected network request")}
            assertTrue(ServerSessionManager(vault,neverNetwork).logout(false).localComplete)
            assertEquals(pending,db.outbox(a));assertTrue(db.outbox(scope(db,"account-B")).isEmpty())
            assertTrue(vault.save(vault.header().revision,credential))
            java.security.KeyStore.getInstance("AndroidKeyStore").apply{load(null);deleteEntry("groovedl.server.credential.v1")}
            val frozen=ServerSessionManager(vault,neverNetwork)
            try{frozen.activateStored(key.origin,key.deployment,true);fail()}catch(_:StorageFailure){}
            assertTrue(frozen.recoverStorage());assertEquals(pending,db.outbox(a));db.close()
        }finally{c.dispose()}
    }
    @Test fun corruptDatabaseAndOversizedOpaqueSourceAreRetainedRatherThanRecreatedOrTruncated() {
        val c=fixture()
        try {
            val file=LocalMusicDatabase.file(c);val invalid="unsupported database bytes".toByteArray();file.writeBytes(invalid)
            try{LocalMusicDatabase(c);fail("Corrupt file was silently replaced")}catch(_:android.database.sqlite.SQLiteException){}
            assertArrayEquals(invalid,file.readBytes())
        }finally{c.dispose()}
        val other=fixture()
        try {
            val raw="["+row.storageJson().dropLast(1)+",\"opaque\":\""+"x".repeat(600*1024)+"\"}]"
            prefs(other,"favorites",raw)
            val db=LocalMusicDatabase(other);assertTrue(db.library(LocalMusicDatabase.UNOWNED,"favorites").isEmpty())
            val item=db.recovery().first{it.source=="library/favorites"}
            assertArrayEquals(raw.toByteArray(),db.sourceBytes(item.source,item.digest));db.close()
        }finally{other.dispose()}
    }
    @Test fun uncertainNewEventsAndStaleOwnershipReviewsCannotCreateUploadableData() {
        val c=fixture()
        try {
            val lib=LibraryStore(c);val db=lib.database;val a=scope(db)
            lib.save("favorites",listOf(row));val reviewed=db.get(LocalMusicDatabase.UNOWNED,"library","favorites")!!.revision
            lib.toggle("favorites",row.copy(id="second"))
            try{db.adopt("library","favorites",a,true,reviewed);fail()}catch(_:UserError){}
            val event=uuid();db.recordHistory(a,event,row,0,500,null)
            assertNull(db.get(a,"history",event));assertTrue(db.outbox(a).isEmpty())
            assertTrue(db.recovery().any{it.source=="unqualified-event/$a/$event"})
            LibraryStore(c,a).save("queue",listOf(row));LibraryStore(c,a).recent(row)
            assertTrue(db.outbox(a).isEmpty());db.close()
        }finally{c.dispose()}
    }
    private fun fixture()=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
    private val row=Row("track","tido:track:opaque:one","Échos 🎵","Band","Album")
    private fun scope(db:LocalMusicDatabase,account:String="account-A",generation:String="00000000-0000-4000-8000-000000000001",origin:String="https://example.test",deployment:String="00000000-0000-4000-8000-000000000002") = db.partition(PartitionKey(ServerOrigin.parse(origin),deployment,account,generation))
    private fun prefs(c:Context,key:String,raw:String){assertTrue(c.getSharedPreferences("library",Context.MODE_PRIVATE).edit().putString(key,raw).commit())}
    private fun rows(n:Int)=JSONArray().apply{repeat(n){put(row.copy(id="native:$it").json())}}.toString()
    private fun legacyPlaylist(c:Context,n:Int):Pair<String,String> {
        val id=uuid();val raw="{\"id\":\"$id\",\"title\":\"Opaque 🎵\",\"createdAt\":123,\"extension\":{\"n\":9223372036854775807},\"tracks\":["+
            (0 until n).joinToString(","){row.storageJson().dropLast(1)+",\"opaque\":{\"n\":9007199254740993,\"zero\":-0}}"}+"]}"
        File(c.filesDir,"saved-playlists").apply{mkdirs()}.resolve("$id.json").writeText(raw)
        return id to raw
    }
    @Test fun legacyLibraryCountsAndOpaqueRowsSurviveMigrationAndFacadeReopen() {
        for(n in listOf(0,499,500,501,4000)) {
            val c=fixture()
            try {
                val raw=rows(n);prefs(c,"favorites",raw)
                val store=LibraryStore(c)
                assertEquals(n,store.list("favorites").size)
                assertEquals(raw,c.getSharedPreferences("library",0).getString("favorites",null))
                val ids=store.database.entries(LocalMusicDatabase.UNOWNED,"library","favorites").map{it.id}
                assertEquals(n,ids.toSet().size);store.database.close()
                val again=LibraryStore(c)
                assertEquals(ids,again.database.entries(LocalMusicDatabase.UNOWNED,"library","favorites").map{it.id})
                assertEquals((0 until n).map{"native:$it"},again.list("favorites").map{it.id})
                again.save("favorites",again.list("favorites")+row)
                assertEquals(n+1,LibraryStore(c).list("favorites").size)
                assertTrue(again.database.outbox(LocalMusicDatabase.UNOWNED).isEmpty());again.database.close()
            }finally{c.dispose()}
        }
    }
    @Test fun tenThousandIdenticalPlaylistOccurrencesPreserveOrderOpaquePayloadAndEdits() {
        val c=fixture()
        try {
            val (id,raw)=legacyPlaylist(c,10000);val second=legacyPlaylist(c,3).first
            val store=SavedPlaylists(c);val p=store.get(id)!!
            assertEquals(10000,p.tracks.size);assertEquals(10000,p.occurrenceIds.toSet().size)
            val entries=store.database.entries(store.scope,"playlist",id)
            assertTrue(entries.all{it.payload.contains("9007199254740993")&&it.payload.contains("\"zero\":-0")})
            val source=File(c.filesDir,"saved-playlists/$id.json");assertEquals(raw,source.readText())
            store.rename(id,"Renamed")
            assertTrue(store.database.get(store.scope,"playlist",id)!!.payload.contains("9223372036854775807"))
            val new=LocalEntry(uuid(),row.copy(id="youtube:unmapped:opaque").storageJson())
            val reordered=listOf(entries.last())+entries.dropLast(1).drop(1)+new
            val renamed=store.get(id)!!;val edited=store.edit(id,renamed.revision,reordered)
            assertEquals(10000,edited.tracks.size);assertEquals(entries.last().id,edited.occurrenceIds.first())
            assertFalse(edited.occurrenceIds.contains(entries.first().id));assertEquals(new.id,edited.occurrenceIds.last())
            try{store.edit(id,renamed.revision,entries);fail("Stale edit accepted")}catch(_:UserError){}
            store.database.close()
            val reopened=SavedPlaylists(c)
            assertEquals(edited,reopened.get(id));assertEquals(3,reopened.get(second)!!.tracks.size)
            reopened.delete(second);assertNull(reopened.get(second));assertEquals(edited,reopened.get(id));reopened.database.close()
        }finally{c.dispose()}
    }
    @Test fun interruptionAtEveryMigrationBoundaryIsIdempotentAndKeepsSources() {
        for(boundary in listOf("source-archived","document-imported","before-marker","before-commit","after-commit")) {
            val c=fixture()
            try {
                val raw=rows(501);prefs(c,"favorites",raw)
                try{LocalMusicDatabase(c){if(it==boundary)throw MigrationInterruption()};fail("Missing failure boundary $boundary")}catch(_:MigrationInterruption){}
                assertEquals(raw,c.getSharedPreferences("library",0).getString("favorites",null))
                val db=LocalMusicDatabase(c);val entries=db.entries(LocalMusicDatabase.UNOWNED,"library","favorites")
                assertEquals(501,entries.size);db.close()
                val reopened=LocalMusicDatabase(c)
                assertEquals(entries,reopened.entries(LocalMusicDatabase.UNOWNED,"library","favorites"));assertTrue(reopened.recovery().isEmpty());reopened.close()
            }finally{c.dispose()}
        }
    }
    @Test fun malformedUnsupportedAndRestoredSourcesRemainRecoverableWithoutReimport() {
        val c=fixture()
        try {
            prefs(c,"favorites",rows(2));prefs(c,"albums","[null,{\"kind\":\"future-provider-kind\"}]")
            prefs(c,"unknown_future","{\"opaque\":9223372036854775807}")
            c.getSharedPreferences("saved_playlist_index",0).edit().putString("rows",JSONArray().put(Row("saved",uuid(),"Missing snapshot").json()).toString()).commit()
            val bad=File(c.filesDir,"saved-playlists").apply{mkdirs()}.resolve("broken.json").apply{writeBytes(byteArrayOf(0xc3.toByte(),0x28))}
            val db=LocalMusicDatabase(c);assertEquals(2,db.library(LocalMusicDatabase.UNOWNED,"favorites").size)
            val recoveries=db.recovery();assertTrue(recoveries.size>=3)
            assertTrue(recoveries.any{it.source=="playlist-index/rows"})
            val item=recoveries.first{it.source=="playlist/broken.json"}
            assertArrayEquals(bad.readBytes(),db.sourceBytes(item.source,item.digest))
            val before=db.entries(LocalMusicDatabase.UNOWNED,"library","favorites");db.close()
            prefs(c,"favorites",rows(3))
            val restored=LocalMusicDatabase(c);assertEquals(before,restored.entries(LocalMusicDatabase.UNOWNED,"library","favorites"))
            val changed=restored.recovery().first{it.source=="library/favorites"}
            assertArrayEquals(rows(3).toByteArray(),restored.sourceBytes(changed.source,changed.digest));restored.close()
            prefs(c,"favorites",rows(2));val again=LocalMusicDatabase(c)
            assertEquals(before,again.entries(LocalMusicDatabase.UNOWNED,"library","favorites"));again.close()
        }finally{c.dispose()}
    }
    @Test fun ownershipIsExplicitPartitionedAndOutboxSnapshotsAreImmutable() {
        val c=fixture()
        try {
            prefs(c,"recent",rows(1))
            val library=LibraryStore(c);library.save("favorites",listOf(row,row));val db=library.database
            val a=scope(db);val b=scope(db,"account-B");val generation=scope(db,generation="00000000-0000-4000-8000-000000000003")
            val host=scope(db,origin="https://other.test");val deployment=scope(db,deployment="00000000-0000-4000-8000-000000000004")
            assertEquals(5,setOf(a,b,generation,host,deployment).size)
            assertTrue(db.outbox(a).isEmpty())
            try{db.adopt("library","favorites",a,false,1);fail()}catch(_:UserError){}
            db.adopt("library","favorites",a,true,1)
            assertEquals(2,db.library(LocalMusicDatabase.UNOWNED,"favorites").size)
            val initial=db.outbox(a).single();val firstEntries=db.outboxEntries(a,initial.id)
            val owned=LibraryStore(c,a);assertTrue(owned.mixRecent().isEmpty());assertEquals(1,library.mixRecent().size)
            owned.toggle("favorites",row.copy(id="new"))
            assertEquals(2,db.outbox(a).size);assertEquals(firstEntries,db.outboxEntries(a,initial.id))
            for(other in listOf(b,generation,host,deployment))assertTrue(db.outbox(other).isEmpty())
            val ops=db.outbox(a);db.close();val reopened=LocalMusicDatabase(c)
            assertEquals(ops,reopened.outbox(a));assertEquals(firstEntries,reopened.outboxEntries(a,initial.id));reopened.close()
        }finally{c.dispose()}
    }
    @Test fun failedTransactionsLeaveNeitherEditNorOutboxAndConcurrentWritersDoNotLoseEdits() {
        val c=fixture()
        try {
            var failAt="";val db=LocalMusicDatabase(c){if(it==failAt)throw SQLiteFullException("synthetic disk full")};val a=scope(db)
            for(boundary in listOf("edit-written","outbox-written","before-commit")) {
                failAt=boundary
                try{db.replace(a,"library","favorites","{}",listOf(LocalEntry(uuid(),row.storageJson())));fail()}catch(_:SQLiteFullException){}
                failAt="";assertNull(db.get(a,"library","favorites"));assertTrue(db.outbox(a).isEmpty());assertTrue(db.entries(a,"library","favorites").isEmpty())
            }
            val stores=List(4){LibraryStore(c,a)};val pool=Executors.newFixedThreadPool(4)
            try{val jobs=stores.mapIndexed {n,s->pool.submit{repeat(25){s.toggle("favorites",row.copy(id="$n:$it"))}}};jobs.forEach{it.get(30,TimeUnit.SECONDS)}}finally{pool.shutdownNow()}
            assertEquals(100,db.library(a,"favorites").size);assertEquals(100,db.outbox(a).size)
            db.close();val again=LocalMusicDatabase(c);assertEquals(100,again.library(a,"favorites").size);assertEquals(100,again.outbox(a).size);again.close()
        }finally{c.dispose()}
    }
    @Test fun historyHasStableIdsMeasuredDurationAndIndependentPendingRetention() {
        val c=fixture()
        try {
            val base=LocalMusicDatabase(c);val a=scope(base);val store=LibraryStore(c,a)
            val at=1800000000000L
            val e=QualifiedListen(uuid(),row,at,1000,1999)
            store.record(e);store.record(e)
            assertEquals(1,base.outbox(a).size)
            val unknown=QualifiedListen(uuid(),row,at,30000,null);store.record(unknown)
            try{store.record(e.copy(heardMs=2000));fail()}catch(_:UserError){}
            repeat(1005){store.record(QualifiedListen(uuid(),row,at+it+1,30000,null))}
            assertEquals(1000,store.history().size);assertEquals(1007,base.records(a,"history").size);assertEquals(1007,base.outbox(a).size)
            val ids=base.outbox(a).map{it.id};base.close()
            val reopened=LocalMusicDatabase(c);assertEquals(ids,reopened.outbox(a).map{it.id})
            val short=jsonObject(reopened.get(a,"history",e.id)!!.payload)
            assertEquals(1999L,short.number("duration_ms"));assertEquals("measured",short.text("provenance"))
            assertTrue(jsonObject(reopened.get(a,"history",unknown.id)!!.payload)["duration_ms"]===JsonValue.Null)
            assertEquals(reopened.installationId(),short.text("installation_id"));reopened.close()
        }finally{c.dispose()}
    }
    @Test fun legacyHistoryPreservesRepeatedQualifiedOccurrencesButNeverPromotesRecents() {
        val c=fixture()
        try {
            val legacy=JSONObject().put("track",row.json()).put("at",1800000000000L).put("heardMs",1000)
            prefs(c,"listening_history",JSONArray().put(legacy).put(legacy).put(JSONObject().put("heardMs",0)).toString());prefs(c,"recent",rows(5))
            val db=LocalMusicDatabase(c);val events=db.records(LocalMusicDatabase.UNOWNED,"history")
            assertEquals(2,events.size);assertEquals(2,events.map{it.id}.toSet().size)
            assertTrue(events.all{jsonObject(it.payload).text("provenance")=="legacy_qualified"&&jsonObject(it.payload)["duration_ms"]===JsonValue.Null})
            val a=scope(db);try{db.adopt("history",events.first().id,a,true,1);fail()}catch(_:UserError){}
            assertTrue(db.outbox(a).isEmpty());assertTrue(db.recovery().any{it.reason.contains("Uncertain history")})
            db.close();val again=LocalMusicDatabase(c);assertEquals(events,again.records(LocalMusicDatabase.UNOWNED,"history"));again.close()
        }finally{c.dispose()}
    }
}
