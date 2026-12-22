package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test

class PhaseDHistoryTest {
    @Test fun immutableEventsLostResponseRetryAndConflictKeepOriginalIdentity() {
        val a=FakePhaseD();val s=MemoryResources();dReady(s);val h=HistoryEngine(a,s,resourceCaps,now={1000});h.pullPage();val first=event();h.enqueue(first,testSource{true})
        val before=h.pending(first.id);rejected<ProtocolFailure>{h.enqueue(event(at=1001),testSource{true})};assertTrue(StructuralJson.equal(before,h.pending(first.id)))
        val requests=mutableListOf<ByteArray>();var lost=true
        a.handler={_,_,body->requests+=body!!.clone();if(lost){lost=false;throw TransportFailure()};resourceResponse(ExactJson.obj("results" to JsonValue.Arr(listOf(ExactJson.obj("event_id" to ExactJson.text(first.id),"status" to ExactJson.text("conflict"),"revision" to jlong(9))))))}
        rejected<TransportFailure>{h.pushOne()};assertEquals("sending",h.pending(first.id)!!.objectFields().string("state"))
        val reopened=HistoryEngine(a,s,resourceCaps,now={99999});reopened.recover(first.id,true);reopened.pushOne();assertArrayEquals(requests[0],requests[1]);assertEquals("conflict",reopened.pending(first.id)!!.objectFields().string("state"));assertTrue(reopened.events().isEmpty())
        assertTrue(StructuralJson.equal(first.json(),reopened.pending(first.id)!!.objectFields().required("event")))
    }
    @Test fun clockInvalidEventDoesNotBlockValidBatchAndCannotRewriteQualification() {
        val a=FakePhaseD();val s=MemoryResources();dReady(s);val h=HistoryEngine(a,s,resourceCaps,now={1000});h.pullPage()
        val good=event();val future=event(deviceB,Long.MAX_VALUE);h.enqueue(good,testSource{true});h.enqueue(future,testSource{true})
        assertEquals("invalid",h.pending(future.id)!!.objectFields().string("state"))
        a.handler={route,_,body->assertEquals(PhaseDRoute.HISTORY_APPEND,route);val sent=array(ExactJson.parse(body!!).objectFields().required("events"));assertEquals(1,sent.size);assertTrue(StructuralJson.equal(good.json(),sent.single()));resourceResponse(ExactJson.obj("results" to JsonValue.Arr(listOf(ExactJson.obj("event_id" to ExactJson.text(good.id),"status" to ExactJson.text("applied"),"revision" to jlong(Long.MAX_VALUE))))))}
        h.pushOne();assertEquals("acked",h.pending(good.id)!!.objectFields().string("state"));assertEquals("invalid",h.pending(future.id)!!.objectFields().string("state"))
        assertEquals(1,h.events().size);assertEquals(1000L,h.events().single().at)
    }
    @Test fun wholeMalformedResponseCannotPartiallyAcknowledgeOrAdvanceCursor() {
        val a=FakePhaseD();val s=MemoryResources();dReady(s);val h=HistoryEngine(a,s,resourceCaps,now={1000});h.pullPage();val events=listOf(event(),event(deviceB));events.forEach{h.enqueue(it,testSource{true})}
        a.handler={_,_,_->resourceResponse(ExactJson.obj("results" to JsonValue.Arr(events.mapIndexed{i,e->ExactJson.obj("event_id" to ExactJson.text(e.id),"status" to ExactJson.text(if(i==0)"applied"else"bogus"),"revision" to jlong(7))})))}
        rejected<ProtocolFailure>{h.pushOne()};for(e in events){val f=h.pending(e.id)!!.objectFields();assertEquals("stopped",f.string("state"));assertNull(f["server_revision"])}
        assertEquals("0",s.data.getValue(partitionA to Resource.LIBRARY)["phase-d/history/cursor"])
    }
    @Test fun scrubbedJournalDeletionReservationAndCacheEvictionNeverResurrectOrDuplicateTaste() {
        val a=FakePhaseD();val s=MemoryResources();dReady(s);val h=HistoryEngine(a,s,resourceCaps,now={1000});val e=event()
        a.handler={_,_,_->resourceResponse(historyPage(listOf(HistoryChange(e.id,1,e))))};h.pullPage()
        val cache=HistoryCatalogueCache(a,s);cache.put(FakeCatalogue().row,"provider",testSource{true});assertEquals(1,HistoryTaste.project(h.events()+h.events(),cache.read("provider")).size)
        cache.evict(tido);assertEquals(1,h.events().size);assertTrue(HistoryTaste.project(h.events(),cache.read("provider")).isEmpty())
        a.handler={_,after,_->resourceResponse(historyPage(listOf(HistoryChange(e.id,3,null)),after?:0))};h.pullPage();assertTrue(h.events().isEmpty())
        val fresh=HistoryEngine(a,s,resourceCaps,now={1000});rejected<ProtocolFailure>{fresh.enqueue(e,testSource{true})}
        assertTrue(fresh.events().isEmpty());assertEquals(0,HistoryTaste.project(fresh.events(),mapOf(tido to FakeCatalogue().row)).size)
        val unknown=deviceB;rejected<ProtocolFailure>{fresh.delete(unknown,false)};fresh.delete(unknown,true)
        a.handler={route,_,body->assertEquals(PhaseDRoute.HISTORY_DELETE,route);assertEquals(listOf(unknown),array(ExactJson.parse(body!!).objectFields().required("event_ids")).map{it.string()});resourceResponse(ExactJson.obj("results" to JsonValue.Arr(listOf(ExactJson.obj("event_id" to ExactJson.text(unknown),"status" to ExactJson.text("deleted"),"revision" to jlong(5))))))}
        fresh.pushOne(true);assertEquals("deleted",fresh.pending(unknown)!!.objectFields().string("state"));rejected<ProtocolFailure>{fresh.enqueue(event(unknown),testSource{true})}
    }
    @Test fun pagingAndRollbackAreAtomicAndIndependentFromMappingCursor() {
        val a=FakePhaseD();val s=MemoryResources();dReady(s);val h=HistoryEngine(a,s,resourceCaps,now={1000})
        a.handler={_,_,_->resourceResponse(historyPage(listOf(HistoryChange(event().id,1,event()))))}
        s.beforeCommit={a.active=false};rejected<StaleSession>{h.pullPage()};s.beforeCommit=null;a.active=true
        assertNull(s.data[partitionA to Resource.LIBRARY]?.get("phase-d/history/cursor"));h.pullPage();assertEquals(1,h.events().size)
        assertNull(s.data[partitionA to Resource.LIBRARY]?.get("phase-d/mapping/cursor"))
        val other=HistoryEngine(FakePhaseD(partitionA.copy(account="other")),s,resourceCaps,now={1000});assertTrue(other.events().isEmpty())
    }
    @Test fun retainedV1RetriesStayV1AndNewClientsCannotCreateV1() {
        val a=FakePhaseD();val s=MemoryResources();dReady(s);val h=HistoryEngine(a,s,resourceCaps,now={1760000000000});h.pullPage()
        val original=fixture("phase-d/listening-event.json").objectFields();val v1=ListeningEvent.parse(JsonValue.Obj(original-"provenance"+("qualification_version" to jlong(1))))
        rejected<ProtocolFailure>{h.enqueue(v1,testSource{true})}
        s.transaction(partitionA,Resource.LIBRARY,{it()}){it.put("phase-d/history/pending/${v1.id}",ExactJson.encode(ExactJson.obj("kind" to ExactJson.text("append"),"event" to v1.json(),"state" to ExactJson.text("ready"),"attempts" to jlong(0))))}
        a.handler={_,_,body->assertTrue(StructuralJson.equal(v1.json(),array(ExactJson.parse(body!!).objectFields().required("events")).single()));resourceResponse(ExactJson.obj("results" to JsonValue.Arr(listOf(ExactJson.obj("event_id" to ExactJson.text(v1.id),"status" to ExactJson.text("unchanged"),"revision" to jlong(1))))))}
        h.pushOne();assertEquals("acked",h.pending(v1.id)!!.objectFields().string("state"))
    }
    @Test fun moreThan1000IdenticalLookingOccurrencesRemainDurableBeyondScoringCache() {
        val a=FakePhaseD();val s=MemoryResources();dReady(s)
        val events=(0 until 1005).map{event("00000000-0000-4000-8000-"+it.toString(16).padStart(12,'0'))}
        a.handler={_,after,_->val rows=events.mapIndexed{i,e->HistoryChange(e.id,i*2L+1,e)}.filter{it.revision>after!!};resourceResponse(historyPage(rows.take(200),after!!,rows.size>200))}
        val h=HistoryEngine(a,s,resourceCaps,now={1000});var pages=0;while(!h.pullPage()){pages++;assertTrue(pages<6)}
        assertEquals(1005,h.events().size);val cache=mapOf(tido to FakeCatalogue().row)
        assertEquals(1000,HistoryTaste.project(h.events()+h.events(),cache).size);assertEquals(1005,h.events().size)
        assertTrue(a.calls.all{it.first==PhaseDRoute.HISTORY_CHANGES});assertEquals(1005,HistoryEngine(a,s,resourceCaps,now={1000}).events().size)
    }

}
