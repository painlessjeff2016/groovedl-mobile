package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test

class PhaseDPrivacyTest {
    private fun exported():JsonValue=ExactJson.obj("format" to ExactJson.text("groovedl-personal-export"),"format_version" to jlong(2),"exported_at" to ExactJson.text("synthetic"),"favourites" to JsonValue.Arr(emptyList()),"profiles" to JsonValue.Arr(listOf(RemoteRecord("profile:1","profile",1,false,JsonValue.Null,true).json())),"library" to JsonValue.Arr(emptyList()),"songs" to JsonValue.Arr(emptyList()),"media_mappings" to JsonValue.Arr(emptyList()),"listening_history" to JsonValue.Arr(emptyList()))
    @Test fun sanitizeRequiresCurrentEligibleMarkerLiteralConfirmationAndNoAutomaticReplay() {
        val a=FakePhaseD();val s=MemoryResources();dReady(s);val marker=RemoteRecord("profile:1","profile",7,false,JsonValue.Null,true)
        s.transaction(partitionA,Resource.PROFILES,{it()}){it.put("remote/${marker.key}",ExactJson.encode(marker.json()))}
        val p=TastePrivacy(a,s,resourceCaps);val review=p.reviewSanitize(Resource.PROFILES,marker.key)
        rejected<ProtocolFailure>{p.sanitize(review,false)};assertTrue(a.calls.isEmpty())
        a.handler={r,_,body->assertEquals(PhaseDRoute.SANITIZE,r);val f=ExactJson.parse(body!!).objectFields();assertEquals(setOf("resource","key","base_revision","confirmed"),f.keys);assertEquals(jbool(true),f.required("confirmed"));throw TransportFailure()}
        rejected<TransportFailure>{p.sanitize(review,true)};rejected<ProtocolFailure>{p.sanitize(review,true)}
        rejected<ProtocolFailure>{p.reviewSanitize(Resource.PROFILES,marker.key)};assertEquals(1,a.calls.size)
        assertTrue(engine(FakeResourceAccess(),s).view(Resource.PROFILES,marker.key).remote!!.quarantined)
    }
    @Test fun exportMarkerProjectionAndSensitiveCurrentOrHistoricalDraftsFailClosed() {
        val a=FakePhaseD();val s=MemoryResources();dReady(s);val p=TastePrivacy(a,s,resourceCaps);a.handler={_,_,_->resourceResponse(exported())}
        val local=OwnedRecoveryEvidence(JsonValue.Null)
        val drafts=object:AccountDraftEvidence {override val partition=partitionA;override fun <T> withLease(block:(()->JsonValue)->T)=local.withLease(block)}
        var delivered=0;p.export(exportEvidence(drafts)){TastePrivacy.validateExport(ExactJson.parse(it));delivered++};assertEquals(1,delivered)
        local.replace(ExactJson.obj("archive" to ExactJson.obj("accountToken" to ExactJson.text("synthetic"))))
        rejected<ProtocolFailure>{p.export(exportEvidence(drafts)){fail("Sensitive draft delivered")}}
        a.handler={_,_,_->resourceResponse(JsonValue.Obj(exported().objectFields()+("format_version" to jlong(1))))}
        rejected<ProtocolFailure>{p.export(exportEvidence(drafts)){fail()}}
    }
    @Test fun staleServerOrDraftAccountNeverDeliversExportAndUnknownHeadersStop() {
        for(change in listOf("auth","draft","header")) {
            val a=FakePhaseD();val s=MemoryResources();dReady(s);val p=TastePrivacy(a,s,resourceCaps);var owner=partitionA
            val drafts=object:AccountDraftEvidence {override val partition get()=owner;override fun <T> withLease(block:(()->JsonValue)->T):T=block{JsonValue.Null}}
            a.handler={_,_,_->when(change){"auth"->{a.active=false;resourceResponse(exported())};"draft"->{owner=owner.copy(account="other");resourceResponse(exported())};else->resourceResponse(exported(),partitionA.copy(generation=deviceB))}}
            assertTrue(runCatching{p.export(exportEvidence(drafts)){fail("Stale export delivered")}}.isFailure)
        }
    }
    @Test fun actualManagedRouteHeadersAreScopedAndPublicFactoryRemainsClosed() {
        val server=SyntheticServer();val vault=AtomicCredentialVault(MemoryBlob(),TestCipher());val m=ServerSessionManager(vault,server);m.login(origin,deployment,true,input)
        val a=m.isolatedResourceAccess();server.hook={r->if(r.path.substringBefore('?') in PhaseDRoute.entries.map{it.path})resourceResponse(exported())else null}
        for(route in PhaseDRoute.entries){a.exchangeD(route,if(route.name.endsWith("CHANGES"))0 else null,if(route.method=="POST")"{}".toByteArray()else null)
            val r=server.calls.last();assertEquals(if(route.accountAssertion)partitionA.account else null,r.headers["X-GrooveDL-Account"]);assertEquals(partitionA.deployment,r.headers["X-GrooveDL-Deployment"]);assertEquals(partitionA.generation,r.headers["X-GrooveDL-Generation"]);assertFalse(r.headers.containsKey("Cookie"))}
        assertFalse(m.liveSynchronizationAllowed);rejected<LiveSynchronizationDisabled>{m.resourceAccess()}
    }
    @Test fun conversionOpaqueRulesAndSelectionPreserveExactOriginalMetadata() {
        val f=fixture("phase-d/taste-preferences-v1.json").objectFields();val old=f.required("legacy_profile");val next=LegacyTasteConversion.build(old,true,true)
        for((k,v) in old.objectFields())assertTrue(StructuralJson.equal(v,next.objectFields()[k]))
        val base=RemoteRecord("profile:1","profile",9,false,old);WireMutation(base.key,base.kind,9,false,next,true).validate(Resource.PROFILES,base)
        rejected<ProtocolFailure>{WireMutation(base.key,base.kind,9,false,next).validate(Resource.PROFILES,base)}
        val preferences=LegacyTasteConversion.build(f.required("legacy_preferences"),false,true).objectFields();assertNull(preferences["quality_intent"]);assertEquals("atmos",preferences.string("quality"))
        val selection=ExactJson.obj("profile_key" to ExactJson.text("profile:1"),"opaque" to JsonValue.Arr(listOf(JsonValue.Num("9007199254740993"))))
        val cleared=TasteEvaluation.selection(selection,null).objectFields();assertSame(JsonValue.Null,cleared.required("profile_key"));assertTrue(StructuralJson.equal(selection.fields["opaque"],cleared["opaque"]))
        val profile=f.required("profile").objectFields();val opaque=ExactJson.obj("future_rule" to jbool(true));val retained=JsonValue.Obj(profile+("artist_rules" to JsonValue.Arr(array(profile.required("artist_rules"))+listOf(opaque,opaque))))
        PortableMetadata.author(JsonValue.Obj(retained.fields+("notes" to ExactJson.text("changed"))),true,retained)
        rejected<ProtocolFailure>{PortableMetadata.author(JsonValue.Obj(retained.fields+("artist_rules" to profile.required("artist_rules"))),true,retained)}
    }
    @Test fun finalExportDeliveryRetainsDraftOwnerAcrossUnchangedVaultWait() {
        val server=SyntheticServer();val vault=AtomicCredentialVault(MemoryBlob(),TestCipher());val m=ServerSessionManager(vault,server);m.login(origin,deployment,true,input)
        val managed=m.isolatedResourceAccess();val checked=java.util.concurrent.CountDownLatch(1);val resume=java.util.concurrent.CountDownLatch(1);val held=java.util.concurrent.CountDownLatch(1);val release=java.util.concurrent.CountDownLatch(1)
        val access=object:ResourceAccess by managed {override fun commit(afterWait:()->Unit,block:()->Unit)=managed.commit({afterWait();checked.countDown();check(resume.await(10,java.util.concurrent.TimeUnit.SECONDS))},block)}
        server.hook={r->if(r.path==PhaseDRoute.EXPORT.path)resourceResponse(exported())else null}
        val local=OwnedRecoveryEvidence(ExactJson.obj("safe" to ExactJson.text("before")))
        val drafts=object:AccountDraftEvidence {override val partition=partitionA;override fun <T> withLease(block:(()->JsonValue)->T)=local.withLease(block)}
        val p=TastePrivacy(access,MemoryResources(),resourceCaps);val order=java.util.Collections.synchronizedList(mutableListOf<String>())
        val pool=java.util.concurrent.Executors.newFixedThreadPool(3)
        try {
            val export=pool.submit{p.export(exportEvidence(drafts)){order.add("delivered")}};assertTrue(checked.await(10,java.util.concurrent.TimeUnit.SECONDS))
            val holder=pool.submit{vault.withRevision(1){held.countDown();check(release.await(10,java.util.concurrent.TimeUnit.SECONDS))}};assertTrue(held.await(10,java.util.concurrent.TimeUnit.SECONDS));resume.countDown()
            val edit=pool.submit{local.replace(ExactJson.obj("accountToken" to ExactJson.text("synthetic")));order.add("edited")}
            try{edit.get(150,java.util.concurrent.TimeUnit.MILLISECONDS);fail("Draft edit crossed export lease")}catch(_:java.util.concurrent.TimeoutException){}
            release.countDown();holder.get(10,java.util.concurrent.TimeUnit.SECONDS);export.get(10,java.util.concurrent.TimeUnit.SECONDS);edit.get(10,java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(listOf("delivered","edited"),order.toList());assertEquals(1L,vault.header().revision)
            rejected<ProtocolFailure>{p.export(exportEvidence(drafts)){fail("Sensitive post-edit export")}}
        }finally{release.countDown();resume.countDown();pool.shutdownNow()}
    }

}
