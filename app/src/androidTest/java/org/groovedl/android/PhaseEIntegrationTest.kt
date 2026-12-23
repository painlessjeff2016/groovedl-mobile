package org.groovedl.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.groovedl.server.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class PhaseEIntegrationTest {
    @Test fun test01AuthenticationTlsEpochsAndIndependentOrigins() {
        val f=PhaseEFixture()
        f.client("auth-a").use{a->f.client("auth-b",a.user,false).use{b->
            assertEquals(a.partition,b.partition);assertNotEquals(a.manager.state.identity!!.device,b.manager.state.identity!!.device)
            assertTrue(a.manager.devices().any{it.id==b.manager.state.identity!!.device});assertFalse(a.manager.liveSynchronizationAllowed)
            assertTrue(fails{a.manager.resourceAccess()} is LiveSynchronizationDisabled);assertFalse(a.caps.mobileReady)
            val pool=Executors.newSingleThreadExecutor();val barrier=f.barrier("/api/v1/me","hold")
            try {
                val delayed=pool.submit<Throwable?>{try{a.manager.verifySession();null}catch(e:Throwable){e}}
                f.waitBarrier(barrier);assertTrue(a.manager.logout(false).localComplete);f.release(barrier)
                assertTrue(delayed.get(15,TimeUnit.SECONDS) is StaleSession);assertNull(a.manager.state.identity)
            }finally{f.release(barrier);pool.shutdownNow()}
            b.manager.revokeDevice(b.manager.state.identity!!.device)
            assertTrue(fails{b.manager.verifySession()} is ServerFailure);assertNull(b.manager.state.identity)
            a.manager.login(f.origin,a.partition.deployment,true,LoginInput(a.user,f.password,"new explicit activation"))
            assertTrue(a.manager.revokeOtherDevices()>=1);assertTrue(a.manager.clearInactiveDevices()>=1)
            assertTrue(a.manager.logout(true).remoteRevocationConfirmed)
            assertTrue(fails{a.manager.activateStored(f.origin,a.partition.deployment,true)} is ExplicitActivationRequired)
            a.manager.login(f.origin,a.partition.deployment,true,LoginInput(a.user,f.password,"expiry fixture"))
            val activeDevice=a.manager.state.identity!!.device
            f.command("expire",JSONObject().put("device",activeDevice).put("until",Long.MAX_VALUE));assertEquals(Long.MAX_VALUE,a.manager.devices().single{it.id==activeDevice}.expiresAtSeconds)
            f.command("expire",JSONObject().put("device",activeDevice))
            assertTrue(fails{a.manager.verifySession()} is ServerFailure);assertNull(a.manager.state.identity)
        }}
        val legacy=f.command("opaque-user")
        val c=f.context("opaque");val manager=ServerSessionManager(AndroidServerStorage(c).vault,f.transport)
        manager.login(f.origin,manager.discover(f.origin).dataset.deployment,true,LoginInput(legacy.getString("username"),legacy.getString("password"),"opaque"))
        assertEquals("opaque-existing-account",manager.verifySession().user)
        var otherUser="";var otherPartition:PartitionKey?=null
        f.client("independent-origin",target=f.other).use{other->assertNotEquals(manager.state.identity!!.partition.deployment,other.partition.deployment);otherUser=other.user;otherPartition=other.partition}
        val attempt=ServerSessionManager(AndroidServerStorage(f.context("login-attempt-fence")).vault,f.transport);val hold=f.barrier("/api/v1/login","hold");val pool=Executors.newSingleThreadExecutor()
        try {
            val stale=pool.submit<Throwable?>{try{attempt.login(f.origin,manager.state.identity!!.partition.deployment,true,LoginInput(legacy.getString("username"),legacy.getString("password"),"old attempt"));null}catch(e:Throwable){e}}
            f.waitBarrier(hold);attempt.login(f.other,otherPartition!!.deployment,true,LoginInput(otherUser,f.password,"new origin"));f.release(hold)
            assertTrue(stale.get(15,TimeUnit.SECONDS) is StaleSession);assertEquals(otherPartition,attempt.state.identity!!.partition)
        }finally{f.release(hold);pool.shutdownNow()}
        f.client("redirect").use{redirect->
            f.command("fault",JSONObject().put("path","/api/v1/me").put("action","redirect").put("before",true).put("location",f.other.value+"/api/v1/me"))
            assertTrue(fails{redirect.manager.verifySession()} is ProtocolFailure)
        }
        f.barrier("/api/v1/dataset","malformed",true);assertTrue(fails{attempt.discover(f.origin)} is ProtocolFailure)
        assertTrue(fails{manager.activateStored(f.other,manager.discover(f.other).dataset.deployment,true)} is DatasetChanged)
        assertTrue(fails{HttpsServerTransport().execute(ServerRequest(f.origin,"GET","/api/v1/dataset",emptyMap(),null))} is TransportFailure)
        assertTrue(runCatching{f.raw("GET","/api/v1/dataset",target=ServerOrigin.parse("https://127.0.0.1:18443"))}.isFailure)
        val temp=ServerSessionManager(AndroidServerStorage(f.context("no-replay")).vault,f.transport)
        f.barrier("/api/v1/login","503",true)
        assertTrue(runCatching{temp.login(f.origin,temp.discover(f.origin).dataset.deployment,true,LoginInput("NoReplay",f.password,"test"))}.isFailure)
        val inventory=f.command("stats").getJSONArray("inventory")
        assertEquals(1,(0 until inventory.length()).map{inventory.getJSONObject(it)}.filter{it.getString("path")=="/api/v1/login"&&it.getString("source")=="injected-503"}.sumOf{it.getInt("count")})
    }
    @Test fun test02OwnedMigrationLargeCollectionsAndRealSixJournalExchange() {
        val f=PhaseEFixture();f.client("large-a").use{a->f.client("large-b",a.user,false).use{b->f.client("large-foreign").use{foreign->
            val rows=List(530){Row("track","native:$it","Unicode é 日本語 $it",opaque="{\"exact\":9007199254740993,\"literal\":{\"\\u0024serde_json::private::Number\":\"9223372036854775807\"}}")}
            val oversized=Row("track","oversized","Retained",opaque="{\"long\":\"${"é".repeat(270000)}\"}")
            a.context.getSharedPreferences("library",0).edit().putString("favorites",org.json.JSONArray().apply{(rows+oversized).forEach{put(it.json())}}.toString())
                .putString("listening_history","[{\"track\":${rows[0].storageJson()},\"at\":1,\"heardMs\":0}]").commit()
            val playlist=SavedPlaylist(uuid(),"Ten thousand repeated occurrences",1000,List(10000){rows[0]})
            val file=File(a.context.filesDir,"saved-playlists/${playlist.id}.json").apply{parentFile!!.mkdirs();writeText(playlist.json().toString())};val original=file.readBytes()
            val db=LocalMusicDatabase(a.context);val scope=db.partition(a.partition)
            assertEquals(530,db.library(LocalMusicDatabase.UNOWNED,"favorites").size);assertTrue(db.recovery().isNotEmpty());assertTrue(db.records(LocalMusicDatabase.UNOWNED,"history").isEmpty())
            assertTrue(fails{db.adopt("library","favorites",scope,false,1)} is UserError)
            db.adopt("library","favorites",scope,true,1);db.adopt("playlist",playlist.id,scope,true,1)
            val snapshots=db.outbox(scope);assertEquals(2,snapshots.size);a.bootstrap()
            val sourceOp=snapshots.single{it.record.collection=="library"};val source=ReviewedResourceSource.review(db,scope,sourceOp.id)
            for((i,row) in rows.withIndex())source.prepare(a.engine,Resource.FAVOURITES,ApprovedResourceIntent(uuid(),sourceOp.record.revision,"tido:$i","track",false,obj("title" to txt(row.title),"exact" to JsonValue.Num("9007199254740993"),"literal" to obj("\u0024serde_json::private::Number" to txt("9223372036854775807"))),sourceOp.id),true)
            var pushes=0
            while(a.engine.pushOne(Resource.FAVOURITES)!=PushProgress.EMPTY){pushes++;assertTrue(a.engine.bootstrap(100))};assertEquals(6,pushes)
            val op=snapshots.single{it.record.collection=="playlist"};val occurrences=db.outboxEntries(scope,op.id)
            val metadata=obj("name" to txt(playlist.title),"tracks" to JsonValue.Arr(occurrences.map{obj("id" to txt(it.id),"title" to txt("Repeated é"),"track" to txt("tido:native:0"))}))
            ReviewedResourceSource.review(db,scope,op.id).prepare(a.engine,Resource.LIBRARY,ApprovedResourceIntent(uuid(),op.record.revision,playlist.id,"playlist",false,metadata,op.id),true)
            assertEquals(0L,a.engine.cursor(Resource.LIBRARY));assertEquals(PushProgress.ACKNOWLEDGED,a.engine.pushOne(Resource.LIBRARY));assertEquals(0L,a.engine.cursor(Resource.LIBRARY));a.bootstrap()
            for(i in 0..2){val id="AAAAAAAAAA$i";a.engine.prepare(Resource.SONGS,ApprovedResourceIntent(uuid(),1,"youtube:$id","track",false,obj("youtube_id" to txt(id),"title" to txt("Song $i"))),eOwner)}
            assertEquals(PushProgress.ACKNOWLEDGED,a.engine.pushOne(Resource.SONGS));a.bootstrap();b.bootstrap();foreign.bootstrap()
            assertEquals(530L,ResourceAdapter(Resource.FAVOURITES,b.access,b.caps).list(0).count)
            val remote=b.engine.view(Resource.LIBRARY,playlist.id).remote!!;assertEquals(10000,(remote.metadata.fields().getValue("tracks") as JsonValue.Arr).items.size)
            assertEquals(occurrences.map{it.id},(remote.metadata.fields().getValue("tracks") as JsonValue.Arr).items.map{it.fields().getValue("id").str()})
            assertNull(foreign.engine.view(Resource.LIBRARY,playlist.id).remote);assertEquals(0L,ResourceAdapter(Resource.FAVOURITES,foreign.access,foreign.caps).list(0).count)
            // Race an actual whole-record playlist edit without changing occurrence identity/order.
            val local=db.get(scope,"playlist",playlist.id)!!
            db.replace(scope,"playlist",playlist.id,jsonEncode(jsonObject(local.payload)+( "title" to txt("Local rename"))),occurrences,local.revision)
            val renamed=db.outbox(scope).last();ReviewedResourceSource.review(db,scope,renamed.id).prepare(a.engine,Resource.LIBRARY,ApprovedResourceIntent(uuid(),renamed.record.revision,playlist.id,"playlist",false,JsonValue.Obj(metadata.fields()+("name" to txt("Local rename"))),renamed.id),true)
            b.engine.prepare(Resource.LIBRARY,ApprovedResourceIntent(uuid(),1,playlist.id,"playlist",false,JsonValue.Obj(remote.metadata.fields()+("name" to txt("Other rename")))),eOwner)
            a.engine.pushOne(Resource.LIBRARY);b.engine.pushOne(Resource.LIBRARY);b.bootstrap()
            assertEquals("conflict",b.engine.retained(Resource.LIBRARY).single().fields().getValue("state").str())
            assertEquals(occurrences.map{it.id},(b.engine.view(Resource.LIBRARY,playlist.id).remote!!.metadata.fields().getValue("tracks") as JsonValue.Arr).items.map{it.fields().getValue("id").str()})
            assertArrayEquals(original,file.readBytes());assertEquals(snapshots+renamed,db.outbox(scope));db.close()
        }}}
    }
    @Test fun test03CasLostResponseAndResponseBudgetRollback() {
        val f=PhaseEFixture();f.client("cas-a").use{a->f.client("cas-b",a.user,false).use{b->
            a.bootstrap();b.bootstrap()
            fun edit(client:PhaseEFixture.Client,title:String,key:String="shared")=client.engine.prepare(Resource.FAVOURITES,ApprovedResourceIntent(uuid(),1,key,"track",false,obj("title" to txt(title))),eOwner)
            edit(a,"First");assertEquals(PushProgress.ACKNOWLEDGED,a.engine.pushOne(Resource.FAVOURITES));a.bootstrap();b.bootstrap()
            edit(a,"Left");edit(b,"Right");assertEquals(PushProgress.ACKNOWLEDGED,a.engine.pushOne(Resource.FAVOURITES));assertEquals(PushProgress.ACKNOWLEDGED,b.engine.pushOne(Resource.FAVOURITES))
            val conflict=b.engine.retained(Resource.FAVOURITES).single().fields();assertEquals("conflict",conflict.getValue("state").str());b.bootstrap()
            val remote=b.engine.view(Resource.FAVOURITES,"shared").remote!!
            val previous=conflict.getValue("intent").fields().getValue("operation").str()
            b.engine.reconcile(Resource.FAVOURITES,previous,ApprovedResourceIntent(uuid(),2,"shared","track",false,obj("title" to txt("Reviewed"))),remote.json(),true,eOwner)
            assertEquals(PushProgress.ACKNOWLEDGED,b.engine.pushOne(Resource.FAVOURITES));b.bootstrap();a.bootstrap()
            edit(a,"Lost","lost");val frozen=a.engine.retained(Resource.FAVOURITES).single{it.fields().getValue("mutation").fields().getValue("key").str()=="lost"}.fields().getValue("mutation")
            f.barrier("/api/v1/favourites/sync","drop");assertEquals(PushProgress.RETRY_LATER,a.engine.pushOne(Resource.FAVOURITES));a.clock+=1000
            assertEquals(PushProgress.ACKNOWLEDGED,a.engine.pushOne(Resource.FAVOURITES));a.bootstrap();b.bootstrap();assertNotNull(b.engine.view(Resource.FAVOURITES,"lost").remote)
            assertTrue(a.engine.retained(Resource.FAVOURITES).any{ExactJson.encode(it.fields().getValue("mutation"))==ExactJson.encode(frozen)})
            edit(a,"Lost before intervening edit","intermediate");f.barrier("/api/v1/favourites/sync","drop");assertEquals(PushProgress.RETRY_LATER,a.engine.pushOne(Resource.FAVOURITES));b.bootstrap()
            b.engine.prepare(Resource.FAVOURITES,ApprovedResourceIntent(uuid(),1,"intermediate","track",false,obj("title" to txt("Intervening remote edit"))),eOwner);b.engine.pushOne(Resource.FAVOURITES);b.bootstrap();a.clock+=1000
            a.engine.pushOne(Resource.FAVOURITES);a.bootstrap();assertEquals("Intervening remote edit",a.engine.view(Resource.FAVOURITES,"intermediate").remote!!.metadata.fields().getValue("title").str());assertEquals("conflict",a.engine.retained(Resource.FAVOURITES).single{it.fields().getValue("mutation").fields().getValue("key").str()=="intermediate"}.fields().getValue("state").str())
            for(i in 0..3)a.engine.prepare(Resource.LIBRARY,ApprovedResourceIntent(uuid(),1,if(i<3)"budget:$i"else"budget:valid","playlist",false,obj("name" to txt("Small"),"tracks" to JsonValue.Arr(emptyList()))),eOwner)
            f.command("large-conflicts",JSONObject().put("user",a.partition.account));val before=f.command("digest").getString("digest")
            assertEquals(PushProgress.SPLIT,a.engine.pushOne(Resource.LIBRARY));assertEquals(before,f.command("digest").getString("digest"))
            assertFalse(f.command("exists",JSONObject().put("resource","library").put("key","budget:valid").put("user",a.partition.account)).getBoolean("exists"))
            assertEquals(PushProgress.ACKNOWLEDGED,a.engine.pushOne(Resource.LIBRARY));a.bootstrap();assertEquals(PushProgress.ACKNOWLEDGED,a.engine.pushOne(Resource.LIBRARY));a.bootstrap()
            val outcomes=a.engine.retained(Resource.LIBRARY).map{it.fields()};assertEquals(3,outcomes.count{it.getValue("state").str()=="conflict"});assertEquals(1,outcomes.count{it.getValue("state").str()=="acked"})
            assertTrue(f.command("exists",JSONObject().put("resource","library").put("key","budget:valid").put("user",a.partition.account)).getBoolean("exists"))
        }}
    }
    @Test fun test04MappingAndImmutableQualifiedHistoryAgainstRust() {
        val f=PhaseEFixture();f.client("identity-a").use{a->f.client("identity-b",a.user,false).use{b->
            a.bootstrap();b.bootstrap();val source=MediaRef("youtube","track","AAAAAAAAAAA");val target=MediaRef("tido","track","radio:Case:opaque")
            val sessions=SessionStore(a.context);sessions.replace(Profile("PROVIDER_E_SENTINEL","https://example.test/addon","LOSSLESS",JSONObject()))
            val catalogue=IsolatedTidoCatalogue(sessions){listOf(Row("track",target.id,"Title","Artist"))}
            val w=MappingCandidateWorkflow(a.mappings,catalogue);val imported=ImportedRecording(source,"Title",listOf("Artist"),true,provenance="Synthetic structured credits")
            val review=w.begin(imported);val found=w.search(review,"Title Artist");w.use(review,found.single(),true)
            val pending=a.mappings.pending(source)!!;f.barrier("/api/v1/media/mappings/set","drop")
            assertTrue(fails{a.mappings.pushOne(source,catalogue.epoch,w.pendingOwner(catalogue.epoch))} is TransportFailure)
            val freshAdapter=IsolatedTidoCatalogue(sessions){listOf(Row("track",target.id,"Title","Artist"))};val fresh=MappingCandidateWorkflow(a.mappings,freshAdapter)
            val again=fresh.begin(imported);fresh.archivePending(again,true);a.mappings.pullPage()
            val reviewed=fresh.begin(imported);fresh.use(reviewed,fresh.search(reviewed,"Title Artist").single(),true)
            a.mappings.pushOne(source,freshAdapter.epoch,fresh.pendingOwner(freshAdapter.epoch));a.mappings.pullPage();b.mappings.pullPage()
            assertEquals(target,b.mappings.lookup(listOf(source)).single()!!.target)
            val other=MediaRef("youtube","track","BBBBBBBBBBB")
            a.mappings.prepare(MappingIntent(other,target,0),freshAdapter.epoch,fresh.pendingOwner(freshAdapter.epoch),true);a.mappings.pushOne(other,freshAdapter.epoch,fresh.pendingOwner(freshAdapter.epoch));a.mappings.pullPage()
            assertEquals(2,a.mappings.lookup(listOf(source,other)).size)
            val remove=fresh.begin(imported);fresh.unmap(remove,true);a.mappings.pushOne(source,freshAdapter.epoch,fresh.pendingOwner(freshAdapter.epoch));a.mappings.pullPage();assertNull(a.mappings.current(source)!!.target)
            val stale=fresh.begin(imported);sessions.replace(Profile("DIFFERENT_PROVIDER_E_SENTINEL","https://example.test/addon","LOW",JSONObject()))
            assertTrue(fails{fresh.search(stale,"Title Artist")} is ProtocolFailure)
            val db=LocalMusicDatabase(a.context);val scope=db.partition(a.partition);val now=System.currentTimeMillis();val id=uuid();val row=Row("track",target.id,"Original heard recording")
            db.recordHistory(scope,id,row,now,30000,null);val record=db.get(scope,"history",id)!!
            IsolatedHistorySource(db,scope).prepare(a.history,id,record.revision,target,true)
            val repeat=ListeningEvent.measured(uuid(),db.installationId(),target,now+1,30000,null);a.history.enqueue(repeat,eOwner)
            val future=ListeningEvent.measured(uuid(),db.installationId(),target,now+172800000,30000,null);a.history.enqueue(future,eOwner)
            a.history.pushOne();a.history.pullPage();b.history.pullPage();assertEquals(2,b.history.events().size);assertNull(b.history.events().single{it.id==id}.duration)
            assertEquals("invalid",a.history.pending(future.id)!!.fields().getValue("state").str())
            val original=a.history.events().single{it.id==id}
            val beforeReplay=f.command("digest").getString("digest")
            for((event,status) in listOf(original to "unchanged",ListeningEvent.measured(id,db.installationId(),target,now,30001,null) to "conflict")) {
                val response=a.access.exchangeD(PhaseDRoute.HISTORY_APPEND,null,ExactJson.encode(obj("events" to JsonValue.Arr(listOf(event.json())))).toByteArray());assertEquals(200,response.status)
                assertEquals(status,((ExactJson.parse(response.body).fields().getValue("results") as JsonValue.Arr).items.single()).fields().getValue("status").str())
            }
            assertEquals(beforeReplay,f.command("digest").getString("digest"));assertTrue(fails{a.history.enqueue(ListeningEvent.measured(id,db.installationId(),target,now+2,30000,null),eOwner)} is ProtocolFailure)
            a.history.delete(id,true);a.history.delete(uuid(),true);a.history.pushOne(true);a.history.pullPage();b.history.pullPage();assertEquals(listOf(repeat.id),b.history.events().map{it.id})
            // New client starts at zero and observes scrubbed earlier history without resurrection.
            f.client("identity-c",a.user,false).use{c->c.bootstrap();assertEquals(listOf(repeat.id),c.history.events().map{it.id})}
            val legacyContext=f.context("qualified-legacy-http")
            legacyContext.getSharedPreferences("library",0).edit().putString("listening_history",org.json.JSONArray().put(JSONObject().put("track",row.json()).put("at",now).put("heardMs",1500)).toString()).commit()
            val legacyDb=LocalMusicDatabase(legacyContext);legacyDb.partition(a.partition);val legacyRecord=legacyDb.records(LocalMusicDatabase.UNOWNED,"history").single()
            IsolatedHistorySource(legacyDb,LocalMusicDatabase.UNOWNED).prepare(a.history,legacyRecord.id,legacyRecord.revision,target,true);a.history.pushOne();a.history.pullPage();b.history.pullPage()
            assertEquals("legacy_qualified",b.history.events().single{it.id==legacyRecord.id}.provenance);assertNull(b.history.events().single{it.id==legacyRecord.id}.duration);legacyDb.close()
            val v1=JSONObject(ExactJson.encode(original.json())).put("event_id",uuid()).put("qualification_version",1).put("duration_ms",60000).apply{remove("provenance")}
            f.command("history-v1",JSONObject().put("user",a.partition.account).put("event",v1));b.history.pullPage();assertTrue(b.history.events().any{it.version==1L})
            assertTrue(db.get(scope,"history",id)!=null);assertEquals(1,db.outbox(scope).size)
            assertEquals(1,HistoryTaste.project(listOf(repeat,repeat),mapOf(target to Recording(target,"Title",listOf("Artist")))).size)
            eqJson(pending.fields().getValue("request"),obj("source" to source.json(),"target" to target.json(),"base_revision" to num(0)))
            db.close();sessions.clear()
        }}
    }
    @Test fun test05TasteDeletionConversionQuarantineSanitizeAndScopedExport() {
        val f=PhaseEFixture();f.client("taste-a").use{a->f.client("taste-b",a.user,false).use{b->
            a.bootstrap();b.bootstrap();SQLitePortableDrafts(a.context,a.access).use{drafts->SQLitePortableDrafts(b.context,b.access).use{otherDrafts->
                val editor=PortableTasteEditor(a.engine,drafts);val other=PortableTasteEditor(b.engine,otherDrafts)
                val profile=TasteAuthoring.profile("Original",emptyList(),emptyList());val create=editor.reviewNew("profile:one","profile",profile);editor.prepare(create.id,create.revision,true)
                a.engine.pushOne(Resource.PROFILES);a.bootstrap();b.bootstrap()
                a.engine.prepare(Resource.PROFILES,ApprovedResourceIntent(uuid(),1,"active","selection",false,JsonValue.Obj(TasteEvaluation.selection(null,"profile:one").fields()+("opaque" to obj("number" to JsonValue.Num("9007199254740993"))))),eOwner);a.engine.pushOne(Resource.PROFILES);a.bootstrap();b.bootstrap()
                val base=a.engine.view(Resource.PROFILES,"profile:one").remote!!
                val left=editor.reviewEdit(base,mapOf("name" to FieldEdit.Set(txt("Left"))));val right=other.reviewEdit(base,mapOf("notes" to FieldEdit.Set(txt("Remote notes"))))
                editor.prepare(left.id,left.revision,true);other.prepare(right.id,right.revision,true);b.engine.pushOne(Resource.PROFILES);a.engine.pushOne(Resource.PROFILES);a.bootstrap()
                val merged=editor.reviewReconciliation(left.id,a.engine.view(Resource.PROFILES,base.key).remote!!,true);editor.prepare(merged.id,merged.revision,true);a.engine.pushOne(Resource.PROFILES);a.bootstrap();b.bootstrap()
                val current=a.engine.view(Resource.PROFILES,base.key).remote!!;val deletion=editor.reviewDeletion(current,true);editor.prepare(deletion.id,deletion.revision,true)
                val changed=other.reviewEdit(b.engine.view(Resource.PROFILES,base.key).remote!!,mapOf("name" to FieldEdit.Set(txt("Changed before delete"))));other.prepare(changed.id,changed.revision,true);b.engine.pushOne(Resource.PROFILES);a.engine.pushOne(Resource.PROFILES);a.bootstrap()
                assertTrue(fails{editor.reviewReconciliation(deletion.id,a.engine.view(Resource.PROFILES,base.key).remote!!,true)} is ProtocolFailure)
                val deleteAgain=editor.reviewDeletionConflict(deletion.id,a.engine.view(Resource.PROFILES,base.key).remote!!,true);editor.prepare(deleteAgain.id,deleteAgain.revision,true);a.engine.pushOne(Resource.PROFILES);a.bootstrap();b.bootstrap()
                assertTrue(a.engine.view(Resource.PROFILES,base.key).remote!!.deleted);assertSame(JsonValue.Null,a.engine.view(Resource.PROFILES,"active").remote!!.metadata.fields().getValue("profile_key"));eqJson(obj("number" to JsonValue.Num("9007199254740993")),a.engine.view(Resource.PROFILES,"active").remote!!.metadata.fields().getValue("opaque"))
                f.command("opaque-profile",JSONObject().put("user",a.partition.account));a.bootstrap();b.bootstrap()
                val opaque=a.engine.view(Resource.PROFILES,"opaque-profile").remote!!;val opaqueDraft=editor.reviewEdit(opaque,mapOf("notes" to FieldEdit.Set(txt("Keep unknown rules"))));editor.prepare(opaqueDraft.id,opaqueDraft.revision,true);a.engine.pushOne(Resource.PROFILES);a.bootstrap()
                eqJson(opaque.metadata.fields().getValue("artist_rules"),a.engine.view(Resource.PROFILES,"opaque-profile").remote!!.metadata.fields().getValue("artist_rules"))
                assertTrue(fails{editor.reviewEdit(a.engine.view(Resource.PROFILES,"future-profile").remote!!,mapOf("name" to FieldEdit.Set(txt("Blocked"))))} is ProtocolFailure)
                val overlapCreate=editor.reviewNew("profile:overlap","profile",profile);editor.prepare(overlapCreate.id,overlapCreate.revision,true);a.engine.pushOne(Resource.PROFILES);a.bootstrap();b.bootstrap()
                val overlapBase=a.engine.view(Resource.PROFILES,"profile:overlap").remote!!;val ol=editor.reviewEdit(overlapBase,mapOf("name" to FieldEdit.Set(txt("Local overlap"))));val or=other.reviewEdit(overlapBase,mapOf("name" to FieldEdit.Set(txt("Remote overlap"))))
                editor.prepare(ol.id,ol.revision,true);other.prepare(or.id,or.revision,true);b.engine.pushOne(Resource.PROFILES);a.engine.pushOne(Resource.PROFILES);a.bootstrap()
                assertEquals(setOf("name"),editor.reviewConflict(ol.id,a.engine.view(Resource.PROFILES,"profile:overlap").remote!!).conflicts);assertTrue(fails{editor.reviewReconciliation(ol.id,a.engine.view(Resource.PROFILES,"profile:overlap").remote!!,true)} is ProtocolFailure)
                f.command("legacy",JSONObject().put("user",a.partition.account));a.bootstrap()
                for((resource,key) in listOf(Resource.PROFILES to "legacy-profile",Resource.LIBRARY to "settings")) {
                    val legacy=a.engine.view(resource,key).remote!!;val conversion=editor.reviewConversion(legacy,true);editor.prepare(conversion.id,conversion.revision,true);a.engine.pushOne(resource);a.bootstrap()
                    val converted=a.engine.view(resource,key).remote!!.metadata.fields();assertEquals(num(1),converted.getValue("schema_version"));for((k,v) in legacy.metadata.fields())eqJson(v,converted.getValue(k))
                }
                val prefs=a.engine.view(Resource.LIBRARY,"settings").remote!!;val quality=editor.reviewEdit(prefs,mapOf("quality_intent" to FieldEdit.Set(txt("hires_preferred"))));editor.prepare(quality.id,quality.revision,true);a.engine.pushOne(Resource.LIBRARY);a.bootstrap()
                val plan=PortableQuality.plan(a.engine.view(Resource.LIBRARY,"settings").remote!!.metadata,"LOSSLESS",setOf("HIGH","LOSSLESS"),setOf("HIGH","LOSSLESS"),true);assertEquals(listOf("LOSSLESS","HIGH"),plan.candidates)
                assertFalse(IsolatedQualitySupport(SessionStore(a.context)).automaticResolutionSupported)
                f.command("sensitive",JSONObject().put("user",a.partition.account));a.bootstrap()
                assertTrue(a.engine.view(Resource.FAVOURITES,"bad-track").remote!!.quarantined);assertTrue(a.engine.view(Resource.SONGS,"youtube:AAAAAAAAAAA").remote!!.quarantined)
                for((resource,key) in listOf(Resource.FAVOURITES to "bad-track",Resource.FAVOURITES to "bad-artist",Resource.FAVOURITES to "bad-album",Resource.SONGS to "youtube:AAAAAAAAAAA",Resource.PROFILES to "bad-profile",Resource.PROFILES to "active",Resource.LIBRARY to "bad-playlist",Resource.LIBRARY to "settings"))assertTrue(a.engine.view(resource,key).remote!!.quarantined)
                val marker=a.engine.view(Resource.PROFILES,"bad-profile").remote!!
                val invalid=obj("changes" to JsonValue.Arr(listOf(WireMutation(marker.key,marker.kind,marker.revision,true,obj()).json())))
                val rejected=a.access.exchange(Resource.PROFILES,"/api/v1/profiles/sync","POST",ExactJson.encode(invalid).toByteArray());assertEquals(400,rejected.status);assertTrue(rejected.body.toString(Charsets.UTF_8).contains("invalid_request"));assertFalse(rejected.body.toString(Charsets.UTF_8).contains("SYNTHETIC_PRIVATE_SENTINEL"))
                val privacy=TastePrivacy(a.access,a.resources,a.caps);val staleSanitize=privacy.reviewSanitize(Resource.PROFILES,marker.key)
                f.command("sensitive",JSONObject().put("user",a.partition.account));assertTrue(fails{privacy.sanitize(staleSanitize,true)} is ResourceHttpFailure);assertTrue(fails{privacy.reviewSanitize(Resource.PROFILES,marker.key)} is ProtocolFailure);a.bootstrap()
                val first=privacy.reviewSanitize(Resource.PROFILES,marker.key);f.barrier("/api/v1/taste/sanitize","drop");assertTrue(fails{privacy.sanitize(first,true)} is TransportFailure)
                assertTrue(fails{privacy.sanitize(first,true)} is ProtocolFailure);a.bootstrap();assertFalse(a.engine.view(Resource.PROFILES,marker.key).remote!!.quarantined)
                val settingsMarker=a.engine.view(Resource.LIBRARY,"settings").remote!!;assertTrue(settingsMarker.quarantined);privacy.sanitize(privacy.reviewSanitize(Resource.LIBRARY,"settings"),true);a.bootstrap()
                val db=LocalMusicDatabase(a.context);val scope=db.partition(a.partition);val evidence=CompositeAccountDraftEvidence(LocalPortableDrafts(db,scope,a.partition),drafts)
                var delivered=false;privacy.export(evidence){val text=it.toString(Charsets.UTF_8);assertFalse(text.contains("SYNTHETIC_PRIVATE_SENTINEL"));TastePrivacy.validateExport(ExactJson.parse(it));delivered=true};assertTrue(delivered)
                db.saveLibrary(scope,"favorites",listOf(Row("track","only-local","Local",opaque="{\"nested\":{\"accountToken\":\"LOCAL_ONLY_SENTINEL\"}}")))
                assertTrue(fails{privacy.export(evidence){error("Retained occurrence draft should block export")}} is ProtocolFailure)
                val barrier=f.barrier("/api/v1/export","hold");val pool=Executors.newSingleThreadExecutor()
                try {
                    val delayed=pool.submit<Throwable?>{try{privacy.export(evidence){error("Stale export delivered")};null}catch(e:Throwable){e}}
                    f.waitBarrier(barrier)
                    f.client("taste-foreign").use{foreign->a.manager.login(f.origin,a.partition.deployment,true,LoginInput(foreign.user,f.password,"account switch"));assertEquals(foreign.partition.account,a.manager.verifySession().user)}
                    f.release(barrier);assertTrue(delayed.get(15,TimeUnit.SECONDS) is StaleSession)
                }finally{f.release(barrier);pool.shutdownNow()}
                assertTrue(db.library(scope,"queue").isEmpty());db.close()
            }}
        }}
    }
    @Test fun test06ActualGuardMatrixInt64AndAuthenticationCooldown() {
        val f=PhaseEFixture();f.client("guards").use{a->
            val headers=f.bearerHeaders(a.partition)
            val routes=Resource.entries.flatMap{listOf(Triple("GET","/api/v1/${it.path}",null),Triple("GET","/api/v1/${it.path}/changes?after=0",null),Triple("POST","/api/v1/${it.path}/sync","{\"changes\":[]}"))}+listOf(
                Triple("POST","/api/v1/media/mappings/set","{}"),Triple("POST","/api/v1/media/mappings/lookup","{\"sources\":[]}"),Triple("GET","/api/v1/media/mappings/changes?after=0",null),
                Triple("POST","/api/v1/history/append","{\"events\":[]}"),Triple("POST","/api/v1/history/delete","{\"event_ids\":[]}"),Triple("GET","/api/v1/history/changes?after=0",null),Triple("POST","/api/v1/taste/sanitize","{}"),Triple("GET","/api/v1/export",null))
            val admin=f.command("identity").getString("admin")
            for((method,path,body) in routes) {
                val valid=when {path.endsWith("/mappings/set")->"{\"source\":{\"provider\":\"youtube\",\"kind\":\"track\",\"id\":\"CCCCCCCCCCC\"},\"target\":null,\"base_revision\":0}";path.endsWith("/sanitize")->"{\"resource\":\"profiles\",\"key\":\"absent\",\"base_revision\":1,\"confirmed\":true}";else->body}
                val actual=f.raw(method,path,valid,headers+listOf("X-GrooveDL-Account" to admin));assertEquals(if(path.endsWith("/sanitize"))404 else 200,actual.code)
            }
            val original=f.command("digest").getString("digest")
            for(resource in Resource.entries) {
                val path="/api/v1/"+resource.path;assertEquals(400,f.raw("GET",path+"?after=-1",headers=headers).code);assertEquals(400,f.raw("GET",path+"/changes?after=-1",headers=headers).code)
                assertEquals(422,f.raw("POST",path+"/sync","{}",headers).code);assertEquals(415,f.raw("POST",path+"/sync",null,headers).code)
                assertEquals(413,f.raw("POST",path+"/sync","x".repeat(resource.budget.requestBytes.toInt()+1),headers).code)
                val bad=WireMutation("",if(resource==Resource.PROFILES)"profile"else if(resource==Resource.LIBRARY)"playlist"else"track",0,false,obj("title" to txt("Invalid identity")))
                assertEquals(400,f.raw("POST",path+"/sync",ExactJson.encode(obj("changes" to JsonValue.Arr(listOf(bad.json())))),headers).code)
            }
            for((method,path,body) in routes)for(mode in listOf("missing-auth","wrong-generation","duplicate-generation","missing-deployment","wrong-deployment","missing-generation","duplicate-auth")) {
                val h=when(mode){"missing-auth"->headers.filterNot{it.first=="Authorization"};"wrong-generation"->headers.map{if(it.first=="X-GrooveDL-Generation")it.first to uuid()else it};"duplicate-generation"->headers+headers.single{it.first=="X-GrooveDL-Generation"};"missing-generation"->headers.filterNot{it.first=="X-GrooveDL-Generation"};"wrong-deployment"->headers.map{if(it.first=="X-GrooveDL-Deployment")it.first to uuid()else it};"duplicate-auth"->headers+headers.single{it.first=="Authorization"};else->headers.filterNot{it.first=="X-GrooveDL-Deployment"}}+if(path.contains("/export")||path.contains("/sanitize"))listOf("X-GrooveDL-Account" to admin)else emptyList()
                val response=f.raw(method,path,body,h);assertEquals(if(mode in setOf("missing-auth","duplicate-auth"))401 else 409,response.code);assertEquals(if(mode in setOf("missing-auth","duplicate-auth"))"unauthorized"else"reset_required",response.value!!.fields().getValue("error").fields().getValue("code").str());assertEquals("no-store",response.headers.entries.single{it.key.equals("Cache-Control",true)}.value.single())
            }
            for(path in listOf("/api/v1/export","/api/v1/taste/sanitize"))for(account in listOf(emptyList(),listOf("X-GrooveDL-Account" to "wrong-account"),listOf("X-GrooveDL-Account" to admin,"X-GrooveDL-Account" to admin)))assertEquals(409,f.raw(if(path.endsWith("export"))"GET"else"POST",path,if(path.endsWith("export"))null else"{}",headers+account).code)
            val appCookie="groovedl_session="+headers.single{it.first=="Authorization"}.second.removePrefix("Bearer ")
            assertEquals(401,f.raw("GET","/api/v1/me",headers=listOf("Cookie" to appCookie,"X-GrooveDL-Web" to "1","Sec-Fetch-Site" to "same-origin")).code)
            assertEquals(401,f.raw("GET","/api/v1/me",headers=headers+listOf("Cookie" to appCookie)).code)
            assertEquals(original,f.command("digest").getString("digest"))
            val badAuth=listOf("{}" to 422,"{not-json" to 422,("x".repeat(2*1024*1024+1)) to 413,JSONObject().put("username","!").put("password",f.password).put("device","test").put("invitation","invalid").toString() to 400)
            for((body,expected) in badAuth)assertEquals(expected,f.raw("POST","/api/v1/register",body).code)
            assertEquals(415,f.raw("POST","/api/v1/login",null).code)
            assertEquals(401,f.raw("GET","/api/v1/me",headers=headers+headers.single{it.first=="Authorization"}).code)
            f.command("quota",JSONObject().put("scope","login:user:ratefixture").put("limit",5))
            val storage=AndroidServerStorage(f.context("cooldown"));val m=ServerSessionManager(storage.vault,f.transport)
            val failure=fails{m.login(f.origin,a.partition.deployment,true,LoginInput("RateFixture",f.password,"rate"))};assertTrue(failure is ServerFailure&&failure.status==429&&failure.retrySeconds!!>=300);assertTrue(fails{m.login(f.origin,a.partition.deployment,true,LoginInput("RateFixture",f.password,"rate"))} is CooldownRequired)
            f.client("int64",target=f.other).use{max->
                f.command("int64",JSONObject().put("server",1).put("user",max.partition.account));max.bootstrap();assertEquals(Long.MAX_VALUE,max.engine.cursor(Resource.FAVOURITES));assertEquals(Long.MAX_VALUE,max.engine.view(Resource.FAVOURITES,"max").remote!!.revision)
                f.command("quota",JSONObject().put("server",1).put("scope","register:global").put("limit",20))
                val limited=JSONObject().put("username","RegisterRate").put("password",f.password).put("device","rate").put("invitation","synthetic")
                assertEquals(429,f.raw("POST","/api/v1/register",limited.toString(),target=f.other).code)
                val overflow=max.access.exchange(Resource.FAVOURITES,"/api/v1/favourites/sync","POST","{\"changes\":[{\"key\":\"max\",\"kind\":\"track\",\"base_revision\":9223372036854775808,\"deleted\":false,\"metadata\":{\"title\":\"Boundary\"}}]}".toByteArray());assertEquals(422,overflow.status)
            }
        }
    }
    @Test fun test07ActualBackupRestoreGenerationAndLeasedReconciliation() {
        val f=PhaseEFixture();f.client("restore").use{old->
            old.bootstrap();val db=LocalMusicDatabase(old.context);val oldScope=db.partition(old.partition)
            old.engine.prepare(Resource.FAVOURITES,ApprovedResourceIntent(uuid(),1,"before-backup","track",false,obj("title" to txt("Before"))),eOwner);old.engine.pushOne(Resource.FAVOURITES);old.bootstrap()
            assertEquals(old.partition.generation,f.command("restart").getString("generation"));old.bootstrap()
            f.command("backup")
            old.engine.prepare(Resource.FAVOURITES,ApprovedResourceIntent(uuid(),1,"after-backup","track",false,obj("title" to txt("After"))),eOwner);old.engine.pushOne(Resource.FAVOURITES);old.bootstrap();val reusedRevision=old.engine.view(Resource.FAVOURITES,"after-backup").remote!!.revision
            old.mappings.prepare(MappingIntent(MediaRef("youtube","track","AAAAAAAAAAA"),MediaRef("tido","track","old"),0),"old-provider",eOwner,true);old.history.delete(uuid(),true)
            SQLitePortableDrafts(old.context,old.access).use{it.create(obj("notes" to txt("Old reviewed draft")))}
            val at=System.currentTimeMillis();val eventId=uuid();val row=Row("track","actual","Original");db.recordHistory(oldScope,eventId,row,at,30000,null);IsolatedHistorySource(db,oldScope).prepare(old.history,eventId,1,MediaRef("tido","track","actual"),true)
            val restored=f.command("restore");assertEquals(old.partition.deployment,restored.getString("deployment"));assertNotEquals(old.partition.generation,restored.getString("generation"))
            assertTrue(fails{old.engine.pullPage(Resource.FAVOURITES)} is ResourceReset);assertNull(old.manager.state.identity)
            val manager=ServerSessionManager(AndroidServerStorage(old.context).vault,f.transport);manager.login(f.origin,old.partition.deployment,true,LoginInput(old.user,f.password,"restored"))
            val access=ServerSessionManager::class.java.declaredMethods.single{it.name.startsWith("isolatedResourceAccess")}.apply{isAccessible=true}.invoke(manager) as ResourceAccess
            fun reuseRevision(target:ResourceAccess,key:String) {
                val response=target.exchange(Resource.FAVOURITES,"/api/v1/favourites/sync","POST",ExactJson.encode(obj("changes" to JsonValue.Arr(listOf(WireMutation(key,"track",0,false,obj("title" to txt("Different record reuses old revision"))).json())))).toByteArray())
                assertEquals(200,response.status);assertEquals(reusedRevision,((ExactJson.parse(response.body).fields().getValue("results") as JsonValue.Arr).items.single()).fields().getValue("revision").number())
            }
            reuseRevision(access,"reused-revision-1")
            val intermediate=access.partition;val intermediateScope=db.partition(intermediate)
            SQLiteGenerationEvidence(old.context,access,LocalGenerationSources(db,oldScope,intermediateScope,old.partition,intermediate)).use{local->
                val attempt=GenerationRecovery(old.partition,access,old.resources,old.caps,phaseD=local);attempt.begin(true);assertFalse(attempt.bootstrap(1))
                // This device was created after the backup, so restoring again returns401 before reset_required.
                f.command("restore");val failure=fails{attempt.bootstrap(100)};assertTrue(failure is ServerFailure&&failure.status==401)
                assertEquals("1",old.resources.transaction(intermediate,Resource.LIBRARY,{it()}){it.get("stage-aborted")})
            }
            val resumed=ServerSessionManager(AndroidServerStorage(old.context).vault,f.transport);resumed.login(f.origin,old.partition.deployment,true,LoginInput(old.user,f.password,"new explicit recovery"))
            val currentAccess=ServerSessionManager::class.java.declaredMethods.single{it.name.startsWith("isolatedResourceAccess")}.apply{isAccessible=true}.invoke(resumed) as ResourceAccess
            reuseRevision(currentAccess,"reused-revision-2")
            val freshScope=db.partition(currentAccess.partition);val source=LocalGenerationSources(db,oldScope,freshScope,old.partition,currentAccess.partition)
            SQLiteGenerationEvidence(old.context,currentAccess,source).use{local->
                val recovery=GenerationRecovery(old.partition,currentAccess,old.resources,old.caps,phaseD=local);recovery.begin(true);assertTrue(recovery.bootstrap(100));val review=recovery.review()
                assertTrue(review.differences.any{it.key=="after-backup"});assertTrue(review.differences.any{it.namespace=="phase-d"&&it.key.contains("pending")});assertTrue(ExactJson.encode(review.localEvidence).contains("Old reviewed draft"))
                SQLitePortableDrafts(old.context,currentAccess).use{it.create(obj("notes" to txt("Later explicit draft")))}
                assertTrue(fails{recovery.approve(review,true)} is ProtocolFailure);recovery.approve(recovery.review(),true)
                val current=ResourceEngine(currentAccess,old.resources,old.caps);assertNull(current.view(Resource.FAVOURITES,"after-backup").remote);assertEquals(reusedRevision,current.view(Resource.FAVOURITES,"reused-revision-2").remote!!.revision);assertTrue(current.retained(Resource.FAVOURITES).isEmpty())
                assertNull(MappingEngine(currentAccess,old.resources,old.caps).pending(MediaRef("youtube","track","AAAAAAAAAAA")))
                assertEquals("1",old.resources.transaction(intermediate,Resource.LIBRARY,{it()}){it.get("stage-aborted")})
            };db.close()
        }
    }

    @Test fun test08CommittedResponseCannotCrossVaultDisableOrNativeAckFailure() {
        val f=PhaseEFixture()
        for(mode in listOf("vault","storage")) {
            val name="commit-"+mode;f.client(name).use{a->
                a.bootstrap();var failCommit=false
                val access=object:ResourceAccess by a.access {
                    override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?):ServerResponse {
                        val response=a.access.exchange(resource,path,method,body)
                        if(mode=="storage"&&method=="POST"&&response.status==200)failCommit=true
                        return response
                    }
                }
                SQLiteResourceStorage(a.context){point->if(failCommit&&point=="before-commit")throw android.database.sqlite.SQLiteFullException("Synthetic ack failure")}.use{storage->
                    val e=ResourceEngine(access,storage,a.caps);val intent=ApprovedResourceIntent(uuid(),1,"commit-boundary","track",false,obj("title" to txt("Preserve exact intent")))
                    e.prepare(Resource.FAVOURITES,intent,eOwner);val frozen=e.retained(Resource.FAVOURITES).single().fields().getValue("mutation")
                    if(mode=="vault") {
                        val barrier=f.barrier("/api/v1/favourites/sync","hold");val pool=Executors.newSingleThreadExecutor()
                        try {
                            val request=pool.submit<Throwable?>{try{e.pushOne(Resource.FAVOURITES);null}catch(error:Throwable){error}}
                            f.waitBarrier(barrier);assertTrue(ServerSessionManager(a.storage.vault,f.transport).logout(false).localComplete);f.release(barrier);assertTrue(request.get(15,TimeUnit.SECONDS) is StaleSession)
                        }finally{f.release(barrier);pool.shutdownNow()}
                    }else assertTrue(fails{e.pushOne(Resource.FAVOURITES)} is android.database.sqlite.SQLiteFullException)
                    failCommit=false
                    assertTrue(f.command("exists",JSONObject().put("resource","favourites").put("key","commit-boundary").put("user",a.partition.account)).getBoolean("exists"))
                    f.client(name,a.user,false).use{resumed->
                        val row=resumed.engine.retained(Resource.FAVOURITES).single();assertEquals("sending",row.fields().getValue("state").str());eqJson(frozen,row.fields().getValue("mutation"));assertEquals(0L,resumed.engine.cursor(Resource.FAVOURITES))
                        resumed.engine.recoverInterrupted(Resource.FAVOURITES,true);resumed.engine.pushOne(Resource.FAVOURITES);resumed.bootstrap();assertEquals(1L,ResourceAdapter(Resource.FAVOURITES,resumed.access,resumed.caps).list(0).count)
                    }
                }
            }
        }
    }

}
