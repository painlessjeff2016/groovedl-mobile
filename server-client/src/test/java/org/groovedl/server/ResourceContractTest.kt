package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class ResourceContractTest {
    @Test fun fixtureProvenanceAndLiteralOpaqueTypes() {
        val f=fixture("phase-c/PROVENANCE.json").objectFields()
        assertEquals("24ba7894049c2684775121bd0989be40372f3b49",f.string("commit"))
        for(row in array(f.required("files"))) {
            val o=row.objectFields();val path=o.string("path");val b=javaClass.classLoader!!.getResourceAsStream("contract/phase-c/"+path.substringAfterLast('/'))!!.readBytes()
            fun hash(alg:String,raw:ByteArray)=MessageDigest.getInstance(alg).digest(raw).joinToString(""){"%02x".format(it)}
            assertEquals(o.string("sha256"),hash("SHA-256",b));assertEquals(o.string("git_blob"),hash("SHA-1",("blob ${b.size}\u0000").toByteArray()+b))
        }
        val literal=fixture("phase-c/exact-metadata.json")
        assertTrue(StructuralJson.equal(literal,ExactJson.parse(bytes(literal))))
        assertTrue(literal.objectFields().required("extension") is JsonValue.Obj)
    }
    @Test fun everySharedInt64BoundaryAppliesLosslessly() {
        for(c in array(fixture("phase-c/int64-boundaries.json"))) {
            val o=c.objectFields();val raw=o.string("raw");val good=o.bool("valid")
            if(good)assertEquals(raw.toLong(),ExactJson.int64(ExactJson.parse(raw)))else rejected<ProtocolFailure>{ExactJson.int64(ExactJson.parse(raw))}
        }
        for(raw in listOf("-0","1e0","1.0","true","null","\"1\"","9223372036854776000","9223372036854775808"))rejected<ProtocolFailure>{JournalPage.parse(Resource.FAVOURITES,ExactJson.parse("{\"changes\":[],\"cursor\":$raw,\"has_more\":false}"),0)}
        assertEquals(Long.MAX_VALUE,JournalPage.parse(Resource.FAVOURITES,page(emptyList(),Long.MAX_VALUE),Long.MAX_VALUE).cursor)
        RemoteRecord.parse(Resource.FAVOURITES,fav(rev=Long.MAX_VALUE).json())
        rejected<ProtocolFailure>{RemoteRecord.parse(Resource.FAVOURITES,fav(rev=0).json())}
    }
    @Test fun sharedExamplesAndAllResourceSuccessUnions() {
        val f=fixture("phase-c/sync-example.json").objectFields();val mutation=WireMutation.parse(array(f.required("create").objectFields().required("changes")).single())
        for(k in listOf("applied","retry","conflict"))assertEquals(1,MutationResult.parse(Resource.FAVOURITES,f.getValue(k),listOf(mutation)).size)
        assertTrue(JournalPage.parse(Resource.FAVOURITES,f.getValue("delete_page"),18).changes.single().deleted)
        for(r in Resource.entries)for(kind in r.budget.kinds) {
            val key=when(kind){"selection"->"active";"preferences"->"settings";else->if(r==Resource.SONGS)"youtube:abcdefghijk"else "test:$kind"}
            val marker=RemoteRecord(key,kind,1,false,JsonValue.Null,true)
            assertTrue(RemoteRecord.parse(r,marker.json()).quarantined)
            rejected<ProtocolFailure>{WireMutation(key,kind,1,false,JsonValue.Null).validate(r,marker)}
            if(kind !in setOf("selection","preferences"))assertTrue(RemoteRecord.parse(r,RemoteRecord(key,kind,2,true,ExactJson.obj()).json()).deleted)
        }
    }
    @Test fun metadataNullAbsentAndMarkerAreDistinct() {
        val r=fav().json().objectFields()
        rejected<ProtocolFailure>{RemoteRecord.parse(Resource.FAVOURITES,JsonValue.Obj(r-"metadata"))}
        rejected<ProtocolFailure>{RemoteRecord.parse(Resource.FAVOURITES,JsonValue.Obj(r+("metadata" to JsonValue.Null)))}
        rejected<ProtocolFailure>{RemoteRecord.parse(Resource.FAVOURITES,JsonValue.Obj(r+("quarantined" to jbool(false))))}
        rejected<ProtocolFailure>{RemoteRecord.parse(Resource.FAVOURITES,JsonValue.Obj(r+mapOf("quarantined" to jbool(true),"metadata" to JsonValue.Null,"deleted" to jbool(true))))}
        rejected<ProtocolFailure>{JournalPage.parse(Resource.FAVOURITES,ExactJson.parse("{\"changes\":[],\"cursor\":0,\"cursor\":0,\"has_more\":false}"),0)}
    }
    @Test fun utf8MetadataAndRawBodyLimitsIncludeEnvelope() {
        val base="{\"title\":\"é\",\"x\":\"\"}".toByteArray().size
        val m=ExactJson.obj("title" to ExactJson.text("é"),"x" to ExactJson.text("x".repeat(8192-base)))
        WireMutation("a","track",0,false,m).validate(Resource.FAVOURITES,null)
        rejected<ProtocolFailure>{WireMutation("a","track",0,false,JsonValue.Obj(m.fields+("x" to ExactJson.text("x".repeat(8193-base))))).validate(Resource.FAVOURITES,null)}
        assertEquals(10L,compactMetadataBytes(ExactJson.parse("{\"n\":1e0}"))) // independently measured with pinned serde_json
        val exponent=ExactJson.obj("title" to ExactJson.text("A"),"n" to JsonValue.Num("1e0"),"pad" to ExactJson.text(""))
        val padding=(8192-compactMetadataBytes(exponent)).toInt()
        val atLimit=JsonValue.Obj(exponent.fields+("pad" to ExactJson.text("x".repeat(padding))))
        assertEquals(8192L,compactMetadataBytes(atLimit));WireMutation("a","track",0,false,atLimit).validate(Resource.FAVOURITES,null)
        rejected<ProtocolFailure>{WireMutation("a","track",0,false,JsonValue.Obj(atLimit.fields+("pad" to ExactJson.text("x".repeat(padding+1))))).validate(Resource.FAVOURITES,null)}
        for(title in listOf("\u0085","\u00a0","\u2007"))rejected<ProtocolFailure>{WireMutation("a","track",0,false,ExactJson.obj("title" to ExactJson.text(title))).validate(Resource.FAVOURITES,null)}
        WireMutation("a","track",0,false,ExactJson.obj("title" to ExactJson.text("\ufeff"))).validate(Resource.FAVOURITES,null)
    }
    @Test fun playlistTenThousandDistinctOccurrencesKeepRepeatedTrackOrder() {
        val tracks=(0 until 10000).map{ExactJson.obj("id" to ExactJson.text("o$it"),"title" to ExactJson.text("Same track"),"track" to ExactJson.text("tido:1"))}
        val m=ExactJson.obj("name" to ExactJson.text("Big"),"tracks" to JsonValue.Arr(tracks))
        WireMutation("playlist:1","playlist",0,false,m).validate(Resource.LIBRARY,null)
        assertEquals("o9999",array(m.fields.getValue("tracks")).last().objectFields().string("id"))
        for(bad in listOf(tracks+tracks[0],tracks.dropLast(1)+tracks[0]))rejected<ProtocolFailure>{WireMutation("p","playlist",0,false,ExactJson.obj("name" to ExactJson.text("Big"),"tracks" to JsonValue.Arr(bad))).validate(Resource.LIBRARY,null)}
    }
    @Test fun songsNeverGuessProviderIdentityAndKindsAreClosed() {
        for(k in listOf("tido:123","youtube:short","youtube:abcdefghijk:extra"))rejected<ProtocolFailure>{Resource.SONGS.identity(k,"track")}
        rejected<ProtocolFailure>{Resource.FAVOURITES.identity("a","preferences")}
        rejected<ProtocolFailure>{Resource.LIBRARY.identity("settings","playlist")}
        rejected<ProtocolFailure>{Resource.PROFILES.identity("other","selection")}
    }
    @Test fun sensitiveMetadataIsRecursiveAndNeverRenderedInExceptions() {
        for(k in listOf("accountToken","to-ken","STREAM_URL","credentials")) {
            val m=ExactJson.obj("title" to ExactJson.text("Allowed"),"x" to JsonValue.Arr(listOf(ExactJson.obj(k to ExactJson.text("private-fixture")))))
            assertTrue(PortableMetadata.sensitive(m));val e=rejected<ProtocolFailure>{WireMutation("a","track",0,false,m).validate(Resource.FAVOURITES,null)}
            assertFalse(e.toString().contains("private-fixture"))
            val access=FakeResourceAccess();val mutation=WireMutation("a","track",0,false,m)
            rejected<ProtocolFailure>{ResourceAdapter(Resource.FAVOURITES,access,resourceCaps).push(bytes(ExactJson.obj("changes" to JsonValue.Arr(listOf(mutation.json())))),listOf(mutation))}
            assertTrue(access.calls.isEmpty())
        }
    }
    @Test fun profileAuthoringAndOpaqueDifferentialPreservation() {
        val base=ExactJson.parse("{\"schema_version\":1,\"name\":\"Before\",\"artist_rules\":[{\"future\":true}],\"genre_rules\":[],\"extension\":{\"n\":9007199254740993}}")
        val updated=JsonValue.Obj(base.objectFields()+("name" to ExactJson.text("After")))
        PortableMetadata.author(updated,true,base)
        rejected<ProtocolFailure>{PortableMetadata.author(updated,true)}
        rejected<ProtocolFailure>{PortableMetadata.author(JsonValue.Obj(updated.fields+("artist_rules" to JsonValue.Arr(emptyList()))),true,base)}
        for(bad in listOf("{}","{\"schema_version\":2}","{\"schema_version\":1,\"quality_intent\":\"HIGH\"}"))rejected<ProtocolFailure>{PortableMetadata.author(ExactJson.parse(bad),false)}
        PortableMetadata.author(ExactJson.parse("{\"schema_version\":1,\"quality_intent\":\"lossless_preferred\"}"),false)
        assertTrue(StructuralJson.equal(ExactJson.parse("{\"a\":-0,\"b\":1.00}"),ExactJson.parse("{\"b\":1e0,\"a\":0}")))
        assertFalse(StructuralJson.equal(JsonValue.Null,null))
    }
    @Test fun pageOrderingAllowsGapsAndRepeatedKeysButNotRevisions() {
        assertEquals(30L,JournalPage.parse(Resource.FAVOURITES,page(listOf(fav(rev=5),fav(rev=30))),0).cursor)
        for(a in listOf(listOf(fav(rev=5),fav(rev=5)),listOf(fav(rev=5),fav(rev=4))))rejected<ProtocolFailure>{JournalPage.parse(Resource.FAVOURITES,page(a),0)}
        rejected<ProtocolFailure>{JournalPage.parse(Resource.FAVOURITES,page(emptyList(),0,true),0)}
        rejected<ProtocolFailure>{JournalPage.parse(Resource.FAVOURITES,page(listOf(fav(rev=1))),1)}
    }
    @Test fun fullAcknowledgementMustMatchAllInputKeysAndOutcomes() {
        val sent=listOf(WireMutation("a","track",0,false,ExactJson.obj("title" to ExactJson.text("A"))),WireMutation("b","track",0,false,ExactJson.obj("title" to ExactJson.text("B"))))
        for(raw in listOf("{\"results\":[]}","{\"results\":[{\"key\":\"b\",\"status\":\"applied\",\"revision\":1},{\"key\":\"a\",\"status\":\"applied\",\"revision\":2}]}","{\"results\":[{\"key\":\"a\",\"status\":\"wat\",\"revision\":1}]}"))rejected<ProtocolFailure>{MutationResult.parse(Resource.FAVOURITES,ExactJson.parse(raw),sent)}
    }
    @Test fun sharedTasteFixturesRetainExtensionsButGuardNewAuthoring() {
        val f=fixture("phase-c/taste-preferences-v1.json").objectFields()
        PortableMetadata.author(f.required("profile"),true,f.required("profile"))
        val preferences=f.required("preferences")
        PortableMetadata.author(preferences,false,preferences)
        rejected<ProtocolFailure>{PortableMetadata.author(preferences,false)} // unknown extension is retained, not newly authored
        for(k in array(f.required("reserved_keys")))assertTrue(PortableMetadata.sensitive(ExactJson.obj(k.string() to JsonValue.Null)))
    }
    @Test fun boundedParserRejectsNodeAndNumberWorkWithoutRounding() {
        rejected<ProtocolFailure>{ExactJson.parse("[0,0,0]",3)}
        rejected<ProtocolFailure>{bytes(ExactJson.text("\ud800"))}
        val large="1e"+"9".repeat(4097)
        assertEquals(large,ExactJson.encode(ExactJson.parse(large))) // unchanged lossless local/B behavior
        rejected<ProtocolFailure>{ExactJson.parse(large,1_000_000,4096)}
        assertTrue(StructuralJson.equal(ExactJson.parse("10e9999999999999999999999999"),ExactJson.parse("1e10000000000000000000000000")))
    }
    @Test fun unknownContractAndLimitsFailClosed() {
        val f=fixture("phase-c/capabilities-response.json").objectFields()
        rejected<UnsupportedContract>{Capabilities.parse(JsonValue.Obj(f+("contract_version" to ExactJson.text("future"))))}
        val c=resourceCaps
        rejected<ProtocolFailure>{Resource.FAVOURITES.capabilities(c.copy(responseLimit=20971521))}
        rejected<ProtocolFailure>{Resource.SONGS.capabilities(c.copy(resources=c.resources+("songs" to c.resources.getValue("songs").copy(identity="tido"))))}
        assertFalse(c.mobileReady)
    }
}
