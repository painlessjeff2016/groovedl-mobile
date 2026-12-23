package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PhaseDCorrectionsTest {
    private val fresh=partitionA.copy(generation="00000000-0000-4000-8000-000000000099")
    private fun localValue(old:List<JsonValue> = emptyList(),next:List<JsonValue> = emptyList())=ExactJson.obj(
        "old" to ExactJson.obj("ownership" to JsonValue.Arr(old),"drafts" to JsonValue.Arr(emptyList())),
        "fresh" to ExactJson.obj("ownership" to JsonValue.Arr(next),"drafts" to JsonValue.Arr(emptyList())))
    private fun evidence(owner:OwnedRecoveryEvidence)=object:GenerationLocalEvidence {
        override val oldPartition=partitionA;override val freshPartition=fresh
        override fun <T> withLease(block:(()->JsonValue)->T):T=owner.withLease(block)
    }
    private fun catalogue(base:FakeCatalogue)=object:MappingCatalogue {
        private val instance=UUID.randomUUID().toString()
        override val epoch get()=instance+":"+base.epoch
        override fun search(query:String)=base.search(query)
        override fun <T> withLease(block:()->T):T=base.withLease(block)
    }
    @Test fun restartedReadyAndUncertainMappingsHaveExplicitArchiveRefreshAndFreshReview() {
        for(state in listOf("ready","sending")) {
            val a=FakePhaseD();val store=MemoryResources();dReady(store);val e=MappingEngine(a,store,resourceCaps);e.pullPage()
            val account=FakeCatalogue();val first=MappingCandidateWorkflow(e,catalogue(account));val r=first.begin(imported());first.use(r,first.search(r,"Title").single(),true)
            val oldEpoch=e.pending(youtube)!!.objectFields().string("provider_epoch")
            if(state=="sending"){a.handler={_,_,_->throw TransportFailure()};rejected<TransportFailure>{e.pushOne(youtube,oldEpoch,first.pendingOwner(oldEpoch))}}
            val original=e.pending(youtube)!!
            val newCatalogue=catalogue(account);val recreated=MappingCandidateWorkflow(MappingEngine(a,store,resourceCaps),newCatalogue);val review=recreated.begin(imported())
            rejected<ProtocolFailure>{e.recover(youtube,newCatalogue.epoch,recreated.pendingOwner(newCatalogue.epoch),true)}
            rejected<ProtocolFailure>{recreated.archivePending(review,false)};assertTrue(StructuralJson.equal(original,e.pending(youtube)))
            recreated.archivePending(review,true)
            val id=original.objectFields().string("id");assertEquals(ExactJson.encode(original),store.data.getValue(partitionA to Resource.LIBRARY)["phase-d/mapping/archive/$id/abandoned"])
            val beforeRefresh=recreated.begin(imported());val found=recreated.search(beforeRefresh,"Title")
            rejected<ProtocolFailure>{recreated.use(beforeRefresh,found.single(),true)}
            // An uncertain original base remains in its archive. New remote state must be shown afresh.
            a.handler={_,after,_->resourceResponse(mappingPage(listOf(MediaMapping(youtube,tido,7)),after?:0))};e.pullPage()
            val next=recreated.begin(imported());recreated.use(next,recreated.search(next,"Title").single(),true)
            val pending=e.pending(youtube)!!.objectFields();assertNotEquals(id,pending.string("id"));assertEquals(7L,MappingIntent.parse(pending.required("request")).baseRevision)
            assertEquals(newCatalogue.epoch,pending.string("provider_epoch"));assertEquals(ExactJson.encode(original),store.data.getValue(partitionA to Resource.LIBRARY)["phase-d/mapping/archive/$id/abandoned"])
        }
    }
    @Test fun pendingArchiveIsBoundToCurrentAccountExactPendingStateAndSource() {
        val a=FakePhaseD();val store=MemoryResources();dReady(store);val e=MappingEngine(a,store,resourceCaps);e.pullPage()
        val c=FakeCatalogue();val w=MappingCandidateWorkflow(e,c);val first=w.begin(imported());w.use(first,w.search(first,"Title").single(),true)
        val review=w.begin(imported());val original=e.pending(youtube)!!;c.switch()
        rejected<ProtocolFailure>{w.archivePending(review,true)};assertTrue(StructuralJson.equal(original,e.pending(youtube)))
        val current=w.begin(imported());rejected<ProtocolFailure>{e.pushOne(youtube,c.epoch,testSource{true})} // Wrong epoch and no replay.
        assertTrue(StructuralJson.equal(original,e.pending(youtube)))
        e.archivePending(youtube,original,testSource{true},true)
        rejected<ProtocolFailure>{w.archivePending(current,true)}
    }
    @Test fun fullContractRecoveryRequiresCompleteLocalOwnersAndRejectsFreshDState() {
        val store=MemoryResources();val a=FakePhaseD(fresh)
        rejected<ProtocolFailure>{GenerationRecovery(partitionA,a,store,resourceCaps).begin(true)}
        assertTrue(store.data.isEmpty())
        val owner=OwnedRecoveryEvidence(localValue(next=listOf(ExactJson.text("reserved"))))
        rejected<ProtocolFailure>{GenerationRecovery(partitionA,a,store,resourceCaps,phaseD=evidence(owner)).begin(true)}
        owner.replace(localValue())
        store.transaction(fresh,Resource.LIBRARY,{it()}){it.put("phase-d/history/deleted/$deviceA","true")}
        rejected<ProtocolFailure>{GenerationRecovery(partitionA,a,store,resourceCaps,phaseD=evidence(owner)).begin(true)}
        assertNull(store.data.getValue(fresh to Resource.LIBRARY)["stage-id"])
    }
    @Test fun generationReviewBootstrapsBothDJournalsAndShowsPendingDeletionAndLocalEvidence() {
        val store=MemoryResources();val oldAccess=FakePhaseD();dReady(store)
        val mapping=MappingEngine(oldAccess,store,resourceCaps);mapping.pullPage();mapping.prepare(MappingIntent(youtube,tido,0),"old-provider",testSource{true},true)
        val history=HistoryEngine(oldAccess,store,resourceCaps,now={1000});history.delete(deviceA,true)
        val pending=mapping.pending(youtube)!!;val oldRows=store.data.getValue(partitionA to Resource.LIBRARY).toMap()
        val owner=OwnedRecoveryEvidence(localValue(listOf(ExactJson.obj("reservation" to ExactJson.text("original ownership")))))
        val a=FakePhaseD(fresh);a.handler={route,after,_->resourceResponse(when(route){
            PhaseDRoute.MAPPING_CHANGES->if(after==0L)mappingPage(listOf(MediaMapping(youtube,tido,1)),more=true)else mappingPage(listOf(MediaMapping(MediaRef("youtube","track","BBBBBBBBBBB"),null,2)))
            else->historyPage(listOf(HistoryChange(deviceA,3,null)))
        },fresh)}
        val g=GenerationRecovery(partitionA,a,store,resourceCaps,phaseD=evidence(owner));g.begin(true)
        ResourceEngine(a,store,resourceCaps).bootstrap(4);rejected<ProtocolFailure>{g.review()}
        assertFalse(g.bootstrap(1));rejected<ProtocolFailure>{g.review()};assertTrue(g.bootstrap(1))
        val review=g.review();assertTrue(review.differences.any{it.key.contains("mapping/pending/")&&it.oldIntents.isNotEmpty()});assertTrue(review.differences.any{it.key.contains("history/deleted/")})
        assertTrue(ExactJson.encode(review.localEvidence).contains("original ownership"))
        owner.replace(localValue(listOf(ExactJson.text("new ownership evidence"))));rejected<ProtocolFailure>{g.approve(review,true)}
        g.approve(g.review(),true)
        for((key,value) in oldRows)assertEquals(value,store.data.getValue(partitionA to Resource.LIBRARY)[key])
        assertTrue(StructuralJson.equal(pending,ExactJson.parse(store.data.getValue(partitionA to Resource.LIBRARY).getValue("phase-d/mapping/pending/${youtube.id}"))))
        assertTrue(store.data.getValue(fresh to Resource.LIBRARY).keys.none{it.contains("/pending/")})
    }
    @Test fun generationDigestRejectsDChangesAndMalformedSensitiveRetainedValues() {
        for(change in listOf("pending","sensitive","malformed","bad-intent")) {
            val store=MemoryResources();val a=FakePhaseD(fresh);val owner=OwnedRecoveryEvidence(localValue());val g=GenerationRecovery(partitionA,a,store,resourceCaps,phaseD=evidence(owner));g.begin(true);assertTrue(g.bootstrap(4));val review=g.review()
            store.transaction(partitionA,Resource.LIBRARY,{it()}){it.put(if(change=="bad-intent")"phase-d/mapping/pending/${youtube.id}"else"phase-d/mapping/remote/${youtube.id}",when(change){"pending"->ExactJson.encode(MediaMapping(youtube,tido,9).json());"sensitive"->"{\"accountToken\":\"synthetic-secret\"}";else->"{}"})}
            rejected<ProtocolFailure>{g.approve(review,true)};assertNull(store.data.getValue(fresh to Resource.LIBRARY)["stage-promoted"])
        }
    }
    @Test fun generationDLocalOwnerSerializesEditsAcrossFinalCommitWait() {
        val store=MemoryResources();val owner=OwnedRecoveryEvidence(localValue());val base=FakePhaseD(fresh)
        val entered=CountDownLatch(1);val resume=CountDownLatch(1);var armed=false;val order=java.util.Collections.synchronizedList(mutableListOf<String>())
        val a=object:ResourceAccess by base {override fun commit(afterWait:()->Unit,block:()->Unit){afterWait();if(armed){entered.countDown();check(resume.await(10,TimeUnit.SECONDS))};block();if(armed)order.add("commit")}}
        val g=GenerationRecovery(partitionA,a,store,resourceCaps,phaseD=evidence(owner));g.begin(true);g.bootstrap(4);val review=g.review();armed=true
        val pool=Executors.newFixedThreadPool(2)
        try {
            val promotion=pool.submit{g.approve(review,true)};assertTrue(entered.await(10,TimeUnit.SECONDS));val edit=pool.submit{owner.replace(localValue(listOf(jlong(1))));order.add("edit")}
            try{edit.get(150,TimeUnit.MILLISECONDS);fail("D local edit crossed commit fence")}catch(_:java.util.concurrent.TimeoutException){}
            resume.countDown();promotion.get(10,TimeUnit.SECONDS);edit.get(10,TimeUnit.SECONDS);assertEquals(listOf("commit","edit"),order.toList())
        }finally{resume.countDown();pool.shutdownNow()}
    }
}
