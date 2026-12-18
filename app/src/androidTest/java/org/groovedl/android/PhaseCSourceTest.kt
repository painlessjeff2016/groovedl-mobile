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
}
