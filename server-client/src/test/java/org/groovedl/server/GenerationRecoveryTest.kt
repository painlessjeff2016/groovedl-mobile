package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test

class GenerationRecoveryTest {
    private val fresh=partitionA.copy(generation="00000000-0000-4000-8000-000000000099")
    @Test fun retainedProductAncestryCannotBeSilentlySkippedByAnotherGeneration() {
        for(beforeBegin in listOf(true,false)){
            val store=MemoryResources();val access=FakeResourceAccess(fresh);access.handler={_,_,_->resourceResponse(page(emptyList()),fresh)}
            val g=cRecovery(partitionA,access,store,resourceCaps)
            fun mark(){store.transaction(partitionA,Resource.LIBRARY,{it()}){it.put("product-retention-review","G retained prior ancestry")}}
            if(beforeBegin){mark();val before=store.data.mapValues{it.value.toMap()};rejected<ProtocolFailure>{g.begin(true)};assertEquals(before,store.data)}
            else{g.begin(true);g.bootstrap(4);mark();rejected<ProtocolFailure>{g.review()};assertNull(store.data.getValue(fresh to Resource.LIBRARY)["stage-promoted"])}
            assertTrue(access.calls.none{!it.second.contains("/changes?after=")})
        }
    }
    @Test fun restoreWithReusedRevisionsStagesFromZeroAndNeedsApproval() {
        val s=MemoryResources();val a=FakeResourceAccess();val old=engine(a,s);old.bootstrap(4);old.prepare(Resource.FAVOURITES,approved()){true}
        a.handler={_,_,_->resourceResponse(page(listOf(fav(rev=15,title="Old"))))};old.pullPage(Resource.FAVOURITES)
        val b=FakeResourceAccess(fresh);b.handler={r,_,_->resourceResponse(page(if(r==Resource.FAVOURITES)listOf(fav(rev=1,title="Restored"))else emptyList()),fresh)}
        val recovery=cRecovery(partitionA,b,s,resourceCaps)
        rejected<ProtocolFailure>{recovery.begin(false)};recovery.begin(true)
        assertTrue(recovery.bootstrap(4));assertTrue(b.calls.all{it.second.endsWith("after=0")})
        val staged=engine(b,s);rejected<ProtocolFailure>{staged.prepare(Resource.FAVOURITES,approved()){true}}
        val review=recovery.review();assertTrue(review.differences.any{it.oldIntents.isNotEmpty()})
        rejected<ProtocolFailure>{recovery.approve(review,false)};recovery.approve(review,true)
        assertEquals(1L,staged.cursor(Resource.FAVOURITES));assertTrue(staged.retained(Resource.FAVOURITES).isEmpty())
        rejected<ResourceReset>{old.pushOne(Resource.FAVOURITES)}
        assertEquals("Old",s.data.getValue(partitionA to Resource.FAVOURITES)["remote/track:one"]!!.let{RemoteRecord.parse(Resource.FAVOURITES,ExactJson.parse(it))}.metadata.objectFields().string("title"))
    }
    @Test fun changedStagedPageInvalidatesPriorReview() {
        val s=MemoryResources();val b=FakeResourceAccess(fresh);b.handler={_,_,_->resourceResponse(page(emptyList()),fresh)}
        val g=cRecovery(partitionA,b,s,resourceCaps);g.begin(true);g.bootstrap(4);val review=g.review()
        b.handler={_,_,_->resourceResponse(page(listOf(fav())),fresh)};engine(b,s).pullPage(Resource.FAVOURITES)
        rejected<ProtocolFailure>{g.approve(review,true)}
        rejected<ProtocolFailure>{engine(b,s).prepare(Resource.FAVOURITES,approved()){true}}
    }
    @Test fun accountOrDeploymentSwitchCannotBeReconciledAsGenerationReset() {
        for(p in listOf(fresh.copy(account="foreign"),fresh.copy(deployment=deviceB),fresh.copy(origin=ServerOrigin.parse("https://other.test")),partitionA))rejected<ProtocolFailure>{cRecovery(partitionA,FakeResourceAccess(p),MemoryResources(),resourceCaps)}
    }
    @Test fun identityChangeDuringStagingAbortsWithoutPromotion() {
        val s=MemoryResources();val b=FakeResourceAccess(fresh);val g=cRecovery(partitionA,b,s,resourceCaps);g.begin(true)
        b.handler={_,_,_->resourceResponse(page(emptyList()),partitionA)}
        rejected<ResourceReset>{g.bootstrap(4)}
        assertEquals("1",s.data.getValue(fresh to Resource.LIBRARY)["stage-aborted"])
        assertNull(s.data.getValue(fresh to Resource.LIBRARY)["stage-promoted"])
    }
    @Test fun explicitAbortedRestartArchivesPartialStagingAndStartsAtZero() {
        val s=MemoryResources();val first=FakeResourceAccess(fresh)
        first.handler={_,_,_->resourceResponse(page(listOf(fav(rev=5))),fresh)}
        val attempt=cRecovery(partitionA,first,s,resourceCaps);attempt.begin(true)
        assertFalse(attempt.bootstrap(1));first.active=false
        rejected<StaleSession>{attempt.bootstrap(4)}
        val next=FakeResourceAccess(fresh);next.handler={_,_,_->resourceResponse(page(emptyList()),fresh)}
        val recovery=cRecovery(partitionA,next,s,resourceCaps)
        rejected<ProtocolFailure>{recovery.restartAborted(false)};recovery.restartAborted(true)
        assertTrue(recovery.bootstrap(4));assertTrue(next.calls.all{it.second.endsWith("after=0")})
        assertTrue(s.data.getValue(fresh to Resource.FAVOURITES).keys.any{it.startsWith("abandoned/")&&it.endsWith("remote/track:one")})
        assertNull(engine(next,s).view(Resource.FAVOURITES,"track:one").remote)
        recovery.approve(recovery.review(),true)
    }
    @Test fun changedLocalEvidenceRequiresFreshExplicitReview() {
        val s=MemoryResources();val b=FakeResourceAccess(fresh);b.handler={_,_,_->resourceResponse(page(emptyList()),fresh)};var value=ExactJson.text("before") as JsonValue
        val g=cRecovery(partitionA,b,s,resourceCaps,faultEvidence{value});g.begin(true);g.bootstrap(4);val review=g.review();value=ExactJson.text("after")
        rejected<ProtocolFailure>{g.approve(review,true)}
        g.approve(g.review(),true)
    }
    @Test fun revokedOrRestoredSessionDuringStagingAbortsWithoutPromotingOrRewritingEvidence() {
        for(managed in listOf(false,true)) {
            val store=MemoryResources();val access=FakeResourceAccess(fresh);val recovery=cRecovery(partitionA,access,store,resourceCaps)
            recovery.begin(true);assertFalse(recovery.bootstrap(1));val before=store.data.mapValues{it.value.toMap()}
            access.handler={_,_,_->if(managed)throw ServerFailure(401,"unauthorized") else resourceResponse(ExactJson.obj("error" to ExactJson.obj("code" to ExactJson.text("unauthorized"),"message" to ExactJson.text("Synchronization authentication failed."))),fresh,401)}
            if(managed)rejected<ServerFailure>{recovery.bootstrap(4)}else rejected<ResourceHttpFailure>{recovery.bootstrap(4)}
            assertEquals("1",store.data.getValue(fresh to Resource.LIBRARY)["stage-aborted"]);assertNull(store.data.getValue(fresh to Resource.LIBRARY)["stage-promoted"])
            for((scope,rows) in before)for((key,value) in rows)assertEquals(value,store.data.getValue(scope)[key])
        }
    }

    @Test fun lateFailedBootstrapCannotAbortReplacedOrPromotedStage() {
        for(promoted in listOf(false,true)) {
            val store=MemoryResources();val access=FakeResourceAccess(fresh);val recovery=cRecovery(partitionA,access,store,resourceCaps);recovery.begin(true)
            val original=store.data.getValue(fresh to Resource.LIBRARY).getValue("stage-id");val replacement=java.util.UUID.randomUUID().toString()
            access.handler={_,_,_->
                store.transaction(fresh,Resource.LIBRARY,{it()}){if(promoted)it.put("stage-promoted",original)else it.put("stage-id",replacement)}
                throw ServerFailure(401,"unauthorized")
            }
            rejected<ServerFailure>{recovery.bootstrap(1)}
            val state=store.data.getValue(fresh to Resource.LIBRARY);assertNull(state["stage-aborted"]);assertEquals(if(promoted)original else replacement,state["stage-id"])
            if(promoted)assertEquals(original,state["stage-promoted"])
        }
    }

}
