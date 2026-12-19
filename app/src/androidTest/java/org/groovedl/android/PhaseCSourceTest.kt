package org.groovedl.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.groovedl.server.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhaseCSourceTest {
    private val p=PartitionKey(ServerOrigin.parse("https://example.test"),"00000000-0000-4000-8000-000000000010","synthetic-A","00000000-0000-4000-8000-000000000011")
    private val caps=Capabilities("0.4.5-draft","0.8.9-alpha.6",false,Resource.entries.associate{it.path to it.budget},20971520,
        listOf("revision_journals","tombstones","quarantine_projection","taste_preferences_v1","structured_errors").associateWith{true},listOf(1,2,3,4,5,6))
    private class Access(override val partition:PartitionKey):ResourceAccess {
        var live=true;var sent=false
        var libraryRecord:RemoteRecord?=null
        override fun check(){if(!live)throw StaleSession()}
        override fun commit(block:()->Unit){check();block()}
        override fun freeze(){live=false}
        override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?):ServerResponse {
            check()
            val raw=if(method=="POST") {
                sent=true
                val changes=(ExactJson.parse(body!!) as JsonValue.Obj).fields["changes"] as JsonValue.Arr
                val mutation=(changes.items.single() as JsonValue.Obj).fields
                val key=(mutation["key"] as JsonValue.Str).value
                if(resource==Resource.LIBRARY)libraryRecord=RemoteRecord(key,"playlist",7,(mutation["deleted"] as JsonValue.Bool).value,mutation.getValue("metadata"))
                "{\"results\":[{\"key\":\"$key\",\"status\":\"applied\",\"revision\":7}]}"
            }else if(resource==Resource.LIBRARY&&libraryRecord!=null) {
                val after=path.substringAfter("after=").toLong();val record=libraryRecord!!
                ExactJson.encode(ExactJson.obj("changes" to JsonValue.Arr(if(record.revision>after)listOf(record.json())else emptyList()),"cursor" to JsonValue.Num(maxOf(after,record.revision).toString()),"has_more" to JsonValue.Bool(false)))
            }else if(sent&&resource==Resource.FAVOURITES)"{\"changes\":[{\"key\":\"tido:1\",\"kind\":\"track\",\"metadata\":{\"title\":\"Approved\"},\"deleted\":false,\"revision\":7}],\"cursor\":7,\"has_more\":false}"
            else "{\"changes\":[],\"cursor\":0,\"has_more\":false}"
            return ServerResponse(200,mapOf("Content-Type" to listOf("application/json"),"Cache-Control" to listOf("no-store"),"X-GrooveDL-Deployment" to listOf(partition.deployment),"X-GrooveDL-Generation" to listOf(partition.generation)),raw.toByteArray())
        }
    }
    @Test fun reviewedBSourceRequiresOwnershipPartitionConfirmationAndCurrentRevision() {
        val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            val db=LocalMusicDatabase(c);val owned=db.partition(p)
            db.saveLibrary(owned,"favorites",listOf(Row("track","native:1","Local")))
            val op=db.outbox(owned).single();val source=ReviewedResourceSource.review(db,owned,op.id)
            val intent=ApprovedResourceIntent(uuid(),op.record.revision,"tido:1","track",false,ExactJson.obj("title" to JsonValue.Str("Approved")),op.id)
            SQLiteResourceStorage(c).use{store->
                val e=ResourceEngine(Access(p),store,caps);assertTrue(e.bootstrap(4))
                try{source.prepare(e,Resource.FAVOURITES,intent,false);fail()}catch(_:UserError){}
                try{ReviewedResourceSource.review(db,LocalMusicDatabase.UNOWNED,op.id);fail()}catch(_:UserError){}
                val foreign=ResourceEngine(Access(p.copy(account="B")),store,caps);foreign.bootstrap(4)
                try{source.prepare(foreign,Resource.FAVOURITES,intent,true);fail()}catch(_:UserError){}
                db.saveLibrary(owned,"favorites",listOf(Row("track","native:2","Newer")))
                try{source.prepare(e,Resource.FAVOURITES,intent,true);fail()}catch(_:ProtocolFailure){}
                assertTrue(e.retained(Resource.FAVOURITES).isEmpty());assertEquals(2,db.outbox(owned).size)
            }
            db.close()
        }finally{c.dispose()}
    }
    @Test fun playlistProjectionCannotShortenReorderOrReplaceOccurrenceIds() {
        val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            val db=LocalMusicDatabase(c);val scope=db.partition(p)
            val store=SavedPlaylists(c,scope);val saved=store.save("Duplicate tracks",List(3){Row("track","native:1","Repeated")})
            val op=db.outbox(scope).single();val source=ReviewedResourceSource.review(db,scope,op.id)
            fun intent(ids:List<String>)=ApprovedResourceIntent(uuid(),saved.revision,saved.id,"playlist",false,ExactJson.obj("name" to JsonValue.Str(saved.title),"tracks" to JsonValue.Arr(ids.map{ExactJson.obj("id" to JsonValue.Str(it),"title" to JsonValue.Str("Repeated"))})),op.id)
            SQLiteResourceStorage(c).use{resources->
                val e=ResourceEngine(Access(p),resources,caps);e.bootstrap(4)
                for(ids in listOf(saved.occurrenceIds.dropLast(1),saved.occurrenceIds.reversed(),List(3){uuid()}))try{source.prepare(e,Resource.LIBRARY,intent(ids),true);fail()}catch(_:UserError){}
                source.prepare(e,Resource.LIBRARY,intent(saved.occurrenceIds),true)
                assertEquals(1,e.retained(Resource.LIBRARY).size)
            }
            store.database.close();db.close()
        }finally{c.dispose()}
    }
    @Test fun reviewedCurrentPlaylistDeletionAcknowledgesAndReopensWithoutResurrection() {
        val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            val db=LocalMusicDatabase(c);val scope=db.partition(p);val playlists=SavedPlaylists(c,scope)
            val saved=playlists.save("Delete explicitly",List(3){Row("track","native:1","Repeated")})
            val metadata=ExactJson.obj("name" to JsonValue.Str(saved.title),"tracks" to JsonValue.Arr(saved.occurrenceIds.map{ExactJson.obj("id" to JsonValue.Str(it),"title" to JsonValue.Str("Repeated"))}))
            val access=Access(p).apply{libraryRecord=RemoteRecord(saved.id,"playlist",5,false,metadata)}
            playlists.delete(saved.id);val deletion=db.outbox(scope).last();assertTrue(deletion.record.deleted);assertNull(db.get(scope,"playlist",saved.id))
            val source=ReviewedResourceSource.review(db,scope,deletion.id)
            val intent=ApprovedResourceIntent(uuid(),deletion.record.revision,saved.id,"playlist",true,ExactJson.obj(),deletion.id)
            SQLiteResourceStorage(c).use{resources->
                val e=ResourceEngine(access,resources,caps);e.bootstrap(4)
                try{source.prepare(e,Resource.LIBRARY,ApprovedResourceIntent(uuid(),deletion.record.revision,uuid(),"playlist",true,ExactJson.obj(),deletion.id),true);fail()}catch(_:UserError){}
                val other=ResourceEngine(Access(p.copy(account="foreign")),resources,caps);other.bootstrap(4)
                try{source.prepare(other,Resource.LIBRARY,intent,true);fail()}catch(_:UserError){}
                source.prepare(e,Resource.LIBRARY,intent,true)
                assertEquals(PushProgress.ACKNOWLEDGED,e.pushOne(Resource.LIBRARY));assertEquals(5L,e.cursor(Resource.LIBRARY));assertTrue(e.bootstrap(4));assertEquals(7L,e.cursor(Resource.LIBRARY))
            }
            SQLiteResourceStorage(c).use{resources->
                val reopened=ResourceEngine(access,resources,caps);assertTrue(reopened.view(Resource.LIBRARY,saved.id).remote!!.deleted)
                assertEquals("acked",jsonObject(ExactJson.encode(reopened.retained(Resource.LIBRARY).single())).text("state"))
            }
            assertTrue(db.currentSnapshot(scope,"playlist",saved.id)!!.first.deleted);assertTrue(db.currentSnapshot(scope,"playlist",saved.id)!!.second.isEmpty());assertNull(playlists.get(saved.id));assertEquals(2,db.outbox(scope).size)
            playlists.database.close();db.close()
        }finally{c.dispose()}
    }
    @Test fun stalePlaylistDeletionAndUnknownRemoteTargetRemainRetainedWithoutUpload() {
        val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            val db=LocalMusicDatabase(c);val scope=db.partition(p);val playlists=SavedPlaylists(c,scope)
            val saved=playlists.save("Retain",listOf(Row("track","native:1","Repeated")))
            val original=db.currentSnapshot(scope,"playlist",saved.id)!!
            playlists.delete(saved.id);val deletion=db.outbox(scope).last();val source=ReviewedResourceSource.review(db,scope,deletion.id)
            val intent=ApprovedResourceIntent(uuid(),deletion.record.revision,saved.id,"playlist",true,ExactJson.obj(),deletion.id)
            SQLiteResourceStorage(c).use{resources->
                val e=ResourceEngine(Access(p),resources,caps);e.bootstrap(4)
                try{source.prepare(e,Resource.LIBRARY,intent,true);fail()}catch(_:ProtocolFailure){} // No known remote base.
                db.replace(scope,"playlist",saved.id,original.first.payload,original.second,expected=deletion.record.revision)
                try{source.prepare(e,Resource.LIBRARY,intent,true);fail()}catch(_:ProtocolFailure){}
                assertTrue(e.retained(Resource.LIBRARY).isEmpty());assertEquals(3,db.outbox(scope).size);assertFalse(db.currentSnapshot(scope,"playlist",saved.id)!!.first.deleted)
            }
            playlists.database.close();db.close()
        }finally{c.dispose()}
    }
    @Test fun acknowledgementOfOldFrozenIntentCannotEraseNewerLocalEdit() {
        val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            val db=LocalMusicDatabase(c);val owned=db.partition(p);db.saveLibrary(owned,"favorites",listOf(Row("track","native:1","Local")))
            val original=db.outbox(owned).single();val source=ReviewedResourceSource.review(db,owned,original.id)
            SQLiteResourceStorage(c).use{store->
                val e=ResourceEngine(Access(p),store,caps);e.bootstrap(4)
                source.prepare(e,Resource.FAVOURITES,ApprovedResourceIntent(uuid(),original.record.revision,"tido:1","track",false,ExactJson.obj("title" to JsonValue.Str("Approved")),original.id),true)
                db.saveLibrary(owned,"favorites",listOf(Row("track","native:2","Newer")))
                val newer=db.outbox(owned).last()
                assertEquals(PushProgress.ACKNOWLEDGED,e.pushOne(Resource.FAVOURITES));assertTrue(db.outbox(owned).contains(newer));assertEquals("Newer",db.library(owned,"favorites").single().title)
                assertEquals(0L,e.cursor(Resource.FAVOURITES));assertTrue(e.bootstrap(4));assertEquals(7L,e.cursor(Resource.FAVOURITES))
                ReviewedResourceSource.review(db,owned,newer.id).prepare(e,Resource.FAVOURITES,ApprovedResourceIntent(uuid(),newer.record.revision,"tido:1","track",false,ExactJson.obj("title" to JsonValue.Str("Newer")),newer.id),true)
                assertEquals(2,e.retained(Resource.FAVOURITES).size);assertEquals(2,db.outbox(owned).size)
            }
            db.close()
        }finally{c.dispose()}
    }
    @Test fun sourceLeaseHoldsCurrentBRevisionThroughUnchangedVaultWaitAndNativeCommit() {
        val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
        val blob=PrivateAtomicBlob(java.io.File(c.noBackupFilesDir,"evidence-vault"))
        val vault=AtomicCredentialVault(blob,object:CredentialCipher {
            override fun seal(plaintext:ByteArray):ByteArray=throw AssertionError("No credentials in source fixture")
            override fun open(ciphertext:ByteArray):ByteArray=throw AssertionError("No credentials in source fixture")
        })
        val pool=java.util.concurrent.Executors.newFixedThreadPool(3)
        val checked=java.util.concurrent.CountDownLatch(1);val resume=java.util.concurrent.CountDownLatch(1)
        val held=java.util.concurrent.CountDownLatch(1);val release=java.util.concurrent.CountDownLatch(1)
        val editing=java.util.concurrent.CountDownLatch(1);val order=java.util.Collections.synchronizedList(mutableListOf<String>())
        try {
            val db=LocalMusicDatabase(c);val scope=db.partition(p)
            db.saveLibrary(scope,"favorites",listOf(Row("track","native:1","Reviewed")))
            val original=db.outbox(scope).single();val source=ReviewedResourceSource.review(db,scope,original.id)
            // A second actual helper/owner, not a test-only map.
            val writerDb=LocalMusicDatabase(c)
            // Synthetic enabled header only: final fencing never decrypts or transmits credentials.
            val header=ExactJson.obj("version" to JsonValue.Num("1"),"revision" to JsonValue.Num("1"),"enabled" to JsonValue.Bool(true),
                "owners" to JsonValue.Arr(listOf(ExactJson.obj("origin" to JsonValue.Str(p.origin.value),"deployment" to JsonValue.Str(p.deployment),"account" to JsonValue.Str(p.account),"generation" to JsonValue.Str(p.generation)))),
                "cooldowns" to ExactJson.obj(),"last_operation" to JsonValue.Null,"sealed" to JsonValue.Str("AA=="))
            blob.locked{blob.replace(ExactJson.encode(header).toByteArray())}
            var armed=false;var commits=0
            val access=object:ResourceAccess by Access(p) {
                override fun commit(afterWait:()->Unit,block:()->Unit) {
                    afterWait()
                    // First commit checks bootstrap; second is the actual prepare transaction.
                    val pause=armed && ++commits==2
                    if(pause){checked.countDown();check(resume.await(10,java.util.concurrent.TimeUnit.SECONDS))}
                    vault.withRevision(1){block();if(pause)order.add("C commit")}
                }
            }
            val intent=ApprovedResourceIntent(uuid(),original.record.revision,"tido:1","track",false,ExactJson.obj("title" to JsonValue.Str("Reviewed")),original.id)
            SQLiteResourceStorage(c).use{store->
                val engine=ResourceEngine(access,store,caps);engine.bootstrap(4);armed=true
                val prepared=pool.submit{source.prepare(engine,Resource.FAVOURITES,intent,true)}
                assertTrue(checked.await(10,java.util.concurrent.TimeUnit.SECONDS))
                val holder=pool.submit{vault.withRevision(1){held.countDown();check(release.await(10,java.util.concurrent.TimeUnit.SECONDS))}}
                assertTrue(held.await(10,java.util.concurrent.TimeUnit.SECONDS));resume.countDown()
                val edit=pool.submit{editing.countDown();writerDb.saveLibrary(scope,"favorites",listOf(Row("track","native:2","Newer")));order.add("B commit")}
                assertTrue(editing.await(10,java.util.concurrent.TimeUnit.SECONDS))
                try{edit.get(150,java.util.concurrent.TimeUnit.MILLISECONDS);fail("B edit crossed source lease")}catch(_:java.util.concurrent.TimeoutException){}
                assertFalse(prepared.isDone)
                release.countDown();holder.get(10,java.util.concurrent.TimeUnit.SECONDS);prepared.get(10,java.util.concurrent.TimeUnit.SECONDS);edit.get(10,java.util.concurrent.TimeUnit.SECONDS)
                assertEquals(listOf("C commit","B commit"),order.toList());assertEquals(1L,vault.header().revision)
                val retained=engine.retained(Resource.FAVOURITES).map{ExactJson.encode(it)}
                try{source.prepare(engine,Resource.FAVOURITES,intent,true);fail()}catch(_:ProtocolFailure){}
                assertEquals(retained,engine.retained(Resource.FAVOURITES).map{ExactJson.encode(it)})
            }
            writerDb.close();db.close()
            val reopened=LocalMusicDatabase(c)
            assertEquals(listOf("Reviewed","Newer"),reopened.outbox(scope).map{Row.storageSaved(reopened.outboxEntries(scope,it.id).single().payload).title})
            assertEquals(original,reopened.outbox(scope).first());assertEquals("Newer",reopened.library(scope,"favorites").single().title)
            SQLiteResourceStorage(c).use{store->
                val retained=ResourceEngine(Access(p),store,caps).retained(Resource.FAVOURITES).single() as JsonValue.Obj
                assertEquals(original.id,((retained.fields.getValue("intent") as JsonValue.Obj).fields.getValue("source_operation") as JsonValue.Str).value)
                assertEquals("ready",(retained.fields.getValue("state") as JsonValue.Str).value)
            }
            reopened.close()
        }finally{
            release.countDown();resume.countDown();pool.shutdownNow()
            c.dispose()
        }
    }
    @Test fun sourceLeaseExcludesIndependentSQLiteWriterAndRejectsReentrantLocalEdits() {
        val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
        val pool=java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val db=LocalMusicDatabase(c);val scope=db.partition(p);db.saveLibrary(scope,"favorites",listOf(Row("track","native:1","Reviewed")))
            val op=db.outbox(scope).single();val entered=java.util.concurrent.CountDownLatch(1)
            var external:java.util.concurrent.Future<*>?=null
            db.withReviewedSource(scope,op.id){_,_,_->
                try{db.saveLibrary(scope,"favorites",emptyList());fail()}catch(_:UserError){}
                external=pool.submit {
                    android.database.sqlite.SQLiteDatabase.openDatabase(LocalMusicDatabase.file(c).path,null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use{sql->
                        entered.countDown();sql.beginTransaction()
                        try{sql.execSQL("INSERT INTO meta VALUES('synthetic-independent-writer','committed')");sql.setTransactionSuccessful()}finally{sql.endTransaction()}
                    }
                }
                assertTrue(entered.await(10,java.util.concurrent.TimeUnit.SECONDS))
                try{external!!.get(150,java.util.concurrent.TimeUnit.MILLISECONDS);fail("Independent SQLite writer crossed B lease")}catch(_:java.util.concurrent.TimeoutException){}
            }
            external!!.get(10,java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(listOf(op),db.outbox(scope));assertEquals("Reviewed",db.library(scope,"favorites").single().title);db.close()
        }finally{pool.shutdownNow();c.dispose()}
    }

}
