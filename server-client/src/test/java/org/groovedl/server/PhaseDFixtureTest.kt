package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class PhaseDFixtureTest {
    @Test fun fixtureProvenanceAndOpaqueMediaIdentity() {
        val manifest=fixture("phase-d/PROVENANCE.json").objectFields();assertEquals("24ba7894049c2684775121bd0989be40372f3b49",manifest.string("commit"))
        for(entry in array(manifest.required("files"))){val f=entry.objectFields();val raw=javaClass.classLoader!!.getResourceAsStream("contract/phase-d/"+f.string("path").substringAfterLast('/'))!!.readBytes()
            assertEquals(f.string("sha256"),MessageDigest.getInstance("SHA-256").digest(raw).joinToString(""){"%02x".format(it)});assertEquals(f.string("git_blob"),MessageDigest.getInstance("SHA-1").digest("blob ${raw.size}\u0000".toByteArray()+raw).joinToString(""){"%02x".format(it)})}
        val malformed=resourceCaps.extensions.getValue("media_identity").objectFields()+ ("lookup_limit" to JsonValue.Num("200.0"))
        rejected<ProtocolFailure>{MappingEngine(FakePhaseD(),MemoryResources(),resourceCaps.copy(extensions=resourceCaps.extensions+("media_identity" to JsonValue.Obj(malformed))))}
        val f=fixture("phase-d/media-identity.json").objectFields();MediaRef.parse(f.required("source")).requireSource();MediaRef.parse(f.required("target")).requireTarget()
        for(id in array(f.required("valid_ids")))MediaRef("tido","track",id.string())
        for(id in array(f.required("invalid_ids")))rejected<ProtocolFailure>{MediaRef("tido","track",id.string())}
        assertNotEquals(MediaRef("tido","track","AAAAAAAAAAA"),MediaRef("youtube","track","AAAAAAAAAAA"));assertNotEquals(MediaRef("tido","artist","ABC:xyz"),MediaRef("tido","track","ABC:xyz"))
    }
    @Test fun sharedQualificationAndLosslessBoundariesUseProductionCodecs() {
        val base=fixture("phase-d/listening-event.json").objectFields();assertTrue(StructuralJson.equal(JsonValue.Obj(base),ListeningEvent.parse(JsonValue.Obj(base)).json()))
        for(value in array(fixture("phase-d/listening-qualification.json"))){val f=value.objectFields();val event=JsonValue.Obj(base+mapOf("heard_ms" to f.required("heard_ms"),"duration_ms" to f.required("duration_ms"),"provenance" to f.required("provenance")))
            assertEquals(f.string("name"),f.bool("valid"),runCatching{ListeningEvent.parse(event)}.isSuccess)}
        for(value in array(fixture("phase-d/int64-boundaries.json"))){val f=value.objectFields();val raw=f.string("raw")
            assertEquals(f.bool("valid"),runCatching{MappingIntent.parse(ExactJson.parse("""{"source":{"provider":"youtube","kind":"track","id":"AAAAAAAAAAA"},"target":null,"base_revision":$raw}"""))}.isSuccess)
            assertEquals(f.bool("valid")&&raw!="0",runCatching{ListeningEvent.parse(JsonValue.Obj(base+("at_ms" to ExactJson.parse(raw))))}.isSuccess)
        }
        val v1=JsonValue.Obj(base-"provenance"+("qualification_version" to jlong(1)));assertTrue(StructuralJson.equal(v1,ListeningEvent.parse(v1).json()))
        rejected<ProtocolFailure>{ListeningEvent.parse(JsonValue.Obj(v1.fields+("provenance" to JsonValue.Null)))}
        rejected<ProtocolFailure>{ListeningEvent.parse(JsonValue.Obj(base-"duration_ms"))}
    }
    @Test fun sharedThreeWayFixturesIncludingMissingNullAndAtomicFields() {
        val f=fixture("phase-d/taste-preferences-v1.json").objectFields()
        for(value in array(f.required("merge_cases"))){val c=value.objectFields();val b=c.required("base");val l=c.required("local");val fields=(b.objectFields().keys+l.objectFields().keys).filter{!StructuralJson.equal(b.objectFields()[it],l.objectFields()[it])}.toSet()
            val result=TasteThreeWay.compare(b,l,c.required("remote"),fields)
            c["blocked"]?.let{assertEquals(it.string(),result.blocked)}
            c["expected"]?.let{assertTrue(StructuralJson.equal(it,result.merged))}
            c["conflicts"]?.let{assertEquals(array(it).map{it.string()}.toSet(),result.conflicts);assertNull(result.merged)}
        }
    }
    @Test fun sharedQualityCandidatesAndRetryTraces() {
        val f=fixture("phase-d/taste-preferences-v1.json").objectFields()
        for(value in array(f.required("quality_cases"))){val c=value.objectFields();val plan=PortableQuality.plan(ExactJson.obj("schema_version" to jlong(1),"quality_intent" to c.required("intent")),c.string("local"),array(c.required("manifest")).map{it.string()}.toSet(),array(c.required("supported")).map{it.string()}.toSet(),true)
            assertEquals(array(c.required("expected")).map{it.string()},plan.candidates)}
        for(value in array(f.required("retry_cases"))){val c=value.objectFields();val outcomes=array(c.required("results")).map{it.string()};var index=0
            val result=PortableQuality.resolve(PortableQualityPlan(listOf("HIRES","LOSSLESS","HIGH"),false,true)) {_:String->val status=outcomes[index++];if(status=="ok")"format" to null else null to when(status){"format_unavailable"->ResolutionFailure.FORMAT_UNAVAILABLE;"unsupported_format"->ResolutionFailure.UNSUPPORTED_FORMAT;"authentication"->ResolutionFailure.AUTHENTICATION;"network"->ResolutionFailure.NETWORK;"entitlement"->ResolutionFailure.ENTITLEMENT;"encryption"->ResolutionFailure.ENCRYPTION;else->ResolutionFailure.OTHER}}
            assertEquals(array(c.required("attempts")).map{it.string()},result.requests);assertTrue(result.requests.size<=3)
        }
    }
    @Test fun sharedProfileIdentityRulesAndRecursiveSensitiveKeys() {
        val f=fixture("phase-d/taste-preferences-v1.json").objectFields();val profile=f.required("profile")
        for(value in array(f.required("rule_cases"))){val c=value.objectFields();val credits=array(c.required("credits")).mapNotNull{v->try{val r=v.objectFields();MediaRef(r.string("provider"),r.string("kind"),r.string("id"))}catch(_:ProtocolFailure){null}}
            val result=TasteEvaluation.evaluate(profile,credits,array(c.required("genres")).map{it.string()});val e=c.required("expected").objectFields();assertEquals(e.bool("excluded"),result.excluded);assertEquals(e.long("weight").toInt(),result.ordinal)}
        for(key in array(f.required("reserved_keys"))){assertTrue(PortableMetadata.sensitive(ExactJson.obj("nested" to JsonValue.Arr(listOf(ExactJson.obj(key.string() to ExactJson.text("synthetic")))))))}
        for(container in listOf(JsonValue.Null,ExactJson.obj(),ExactJson.text("bad"))){val result=TasteEvaluation.evaluate(JsonValue.Obj(profile.objectFields()+mapOf("artist_rules" to container,"genre_rules" to container)),emptyList(),emptyList());assertEquals(0,result.ordinal);assertFalse(result.excluded)}
        assertTrue(StructuralJson.equal(JsonValue.Num("-0"),JsonValue.Num("0.0")))
    }
}
