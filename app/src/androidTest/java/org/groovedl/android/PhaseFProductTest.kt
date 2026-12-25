package org.groovedl.android

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.groovedl.server.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class PhaseFProductTest {
    private fun captured(m:ServerSessionManager)=ServerSessionManager::class.java.declaredMethods.single{it.name.startsWith("isolatedResourceAccess")}.apply{isAccessible=true}.invoke(m) as ResourceAccess
    private fun controller(a:PhaseEFixture.Client)=ManualFavourites(LocalMusicDatabase(a.context),a.manager,a.resources){captured(a.manager)}
    private fun row(id:String,title:String="Synthetic favourite")=FavouriteProjection.catalogue(Row("track",id,title,"Fixture artist"))
    private fun adopt(c:ManualFavourites,rows:List<Row>){c.optIn(true);c.database.saveLibrary(LocalMusicDatabase.UNOWNED,"favorites",rows);c.adopt(c.reviewOwnership(),true)}
    @Test fun settingsComponentDrivesIdentityOwnershipPreviewDispatcherAndProjection(){
        val f=PhaseEFixture(phaseF=true);val context=f.context("f-ui-flow");val manager=ServerSessionManager(AndroidServerStorage(context).vault,f.transport)
        SQLiteResourceStorage(context).use{storage->
            val sync=ManualFavourites(LocalMusicDatabase(context),manager,storage){captured(manager)}
            sync.database.saveLibrary(LocalMusicDatabase.UNOWNED,"favorites",listOf(row("ui:canonical")))
            val inst=InstrumentationRegistry.getInstrumentation();val app=inst.targetContext.applicationContext as GrooveApplication;val auto=app.updates.automatic;app.updates.automatic=false
            val activity=inst.startActivitySync(Intent(inst.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
            val username="FUI_"+uuid().replace("-","")
            val serverBefore=f.command("digest").getString("digest")
            lateinit var ui:ServerSyncUi
            fun waitFor(test:()->Boolean){val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(25);while(!test()&&System.nanoTime()<end)Thread.sleep(40);assertTrue(test())}
            fun node(text:String)=inst.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text)?.firstOrNull{it.text?.toString()?.equals(text,true)==true}
            fun click(text:String){waitFor{node(text)!=null};var n=node(text)!!;while(!n.isClickable)n=n.parent;assertTrue(n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK));Thread.sleep(80)}
            fun nodes(n:android.view.accessibility.AccessibilityNodeInfo):List<android.view.accessibility.AccessibilityNodeInfo> = listOf(n)+(0 until n.childCount).flatMap{n.getChild(it)?.let{child->nodes(child)}.orEmpty()}
            fun field(hint:String)=inst.uiAutomation.rootInActiveWindow?.let{nodes(it)}?.firstOrNull{it.hintText?.toString()==hint}
            fun fill(hint:String,value:String){waitFor{field(hint)!=null};val n=field(hint)!!;assertTrue(n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT,android.os.Bundle().apply{putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,value)}))}

            try{
                inst.runOnMainSync{ui=ServerSyncUi(activity,sync,app.executor);ui.show()}
                click("Connect to GrooveDL Server");fill("HTTPS server origin",f.origin.value);fill("Server username",username);fill("Independent server password",f.password);fill("Invitation (new account only)",f.command("invite").getString("invitation"))
                click("Discover and review identity");click("Confirm");waitFor{manager.state.identity!=null&&node("Manual favourites: Off")!=null}
                assertTrue(sync.database.outbox(sync.scope()).isEmpty());click("Manual favourites: Off");click("Confirm");waitFor{sync.optedIn()&&node("Manual favourites: On")!=null}
                click("Review local ownership");click("Confirm owned copy");click("Confirm");waitFor{sync.owned().size==1&&node("Refresh inventory and preview")!=null}
                assertEquals(serverBefore,f.command("digest").getString("digest"))
                click("Refresh inventory and preview");waitFor{node("Confirm manual upload")!=null};click("Confirm manual upload");click("Confirm");waitFor{sync.status.startsWith("Dispatch finished")&&!sync.running&&node("Confirm manual upload")==null}
                click("Refresh inventory and preview");waitFor{node("Confirm account projection")!=null};click("Confirm account projection");click("Confirm");waitFor{sync.status.startsWith("Confirmed favourites")&&!sync.running&&node("Confirm account projection")==null}
                assertEquals(1,sync.owned().size);assertEquals(1,ResourceAdapter(Resource.FAVOURITES,captured(manager),manager.discover(f.origin).capabilities).list(0).count.toInt())
                val scope=sync.scope();click("Disconnect and retain data");waitFor{manager.state.identity==null&&node("Connect to GrooveDL Server")!=null}
                f.command("quota",org.json.JSONObject().put("scope","login:user:"+username.lowercase()).put("limit",5))
                click("Connect to GrooveDL Server");fill("HTTPS server origin",f.origin.value);fill("Server username",username);fill("Independent server password",f.password);click("Discover and review identity");click("Confirm")
                waitFor{inst.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Server cooldown")?.isNotEmpty()==true}
                assertNull(manager.state.identity);assertEquals(1,sync.database.library(scope,"favorites").size)
            }finally{inst.runOnMainSync{ui.close();activity.finish()};app.updates.automatic=auto;sync.database.close()}
        }
    }
    @Test fun ownershipDestinationAndQueuedActionCannotFollowAnotherAccount(){
        val f=PhaseEFixture(phaseF=true);f.client("f-ownership-a").use{a->f.client("f-ownership-b").use{b->
            val c=controller(a);c.optIn(true);c.database.saveLibrary(LocalMusicDatabase.UNOWNED,"favorites",listOf(row("bound")))
            val old=c.reviewOwnership();assertNull(old.target)
            a.manager.login(f.origin,b.partition.deployment,true,LoginInput(b.user,f.password,"account changed after review"))
            val scope=c.scope();c.database.syncCheckpoint(scope,null,"{\"consent\":true}")
            assertTrue(c.optedIn());assertTrue(runCatching{c.adopt(old,true)}.isFailure);assertTrue(runCatching{c.copy(old,old.source!!.second.single().id,true)}.isFailure)
            assertTrue(c.owned().isEmpty());assertNull(c.database.snapshot(old.scope,"library","favorites"));assertEquals(1,c.database.library(LocalMusicDatabase.UNOWNED,"favorites").size)
            val ticket=c.operationEpoch();c.stop();var invoked=false
            assertTrue(runCatching{c.runUiAction(ticket){invoked=true;c.preview(true)}}.isFailure);assertFalse(invoked)
            val disconnect=c.disconnectAction();assertTrue(runCatching{c.runUiAction(c.operationEpoch()){invoked=true}}.isFailure);assertFalse(invoked);disconnect();assertNull(a.manager.state.identity)
            c.database.close()
        }}
    }
    @Test fun largeProductCollectionPreservesAll501OccurrencesAndOriginals(){
        val f=PhaseEFixture(phaseF=true);f.client("f-large").use{a->f.client("f-large-observer",a.user,false).use{b->
            val c=controller(a);val d=controller(b);adopt(c,List(501){row("large:$it","Unicode é 日本語 $it")});d.optIn(true)
            val original=c.database.snapshot(LocalMusicDatabase.UNOWNED,"library","favorites")!!
            val preview=c.preview(true);assertEquals(501,preview.plan.uploads);c.dispatch(preview,true);c.project(c.preview(true),true)
            val remote=d.preview(true);assertEquals(501,remote.plan.downloads);d.project(remote,true)
            assertEquals(501,d.owned().size);assertEquals(501,c.owned().size);assertTrue(d.database.outbox(d.scope()).isEmpty());assertEquals(original,c.database.snapshot(LocalMusicDatabase.UNOWNED,"library","favorites"))
            assertTrue(c.preview(true).plan.changes.isEmpty());assertEquals(501L,ResourceAdapter(Resource.FAVOURITES,b.access,b.caps).list(0).count)
            c.database.saveLibrary(c.scope(),"favorites",c.owned()+List(150){row("step:$it","Bounded step $it")})
            val limited=ManualFavourites(LocalMusicDatabase(a.context),a.manager,a.resources,maxBatches=1){captured(a.manager)}
            val first=limited.preview(true);assertEquals(150,first.plan.uploads);limited.dispatch(first,true)
            assertEquals(601L,ResourceAdapter(Resource.FAVOURITES,b.access,b.caps).list(0).count);assertEquals(50,limited.preview(true).plan.uploads);assertEquals(651,limited.owned().size)
            limited.dispatch(limited.preview(true),true);limited.project(limited.preview(true),true);d.project(d.preview(true),true)
            assertEquals(651,d.owned().size);assertTrue(d.database.outbox(d.scope()).isEmpty());assertEquals(original,c.database.snapshot(LocalMusicDatabase.UNOWNED,"library","favorites"));limited.database.close()
            c.database.close();d.database.close()
        }}
    }
    @Test fun stopAfterCredentialPrecheckBeforeNativeCommitCannotClaimOrSend(){
        val f=PhaseEFixture(phaseF=true);f.client("f-final-stop").use{a->
            val paused=java.util.concurrent.CountDownLatch(1);val release=java.util.concurrent.CountDownLatch(1);var armed=false
            val access=object:ResourceAccess by a.access {
                override fun commit(block:()->Unit)=commit({},block)
                override fun commit(afterWait:()->Unit,block:()->Unit)=a.access.commit({afterWait();if(armed){paused.countDown();assertTrue(release.await(15,TimeUnit.SECONDS))}},block)
            }
            val c=ManualFavourites(LocalMusicDatabase(a.context),a.manager,a.resources){access};adopt(c,listOf(row("not-sent")));val v=c.preview(true);val digest=f.command("digest").getString("digest");armed=true
            val pool=Executors.newSingleThreadExecutor()
            try{val future=pool.submit<Throwable?>{try{c.dispatch(v,true);null}catch(e:Throwable){e}};assertTrue(paused.await(10,TimeUnit.SECONDS));c.stop();release.countDown();assertNotNull(future.get(15,TimeUnit.SECONDS));assertEquals(digest,f.command("digest").getString("digest"));assertTrue(a.engine.retained(Resource.FAVOURITES).isEmpty());assertEquals(1,c.owned().size);assertTrue(runCatching{c.dispatch(v,true)}.isFailure);assertEquals(digest,f.command("digest").getString("digest"))}
            finally{release.countDown();pool.shutdownNow();c.database.close()}
        }
    }
    @Test fun nativeChunkedCheckpointAndProjectionRollbackAreLossless(){
        val f=PhaseEFixture(phaseF=true);f.client("f-checkpoint").use{a->
            val c=controller(a);c.optIn(true);val scope=c.scope();val before=c.database.syncState(scope)!!
            val large=jsonEncode(jsonObject(before)+("opaque" to JsonValue.Str("é".repeat(1200000))))
            c.database.syncCheckpoint(scope,before,large);c.database.close()
            val reopened=LocalMusicDatabase(a.context);assertEquals(large,reopened.syncState(scope));assertTrue(runCatching{reopened.syncCheckpoint(scope,before,"{}")}.isFailure);assertEquals(large,reopened.syncState(scope));reopened.close()
            android.database.sqlite.SQLiteDatabase.openDatabase(LocalMusicDatabase.file(a.context).absolutePath,null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use{native->
                val key="phase-f/$scope/count";val count=native.rawQuery("SELECT value FROM meta WHERE key=?",arrayOf(key)).use{it.moveToFirst();it.getString(0)}
                native.delete("meta","key=?",arrayOf(key));val broken=LocalMusicDatabase(a.context)
                assertTrue(runCatching{broken.syncState(scope)}.isFailure);assertTrue(runCatching{broken.syncCheckpoint(scope,null,"{}")} .isFailure)
                native.execSQL("INSERT INTO meta VALUES(?,?)",arrayOf(key,count));assertEquals(large,broken.syncState(scope));broken.close()
            }
            var armed=false;val db=LocalMusicDatabase(a.context){if(armed&&it=="before-commit")throw android.database.sqlite.SQLiteFullException("Synthetic product rollback")}
            val previous=db.syncState(scope);armed=true
            assertTrue(runCatching{db.syncProject(scope,null,previous,"{}",listOf(row("rollback"))){it()}}.isFailure);armed=false
            assertNull(db.snapshot(scope,"library","favorites"));assertEquals(previous,db.syncState(scope));db.close()
            val budget=controller(a);val oversized="x".repeat(17*1024*1024)
            a.resources.transaction(a.partition,Resource.FAVOURITES,{commit->a.access.commit(commit)}){it.put("phase-f/budget-a",oversized);it.put("phase-f/budget-b",oversized)}
            assertTrue(runCatching{budget.preview(false)}.exceptionOrNull() is FavouriteReviewBudget)
            a.resources.transaction(a.partition,Resource.FAVOURITES,{it()}){assertEquals(oversized.length,it.get("phase-f/budget-a")!!.length);assertEquals(oversized.length,it.get("phase-f/budget-b")!!.length)};budget.database.close()
        }
    }
    @Test fun actualProductUiTwoClientsOwnedProjectionNoEchoAndExplicitRemoval(){
        val f=PhaseEFixture(phaseF=true);f.client("f-product-a").use{a->f.client("f-product-b",a.user,false).use{b->
            val c=controller(a);val d=controller(b);adopt(c,listOf(row("radio:Case:opaque").copy(duration=123000,albumId="known:album",artists=listOf(ArtistRef("known:artist","Fixture artist"))),row("second")));d.optIn(true)
            val original=c.database.snapshot(LocalMusicDatabase.UNOWNED,"library","favorites")!!
            val v=c.preview(true);assertEquals(2,v.plan.uploads);c.dispatch(v,true);c.project(c.preview(true),true)
            val download=d.preview(true);assertEquals(2,download.plan.downloads);d.project(download,true)
            assertEquals(2,LibraryStore(b.context,d.scope()).list("favorites").size);assertTrue(d.database.outbox(d.scope()).isEmpty());assertEquals(original,c.database.snapshot(LocalMusicDatabase.UNOWNED,"library","favorites"))
            d.database.saveLibrary(d.scope(),"favorites",d.owned().map{if(it.id=="radio:Case:opaque")it.copy(title="Reviewed remote title")else it});d.dispatch(d.preview(true),true);d.project(d.preview(true),true);c.project(c.preview(true),true)
            val preserved=c.owned().single{it.id=="radio:Case:opaque"};assertEquals(123000L,preserved.duration);assertEquals("known:album",preserved.albumId);assertEquals(listOf(ArtistRef("known:artist","Fixture artist")),preserved.artists)
            val inst=InstrumentationRegistry.getInstrumentation();val app=inst.targetContext.applicationContext as GrooveApplication;val automatic=app.updates.automatic;app.updates.automatic=false
            val activity=inst.startActivitySync(Intent(inst.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
            lateinit var ui:ServerSyncUi
            fun visible(text:String)=inst.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text)?.isNotEmpty()==true
            fun waitVisible(text:String){val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);while(!visible(text)&&System.nanoTime()<end)Thread.sleep(40);assertTrue("Expected product control: $text",visible(text))}
            try{inst.runOnMainSync{ui=ServerSyncUi(activity,d,app.executor);ui.show()}
                waitVisible("Manual favourites: On");waitVisible("Refresh inventory and preview")
                inst.runOnMainSync{ui.favourites()};waitVisible("Synthetic favourite")
                val image=inst.uiAutomation.takeScreenshot();java.io.File(inst.targetContext.noBackupFilesDir,"phase-e/f-product-ui.png").outputStream().use{image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};image.recycle()
            }finally{inst.runOnMainSync{ui.close();activity.finish()};app.updates.automatic=automatic}
            d.reviewOwnership().let{review->d.remove(review,review.target!!.second.first().id,true)};val removal=d.preview(true);assertEquals(1,removal.plan.removals);d.dispatch(removal,true);d.project(d.preview(true),true)
            val back=c.preview(true);assertEquals(1,back.plan.downloads);c.project(back,true);assertEquals(1,c.owned().size);assertEquals(1,d.owned().size)
            for(kind in listOf("artist","album")){
                val collection=if(kind=="artist")"artists"else"albums";c.database.saveLibrary(LocalMusicDatabase.UNOWNED,collection,listOf(FavouriteProjection.catalogue(Row(kind,"explicit:$kind","Verified $kind"))))
                val source=c.database.snapshot(LocalMusicDatabase.UNOWNED,"library",collection)!!;c.copy(c.reviewOwnership(collection),source.second.single().id,true)
            }
            assertEquals(2,c.preview(true).plan.uploads);c.dispatch(c.preview(true),true);c.project(c.preview(true),true);d.project(d.preview(true),true);assertEquals(setOf("track","artist","album"),d.owned().map{it.kind}.toSet())
            assertEquals(original,c.database.snapshot(LocalMusicDatabase.UNOWNED,"library","favorites"));c.database.close();d.database.close()
        }}
    }
    @Test fun stalePreviewConcurrentConflictAndBaselineNeverSilentlyRebases(){
        val f=PhaseEFixture(phaseF=true);f.client("f-race-a").use{a->f.client("f-race-b",a.user,false).use{b->
            val c=controller(a);val d=controller(b);adopt(c,listOf(row("shared")));d.optIn(true);c.dispatch(c.preview(true),true);c.project(c.preview(true),true);d.project(d.preview(true),true)
            val stale=c.preview(true);c.database.saveLibrary(c.scope(),"favorites",listOf(row("shared","Local")))
            assertTrue(runCatching{c.project(stale,true)}.isFailure)
            d.database.saveLibrary(d.scope(),"favorites",listOf(row("shared","Remote")));d.dispatch(d.preview(true),true);d.project(d.preview(true),true)
            val conflict=c.preview(true);assertTrue(conflict.plan.blocked.isNotEmpty());assertEquals(0,conflict.plan.uploads);c.project(conflict,true)
            assertTrue(c.preview(true).plan.blocked.isNotEmpty());assertEquals("Local",c.owned().single().title)
            val reviewed=c.preview(true);c.reconcile(reviewed,"tido:track:shared",true,true);c.resume(c.preview(true),true);c.project(c.preview(true),true)
            d.project(d.preview(true),true);assertEquals("Local",d.owned().single().title)
            c.database.close();d.database.close()
        }}
    }
    @Test fun actualConflictsUseServerAndBOwnedKeepLocalLineageSurviveReopen(){
        val f=PhaseEFixture(phaseF=true);f.client("f-decisions-a").use{a->f.client("f-decisions-b",a.user,false).use{b->
            var c=controller(a);val d=controller(b);val ids=listOf("accept","tombstone","keep","keep-delete")
            adopt(c,ids.map{row(it,"Base $it")});d.optIn(true);c.dispatch(c.preview(true),true);c.project(c.preview(true),true);d.project(d.preview(true),true)
            val originals=c.database.syncSnapshot(LocalMusicDatabase.UNOWNED,"favorites")!!
            c.database.saveLibrary(c.scope(),"favorites",ids.filter{it!="keep-delete"}.map{row(it,"Local $it")})
            val parent=c.database.latestFavouriteOperation(c.scope())!!;val parentEntries=c.database.outboxEntries(c.scope(),parent.id)
            val upload=c.preview(true);val hold=f.barrier("/api/v1/favourites/sync","hold",before=true);val pool=Executors.newSingleThreadExecutor()
            try{val sending=pool.submit<Throwable?>{try{c.dispatch(upload,true);null}catch(e:Throwable){e}};f.waitBarrier(hold)
                d.database.saveLibrary(d.scope(),"favorites",ids.filter{it!="tombstone"}.map{row(it,"Server $it")});d.dispatch(d.preview(true),true);d.project(d.preview(true),true)
                f.release(hold);assertNull(sending.get(30,TimeUnit.SECONDS))
            }finally{f.release(hold);pool.shutdownNow()}
            var review=c.preview(true)
            val conflicts=review.wires.filter{it.fields()["state"]==txt("conflict")};assertEquals(4,conflicts.size)
            val originalWires=conflicts.associateBy{it.fields().getValue("mutation").fields().getValue("key").str()}
            val beforeOutbox=c.database.outbox(c.scope()).size;val digest=f.command("digest").getString("digest")
            assertTrue(runCatching{c.acceptRemote(review,"tido:track:accept",false)}.isFailure);assertEquals(beforeOutbox,c.database.outbox(c.scope()).size)
            val altered=review.copy(wires=review.wires.map{w->if(w.fields().getValue("mutation").fields()["key"]==txt("tido:track:accept"))JsonValue.Obj(w.fields()+("state" to txt("acked")))else w})
            assertTrue(runCatching{c.acceptRemote(altered,"tido:track:accept",true)}.isFailure);assertEquals(beforeOutbox,c.database.outbox(c.scope()).size)
            c.acceptRemote(review,"tido:track:accept",true)
            assertEquals(beforeOutbox+1,c.database.outbox(c.scope()).size);assertEquals("Server accept",c.owned().single{it.id=="accept"}.title);assertEquals(digest,f.command("digest").getString("digest"))
            assertTrue(runCatching{c.acceptRemote(review,"tido:track:accept",true)}.isFailure)
            c.database.close();c=controller(a);review=c.preview(true)
            assertEquals(3,review.wires.count{it.fields()["state"]==txt("conflict")&&it.fields()["resolved_by"]==null})
            c.acceptRemote(review,"tido:track:tombstone",true);assertFalse(c.owned().any{it.id=="tombstone"})
            for(id in listOf("keep","keep-delete")){
                review=c.preview(true);val childEntries=review.source!!.second;c.reconcile(review,"tido:track:$id",true,true)
                val child=c.database.outbox(c.scope()).last{it.record.collection=="reconciliation"}
                assertEquals(parent.id,jsonObject(child.record.payload).text("parent"));assertEquals("keep-local",jsonObject(child.record.payload).text("choice"))
                assertEquals(childEntries,c.database.outboxEntries(c.scope(),child.id));assertNull(c.database.operation(LocalMusicDatabase.UNOWNED,child.id))
                val wires=c.preview(false).wires;val fresh=wires.single{it.fields().getValue("intent").fields()["operation"]==txt(child.id)}
                assertEquals(txt(child.id),fresh.fields().getValue("intent").fields()["source_operation"]);assertEquals(id=="keep-delete",(fresh.fields().getValue("mutation").fields()["deleted"] as JsonValue.Bool).value)
                a.resources.transaction(a.partition,Resource.FAVOURITES,{it()}){t->assertEquals(child.id,t.get("source/${child.id}/tido:track:$id"))}
                c.database.close();c=controller(a)
                if(id=="keep"){
                    f.barrier("/api/v1/favourites/sync","drop");assertTrue(runCatching{c.resume(c.preview(true),true)}.isFailure)
                    val retry=c.preview(false).wires.single{it.fields().getValue("intent").fields()["operation"]==txt(child.id)}
                    eqJson(fresh.fields().getValue("intent"),retry.fields().getValue("intent"));eqJson(fresh.fields().getValue("mutation"),retry.fields().getValue("mutation"))
                    c.database.close();c=controller(a);Thread.sleep(15000)
                }
                runCatching{c.resume(c.preview(true),true)}
                val ack=c.preview(true).wires.single{it.fields().getValue("intent").fields()["operation"]==txt(child.id)};assertEquals(txt("acked"),ack.fields()["state"])
                c.project(c.preview(true),true)
            }
            val final=c.preview(true);assertTrue(final.wires.all{it.fields()["state"]==txt("acked")||it.fields()["resolved_by"]!=null})
            for((key,wire) in originalWires){val retained=final.wires.single{it.fields().getValue("intent")==wire.fields().getValue("intent")};eqJson(wire,JsonValue.Obj(retained.fields()-"resolved_by"));assertNotNull(retained.fields()["resolved_by"])
                val child=c.database.operation(c.scope(),retained.fields().getValue("resolved_by").str())!!;assertEquals(key,jsonObject(child.record.payload).text("key"))}
            assertEquals(parent,c.database.operation(c.scope(),parent.id));assertEquals(parentEntries,c.database.outboxEntries(c.scope(),parent.id));assertEquals(originals,c.database.syncSnapshot(LocalMusicDatabase.UNOWNED,"favorites"))
            d.project(d.preview(true),true);assertEquals("Local keep",d.owned().single{it.id=="keep"}.title);assertFalse(d.owned().any{it.id=="keep-delete"})
            val retainedScope=c.scope();val stale=c.preview(true)
            f.client("f-decision-other").use{other->a.manager.login(f.origin,other.partition.deployment,true,LoginInput(other.user,f.password,"decision account switch"));assertTrue(runCatching{c.acceptRemote(stale,"tido:track:accept",true)}.isFailure);assertTrue(runCatching{c.reconcile(stale,"tido:track:accept",true,true)}.isFailure);assertTrue(c.database.outbox(c.scope()).isEmpty());assertTrue(c.database.outbox(retainedScope).any{it.record.collection=="reconciliation"})}
            c.database.close();d.database.close()
        }}
    }
    @Test fun serverDecisionCrashAndStaleEvidenceRetainOriginals(){
        val f=PhaseEFixture(phaseF=true);f.client("f-decision-crash").use{a->f.client("f-decision-remote",a.user,false).use{b->
            var c=controller(a);val d=controller(b);adopt(c,listOf(row("decision","Base")));d.optIn(true);c.dispatch(c.preview(true),true);c.project(c.preview(true),true);d.project(d.preview(true),true)
            c.database.saveLibrary(c.scope(),"favorites",listOf(row("decision","Local")));d.database.saveLibrary(d.scope(),"favorites",listOf(row("decision","Server")));d.dispatch(d.preview(true),true);d.project(d.preview(true),true)
            c.database.saveLibrary(c.scope(),"favorites",listOf(row("decision","Local"),row("decision","Ambiguous duplicate")))
            val duplicates=c.preview(true);val duplicateCount=c.database.outbox(c.scope()).size
            assertTrue(runCatching{c.acceptRemote(duplicates,"tido:track:decision",true)}.isFailure);assertTrue(runCatching{c.reconcile(duplicates,"tido:track:decision",true,true)}.isFailure);assertEquals(duplicateCount,c.database.outbox(c.scope()).size)
            c.database.saveLibrary(c.scope(),"favorites",listOf(row("decision","Local")))
            val stale=c.preview(true);c.database.saveLibrary(c.scope(),"favorites",listOf(row("decision","New local")))
            val count=c.database.outbox(c.scope()).size;assertTrue(runCatching{c.acceptRemote(stale,"tido:track:decision",true)}.isFailure);assertTrue(runCatching{c.reconcile(stale,"tido:track:decision",true,true)}.isFailure);assertEquals(count,c.database.outbox(c.scope()).size)
            val remoteStale=c.preview(true);d.database.saveLibrary(d.scope(),"favorites",listOf(row("decision","New server")));d.dispatch(d.preview(true),true);d.project(d.preview(true),true);a.bootstrap()
            assertTrue(runCatching{c.acceptRemote(remoteStale,"tido:track:decision",true)}.isFailure);assertEquals(count,c.database.outbox(c.scope()).size)
            a.resources.transaction(a.partition,Resource.LIBRARY,{it()}){it.put("stage-aborted","synthetic retained recovery")}
            val staged=c.preview(false);assertTrue(runCatching{c.acceptRemote(staged,"tido:track:decision",true)}.isFailure);assertEquals(count,c.database.outbox(c.scope()).size)
            a.resources.transaction(a.partition,Resource.LIBRARY,{it()}){it.remove("stage-aborted")}
            val stop=c.preview(true);c.stop();assertTrue(runCatching{c.acceptRemote(stop,"tido:track:decision",true)}.isFailure)
            c.database.close();val crash=java.util.concurrent.atomic.AtomicBoolean(true)
            val db=LocalMusicDatabase(a.context){point->if(point=="before-commit"&&crash.get()&&a.resources.transaction(a.partition,Resource.FAVOURITES,{it()}){it.names("phase-f/accepted-server/").isNotEmpty()}){crash.set(false);throw java.io.IOException("Synthetic decision/projection crash")}}
            c=ManualFavourites(db,a.manager,a.resources){captured(a.manager)};val review=c.preview(true)
            assertTrue(runCatching{c.acceptRemote(review,"tido:track:decision",true)}.isFailure);assertEquals("New local",c.owned().single().title)
            val decisions=c.database.outbox(c.scope()).filter{it.record.collection=="reconciliation"};assertEquals(1,decisions.size)
            val evidence=jsonObject(decisions.single().record.payload);assertTrue(c.database.sourceBytes("favourite-decision/${c.scope()}/${decisions.single().id}",evidence.text("evidence")).isNotEmpty())
            c.database.close();c=controller(a);val remoteDigest=f.command("digest").getString("digest");c.acceptRemote(c.preview(true),"tido:track:decision",true);assertEquals("New server",c.owned().single().title);assertEquals(remoteDigest,f.command("digest").getString("digest"));assertEquals(1,c.database.outbox(c.scope()).count{it.record.collection=="library"&&it.id==evidence.text("parent")})
            c.database.close();d.database.close()
        }}
    }
    @Test fun serverDecisionCannotOverwriteConcurrentBEdit(){
        val f=PhaseEFixture(phaseF=true);f.client("f-decision-concurrent").use{a->
            val plain=controller(a);adopt(plain,listOf(row("fenced","Server")));plain.dispatch(plain.preview(true),true);plain.project(plain.preview(true),true)
            plain.database.saveLibrary(plain.scope(),"favorites",listOf(row("fenced","Reviewed local")));plain.database.close()
            val paused=java.util.concurrent.CountDownLatch(1);val release=java.util.concurrent.CountDownLatch(1);var armed=false;val commits=java.util.concurrent.atomic.AtomicInteger()
            val access=object:ResourceAccess by a.access{
                override fun commit(block:()->Unit)=commit({},block)
                override fun commit(afterWait:()->Unit,block:()->Unit)=a.access.commit({afterWait();if(armed&&commits.incrementAndGet()==3){paused.countDown();assertTrue(release.await(15,TimeUnit.SECONDS))}},block)
            }
            val c=ManualFavourites(LocalMusicDatabase(a.context),a.manager,a.resources){access};val review=c.preview(true);armed=true
            val pool=Executors.newSingleThreadExecutor()
            try{val future=pool.submit<Throwable?>{try{c.acceptRemote(review,"tido:track:fenced",true);null}catch(e:Throwable){e}}
                assertTrue(paused.await(15,TimeUnit.SECONDS))
                c.database.saveLibrary(c.scope(),"favorites",listOf(row("fenced","Concurrent local")));release.countDown();assertNotNull(future.get(15,TimeUnit.SECONDS))
                assertEquals("Concurrent local",c.owned().single().title);assertEquals(1,c.database.outbox(c.scope()).count{it.record.collection=="reconciliation"})
                a.resources.transaction(a.partition,Resource.FAVOURITES,{it()}){assertEquals(1,it.names("phase-f/accepted-server/").size)}
            }finally{release.countDown();pool.shutdownNow();c.database.close()}
        }
    }
    @Test fun lostCommitStopAndDurableExplicitRecovery(){
        val f=PhaseEFixture(phaseF=true);f.client("f-recovery").use{a->
            var c=controller(a);adopt(c,listOf(row("lost")));val v=c.preview(true)
            f.barrier("/api/v1/favourites/sync","drop");assertTrue(runCatching{c.dispatch(v,true)}.isFailure)
            assertTrue(f.command("exists",org.json.JSONObject().put("resource","favourites").put("key","tido:track:lost").put("user",a.partition.account)).getBoolean("exists"))
            val before=a.engine.retained(Resource.FAVOURITES).single();c.database.close();c=controller(a)
            val retained=c.preview(true);assertEquals(1,retained.wires.size);eqJson(before,retained.wires.single());Thread.sleep(15000)
            c.resume(c.preview(true),true);c.project(c.preview(true),true);assertEquals(1,c.owned().size)
            c.database.saveLibrary(c.scope(),"favorites",c.owned()+row("paused"));val pending=c.preview(true);val hold=f.barrier("/api/v1/favourites/sync","hold");val pool=Executors.newSingleThreadExecutor()
            try{val future=pool.submit<Throwable?>{try{c.dispatch(pending,true);null}catch(e:Throwable){e}};f.waitBarrier(hold);c.stop();f.release(hold);assertNotNull(future.get(15,TimeUnit.SECONDS))
                val sending=c.preview(true);assertTrue(sending.wires.any{(it as JsonValue.Obj).fields["state"]==jsonText("sending")});c.recover(sending,true);c.resume(c.preview(true),true);c.project(c.preview(true),true);assertEquals(2,c.owned().size)
                c.database.saveLibrary(c.scope(),"favorites",c.owned()+row("concurrent","Before concurrent edit"));val original=c.preview(true)
                val second=f.barrier("/api/v1/favourites/sync","hold")
                try{val concurrent=pool.submit<Throwable?>{try{c.dispatch(original,true);null}catch(e:Throwable){e}};f.waitBarrier(second)
                    c.database.saveLibrary(c.scope(),"favorites",c.owned().map{if(it.id=="concurrent")it.copy(title="Local edit during actual request")else it});f.release(second)
                    assertNotNull(concurrent.get(15,TimeUnit.SECONDS));assertEquals("Local edit during actual request",c.owned().single{it.id=="concurrent"}.title)
                    assertTrue(c.preview(true).wires.any{(it as JsonValue.Obj).fields["state"]==jsonText("sending")})
                }finally{f.release(second)}
            }finally{f.release(hold);pool.shutdownNow();c.database.close()}
        }
    }
    @Test fun releaseGateLegacyDuplicatesAndAccountIsolation(){
        val f=PhaseEFixture(phaseF=true);f.client("f-gate").use{a->
            var exchanges=0;val c=ManualFavourites(LocalMusicDatabase(a.context),a.manager,a.resources){exchanges++;a.manager.resourceAccess()}
            c.optIn(true);val before=f.command("digest").getString("digest");val v=c.preview(true);assertFalse(v.available);assertEquals(before,f.command("digest").getString("digest"));assertTrue(runCatching{c.dispatch(v,true)}.isFailure);assertEquals(1,exchanges)
            val d=controller(a);adopt(d,listOf(Row("track","unverified","Legacy"),row("duplicate"),row("duplicate")))
            val p=d.preview(true);assertEquals(3,p.plan.retained);assertTrue(p.plan.blocked.size>=2);assertEquals(0,p.plan.uploads)
            f.command("sensitive",org.json.JSONObject().put("user",a.partition.account));val markers=d.preview(true);assertEquals(3,markers.remote.count{it.quarantined});assertTrue(markers.plan.blocked.size>=5)
            d.project(markers,true);assertEquals(3,d.owned().size);assertTrue(d.preview(true).plan.blocked.isNotEmpty())
            val scope=d.scope();d.disconnect();assertNull(a.manager.state.identity);assertEquals(3,d.database.library(scope,"favorites").size)
            f.client("f-other").use{other->a.manager.login(f.origin,other.partition.deployment,true,LoginInput(other.user,f.password,"different account"));assertFalse(d.optedIn());assertTrue(d.owned().isEmpty());assertTrue(runCatching{d.project(p,true)}.isFailure)}
            f.client("f-other-origin",target=f.other).use{other->a.manager.login(f.other,other.partition.deployment,true,LoginInput(other.user,f.password,"different origin"));assertFalse(d.optedIn());assertTrue(d.owned().isEmpty());assertTrue(runCatching{d.project(p,true)}.isFailure);assertEquals(3,d.database.library(scope,"favorites").size)}
            c.database.close();d.database.close()
        }
    }
    @Test fun actual401AndGenerationFreezeKeepLocalAndPendingEvidence(){
        val f=PhaseEFixture(phaseF=true);f.client("f-reset").use{a->
            val c=controller(a);adopt(c,listOf(row("frozen")));val oldScope=c.scope();c.preview(true)
            f.command("backup");f.command("restore");assertTrue(runCatching{c.preview(true)}.isFailure);assertNull(a.manager.state.identity);assertEquals(1,c.database.library(oldScope,"favorites").size)
            a.manager.login(f.origin,a.partition.deployment,true,LoginInput(a.user,f.password,"fresh activation"));assertFalse(c.optedIn());assertTrue(c.owned().isEmpty());assertEquals(1,c.database.outbox(oldScope).size)
            f.command("expire",org.json.JSONObject().put("device",a.manager.state.identity!!.device));c.optIn(true);assertTrue(runCatching{c.preview(true)}.isFailure);assertNull(a.manager.state.identity);assertEquals(1,c.database.library(oldScope,"favorites").size);c.database.close()
        }
    }
}
