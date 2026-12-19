package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test

class GenerationRecoveryTest {
    private val fresh=partitionA.copy(generation="00000000-0000-4000-8000-000000000099")
    @Test fun restoreWithReusedRevisionsStagesFromZeroAndNeedsApproval() {
        val s=MemoryResources();val a=FakeResourceAccess();val old=engine(a,s);old.bootstrap(4);old.prepare(Resource.FAVOURITES,approved()){true}
        a.handler={_,_,_->resourceResponse(page(listOf(fav(rev=15,title="Old"))))};old.pullPage(Resource.FAVOURITES)
        val b=FakeResourceAccess(fresh);b.handler={r,_,_->resourceResponse(page(if(r==Resource.FAVOURITES)listOf(fav(rev=1,title="Restored"))else emptyList()),fresh)}
        val recovery=GenerationRecovery(partitionA,b,s,resourceCaps)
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
        val g=GenerationRecovery(partitionA,b,s,resourceCaps);g.begin(true);g.bootstrap(4);val review=g.review()
        b.handler={_,_,_->resourceResponse(page(listOf(fav())),fresh)};engine(b,s).pullPage(Resource.FAVOURITES)
        rejected<ProtocolFailure>{g.approve(review,true)}
        rejected<ProtocolFailure>{engine(b,s).prepare(Resource.FAVOURITES,approved()){true}}
    }
    @Test fun accountOrDeploymentSwitchCannotBeReconciledAsGenerationReset() {
        for(p in listOf(fresh.copy(account="foreign"),fresh.copy(deployment=deviceB),fresh.copy(origin=ServerOrigin.parse("https://other.test")),partitionA))rejected<ProtocolFailure>{GenerationRecovery(partitionA,FakeResourceAccess(p),MemoryResources(),resourceCaps)}
    }
    @Test fun identityChangeDuringStagingAbortsWithoutPromotion() {
        val s=MemoryResources();val b=FakeResourceAccess(fresh);val g=GenerationRecovery(partitionA,b,s,resourceCaps);g.begin(true)
        b.handler={_,_,_->resourceResponse(page(emptyList()),partitionA)}
        rejected<ResourceReset>{g.bootstrap(4)}
        assertEquals("1",s.data.getValue(fresh to Resource.LIBRARY)["stage-aborted"])
        assertNull(s.data.getValue(fresh to Resource.LIBRARY)["stage-promoted"])
    }
    @Test fun explicitAbortedRestartArchivesPartialStagingAndStartsAtZero() {
        val s=MemoryResources();val first=FakeResourceAccess(fresh)
        first.handler={_,_,_->resourceResponse(page(listOf(fav(rev=5))),fresh)}
        val attempt=GenerationRecovery(partitionA,first,s,resourceCaps);attempt.begin(true)
        assertFalse(attempt.bootstrap(1));first.active=false
        rejected<StaleSession>{attempt.bootstrap(4)}
        val next=FakeResourceAccess(fresh);next.handler={_,_,_->resourceResponse(page(emptyList()),fresh)}
        val recovery=GenerationRecovery(partitionA,next,s,resourceCaps)
        rejected<ProtocolFailure>{recovery.restartAborted(false)};recovery.restartAborted(true)
        assertTrue(recovery.bootstrap(4));assertTrue(next.calls.all{it.second.endsWith("after=0")})
        assertTrue(s.data.getValue(fresh to Resource.FAVOURITES).keys.any{it.startsWith("abandoned/")&&it.endsWith("remote/track:one")})
        assertNull(engine(next,s).view(Resource.FAVOURITES,"track:one").remote)
        recovery.approve(recovery.review(),true)
    }
    @Test fun changedLocalEvidenceRequiresFreshExplicitReview() {
        val s=MemoryResources();val b=FakeResourceAccess(fresh);b.handler={_,_,_->resourceResponse(page(emptyList()),fresh)};var value=ExactJson.text("before") as JsonValue
        val g=GenerationRecovery(partitionA,b,s,resourceCaps,faultEvidence{value});g.begin(true);g.bootstrap(4);val review=g.review();value=ExactJson.text("after")
        rejected<ProtocolFailure>{g.approve(review,true)}
        g.approve(g.review(),true)
    }
}
