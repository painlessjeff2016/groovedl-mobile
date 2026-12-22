package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PhaseDMappingTest {
    @Test fun candidatesRequireFreshExactCatalogueAndExplicitConfirmationWithoutPlaybackEffects() {
        val a=FakePhaseD();val store=MemoryResources();dReady(store);val e=MappingEngine(a,store,resourceCaps);e.pullPage()
        val catalogue=FakeCatalogue();val w=MappingCandidateWorkflow(e,catalogue);val review=w.begin(imported());val found=w.search(review,"Title Artist")
        assertNull(e.pending(youtube));rejected<ProtocolFailure>{w.use(review,found.single(),false)}
        w.use(review,found.single(),true);val pending=e.pending(youtube)!!.objectFields()
        assertEquals("ready",pending.string("state"));assertEquals(tido,MappingIntent.parse(pending.required("request")).target);assertEquals(2,catalogue.queries.size)
        assertEquals(1,a.calls.size);assertNull(e.current(youtube));assertTrue(engine(FakeResourceAccess(),store).retained(Resource.FAVOURITES).isEmpty())
    }
    @Test fun accountCancelOutOfOrderSearchAndMappingChangesDiscardResults() {
        for(change in listOf("provider","cancel","mapping")) {
            val a=FakePhaseD();val s=MemoryResources();dReady(s);val e=MappingEngine(a,s,resourceCaps);e.pullPage();val c=FakeCatalogue();val w=MappingCandidateWorkflow(e,c);val review=w.begin(imported())
            c.hook={when(change){"provider"->c.switch();"cancel"->w.cancel();else->{a.handler={_,_,_->resourceResponse(mappingPage(listOf(MediaMapping(youtube,null,7))))};e.pullPage()}};listOf(c.row)}
            rejected<ProtocolFailure>{w.search(review,"Title")};assertNull(e.pending(youtube))
        }
        val a=FakePhaseD();val s=MemoryResources();dReady(s);val e=MappingEngine(a,s,resourceCaps);e.pullPage();val c=FakeCatalogue();val w=MappingCandidateWorkflow(e,c);val review=w.begin(imported())
        c.hook={q->if(q=="old"){c.hook=null;w.search(review,"new")};listOf(c.row)}
        rejected<ProtocolFailure>{w.search(review,"old")};assertNull(e.pending(youtube))
    }
    @Test fun confirmationRejectsChangedRecordingOrUnmapDuringVerification() {
        for(change in listOf("metadata","unmap","provider")) {
            val a=FakePhaseD();val s=MemoryResources();dReady(s);val e=MappingEngine(a,s,resourceCaps);e.pullPage();val c=FakeCatalogue();val w=MappingCandidateWorkflow(e,c);val review=w.begin(imported());val candidate=w.search(review,"Title").single()
            c.hook={when(change){"metadata"->listOf(Recording(tido,"Different live",listOf("Artist")));"provider"->{c.switch();listOf(c.row)};else->{a.handler={_,_,_->resourceResponse(mappingPage(listOf(MediaMapping(youtube,null,7))))};e.pullPage();listOf(c.row)}}}
            rejected<ProtocolFailure>{w.use(review,candidate,true)};assertNull(e.pending(youtube))
        }
    }
    @Test fun queryAndLookupBoundsAndOrderedMatchingAreStrict() {
        val a=FakePhaseD();val s=MemoryResources();dReady(s);val e=MappingEngine(a,s,resourceCaps);e.pullPage();val c=FakeCatalogue();val w=MappingCandidateWorkflow(e,c);val review=w.begin(imported())
        rejected<ProtocolFailure>{w.search(review,"x".repeat(301))};w.search(review,"a");w.search(review,"b");rejected<ProtocolFailure>{w.search(review,"c")}
        rejected<ProtocolFailure>{e.lookup(listOf(youtube,youtube))};rejected<ProtocolFailure>{e.lookup(List(201){MediaRef("youtube","track",it.toString().padStart(11,'A'))})}
        a.handler={_,_,_->resourceResponse(ExactJson.obj("items" to JsonValue.Arr(listOf(ExactJson.obj("source" to MediaRef("youtube","track","BBBBBBBBBBB").json(),"mapping" to JsonValue.Null)))))}
        rejected<ProtocolFailure>{e.lookup(listOf(youtube))}
    }
    @Test fun lostResponseKeepsExactIntentAndConflictRequiresFreshReview() {
        val a=FakePhaseD();val s=MemoryResources();dReady(s);var clock=1000L;val e=MappingEngine(a,s,resourceCaps,{clock}){1};e.pullPage();val owner=testSource{true}
        e.prepare(MappingIntent(youtube,tido,0),"provider",owner,true)
        var lost=true;val requests=mutableListOf<ByteArray>()
        a.handler={_,_,body->requests+=body!!.clone();if(lost){lost=false;throw TransportFailure()};resourceResponse(ExactJson.obj("status" to ExactJson.text("unchanged"),"mapping" to MediaMapping(youtube,tido,7).json()))}
        rejected<TransportFailure>{e.pushOne(youtube,"provider",owner)};assertEquals("sending",e.pending(youtube)!!.objectFields().string("state"))
        MappingEngine(a,s,resourceCaps).recover(youtube,"provider",owner,true);clock+=100;e.pushOne(youtube,"provider",owner);assertArrayEquals(requests[0],requests[1])
        val id=e.pending(youtube)!!.objectFields().string("id");rejected<ProtocolFailure>{e.prepare(MappingIntent(youtube,null,7),"provider",owner,true,id)}
        a.handler={_,after,_->resourceResponse(mappingPage(listOf(MediaMapping(youtube,tido,7)),after?:0))};e.pullPage()
        e.prepare(MappingIntent(youtube,null,7),"provider",owner,true,id)
        a.handler={_,_,_->resourceResponse(ExactJson.obj("status" to ExactJson.text("conflict"),"current" to MediaMapping(youtube,MediaRef("tido","track","other"),8).json()))}
        e.pushOne(youtube,"provider",owner);assertEquals("conflict",e.pending(youtube)!!.objectFields().string("state"));assertEquals(tido,e.current(youtube)!!.target)
    }
    @Test fun multipleSourcesAndOccurrencesNeverCollapseOrFallBackToYoutube() {
        val a=FakePhaseD();val s=MemoryResources();dReady(s);val sources=listOf(youtube,MediaRef("youtube","track","BBBBBBBBBBB"))
        a.handler={_,_,_->resourceResponse(mappingPage(sources.mapIndexed{i,source->MediaMapping(source,tido,i+1L)}))}
        val e=MappingEngine(a,s,resourceCaps);e.pullPage();val catalogue=FakeCatalogue();val resolve=FutureOccurrenceResolver(e,catalogue)
        assertNotNull(e.current(sources[0]));assertNotNull(e.current(sources[1]))
        val one=resolve.resolve("occurrence-1",youtube,"Title");val two=resolve.resolve("occurrence-2",youtube,"Title")
        assertNotEquals(one.occurrence,two.occurrence);assertEquals(tido,one.target);assertEquals(youtube,one.source)
        catalogue.hook={emptyList()};rejected<ProtocolFailure>{resolve.resolve("occurrence-3",youtube,"Title")}
        assertTrue(catalogue.queries.none{it==youtube.id})
    }
    @Test fun rankingNeverUsesChannelsOrPlaceholdersAsCredibleArtistCredits() {
        val source=ImportedRecording(youtube,"YouTube: AAAAAAAAAAA",listOf("Artist"),false,provenance="Uploader channel only")
        val candidate=MappingCandidateWorkflow.rank(source,Recording(tido,"Unrelated",listOf("Artist")),"query");assertEquals(0,candidate.score)
        val studio=MappingCandidateWorkflow.rank(imported(),Recording(tido,"Title",listOf("Artist"),"Album",180000),"query")
        val live=MappingCandidateWorkflow.rank(imported(),Recording(tido,"Title (Live Cover Remix)",listOf("Other")),"query")
        assertTrue(studio.score>live.score);assertTrue(live.reasons.any{it.contains("labels differ")})
    }
    @Test fun pendingCommitAndDeliveryHoldOwnerThroughSameRevisionVaultWait() {
        val server=SyntheticServer();val vault=AtomicCredentialVault(MemoryBlob(),TestCipher());val manager=ServerSessionManager(vault,server);manager.login(origin,deployment,true,input)
        val managed=manager.isolatedResourceAccess();val storage=MemoryResources();dReady(storage);val c=FakeCatalogue()
        val checked=CountDownLatch(1);val resume=CountDownLatch(1);val held=CountDownLatch(1);val release=CountDownLatch(1);var armed=false
        val access=object:ResourceAccess by managed {override fun commit(afterWait:()->Unit,block:()->Unit)=managed.commit({afterWait();if(armed){checked.countDown();check(resume.await(10,TimeUnit.SECONDS))}},block)}
        server.hook={r->if(r.path.startsWith("/api/v1/media/"))resourceResponse(mappingPage(emptyList()))else null}
        val e=MappingEngine(access,storage,resourceCaps);e.pullPage();val w=MappingCandidateWorkflow(e,c);val review=w.begin(imported());val candidates=w.search(review,"Title");armed=true
        val pool=Executors.newFixedThreadPool(3)
        try {
            val commit=pool.submit{w.use(review,candidates.single(),true)};assertTrue(checked.await(10,TimeUnit.SECONDS))
            val holding=pool.submit{vault.withRevision(1){held.countDown();check(release.await(10,TimeUnit.SECONDS))}};assertTrue(held.await(10,TimeUnit.SECONDS));resume.countDown()
            val edit=pool.submit{c.switch()};try{edit.get(150,TimeUnit.MILLISECONDS);fail()}catch(_:java.util.concurrent.TimeoutException){}
            release.countDown();holding.get(10,TimeUnit.SECONDS);commit.get(10,TimeUnit.SECONDS);edit.get(10,TimeUnit.SECONDS)
            assertEquals("ready",e.pending(youtube)!!.objectFields().string("state"));assertEquals(1L,vault.header().revision)
        }finally{release.countDown();resume.countDown();pool.shutdownNow()}
    }
    @Test fun threePagesKeepMoreThan500DistinctSourcesAndGlobalRevisionGaps() {
        val a=FakePhaseD();val s=MemoryResources();dReady(s)
        val rows=(0 until 501).map{MediaMapping(MediaRef("youtube","track",it.toString().padStart(11,'A')),tido,it*3L+1)}
        a.handler={_,after,_->val remaining=rows.filter{it.revision>after!!};resourceResponse(mappingPage(remaining.take(200),after!!,remaining.size>200))}
        val e=MappingEngine(a,s,resourceCaps);assertFalse(e.pullPage());assertFalse(e.pullPage());assertTrue(e.pullPage())
        assertEquals(3,a.calls.size);assertEquals(501,s.data.getValue(partitionA to Resource.LIBRARY).keys.count{it.startsWith("phase-d/mapping/remote/")})
        assertEquals(tido,e.current(rows.first().source)!!.target);assertEquals(tido,e.current(rows.last().source)!!.target)
    }

    @Test fun concurrentBeginAndDeliveryUseProviderBeforeWorkflowLockOrder() {
        val a=FakePhaseD();val store=MemoryResources();dReady(store);val e=MappingEngine(a,store,resourceCaps);e.pullPage()
        val base=FakeCatalogue();val entered=CountDownLatch(1);val resume=CountDownLatch(1);var pause=false
        val catalogue=object:MappingCatalogue {
            override val epoch:String get(){if(pause&&Thread.currentThread().name=="begin-review"){entered.countDown();check(resume.await(10,TimeUnit.SECONDS))};return base.epoch}
            override fun search(query:String)=base.search(query)
            override fun <T> withLease(block:()->T):T=base.withLease(block)
        }
        val w=MappingCandidateWorkflow(e,catalogue);val old=w.begin(imported());val found=w.search(old,"Title");pause=true
        val pool=Executors.newFixedThreadPool(2){r->Thread(r).apply{isDaemon=true}}
        try {
            val beginning=pool.submit{Thread.currentThread().name="begin-review";w.begin(imported())};assertTrue(entered.await(10,TimeUnit.SECONDS))
            val delivery=pool.submit<Throwable?>{try{w.deliver(old,found){fail("Stale review delivered")};null}catch(e:Throwable){e}}
            resume.countDown();beginning.get(10,TimeUnit.SECONDS);assertTrue(delivery.get(10,TimeUnit.SECONDS) is ProtocolFailure)
        }finally{resume.countDown();pool.shutdownNow()}
    }

}
