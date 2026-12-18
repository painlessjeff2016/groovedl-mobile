package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test

/** Responses emitted by unmodified pinned Rust tests. Headers missing in older capture helpers
 * are supplied synthetically only for codec testing; guarded captures retain their actual headers. */
class ActualResourceCaptureTest {
    @Test fun actualPinnedHttpCapturesMatchTypedSuccessAndStatusSpecificErrors() {
        val lines=javaClass.classLoader!!.getResourceAsStream("contract/phase-c/actual-http.jsonl")!!.bufferedReader().readLines()
        val provenance=fixture("phase-c/CAPTURE_PROVENANCE.json").objectFields()
        val raw=javaClass.classLoader!!.getResourceAsStream("contract/phase-c/actual-http.jsonl")!!.readBytes()
        assertEquals(provenance.string("sha256"),java.security.MessageDigest.getInstance("SHA-256").digest(raw).joinToString(""){"%02x".format(it)})
        var successes=0;var errors=0;var guarded=0
        for(line in lines) {
            val c=ExactJson.parse(line).objectFields();val path=c.string("path");val method=c.string("method");val status=c.long("status").toInt()
            val r=Resource.entries.single{path.startsWith("/api/v1/"+it.path)}
            val value=ExactJson.parse(c.string("raw"));val after=path.substringAfter("after=","0").substringBefore('&').toLongOrNull()?.coerceAtLeast(0)?:0L
            val headers=c["headers"]?.objectFields().orEmpty()
            val p=if(headers.containsKey("X-GrooveDL-Deployment"))partitionA.copy(deployment=headers.string("X-GrooveDL-Deployment"),generation=headers.string("X-GrooveDL-Generation"))else partitionA
            val a=FakeResourceAccess(p)
            val h=mapOf("Content-Type" to listOf(c.string("content_type")),"Cache-Control" to listOf("no-store"),"X-GrooveDL-Deployment" to listOf(p.deployment),"X-GrooveDL-Generation" to listOf(p.generation))+headers.mapValues{listOf(it.value.string())}
            a.handler={_,_,_->ServerResponse(status,h,c.string("raw").toByteArray())}
            val adapter=ResourceAdapter(r,a,resourceCaps)
            if(c["guarded"]==jbool(true))guarded++
            val mutations=if(method=="POST"&&status==200)array(value.objectFields().required("results")).map{x->val k=x.objectFields().string("key");val kind=when(r){Resource.PROFILES->if(k=="active")"selection"else"profile";Resource.LIBRARY->if(k=="settings")"preferences"else"playlist";else->"track"};WireMutation(k,kind,0,false,when(kind){
                "profile"->ExactJson.obj("schema_version" to jlong(1),"name" to ExactJson.text("Fixture"),"artist_rules" to JsonValue.Arr(emptyList()),"genre_rules" to JsonValue.Arr(emptyList()))
                "preferences"->ExactJson.obj("schema_version" to jlong(1))
                "selection"->ExactJson.obj("profile_key" to JsonValue.Null)
                "playlist"->ExactJson.obj("name" to ExactJson.text("Fixture"),"tracks" to JsonValue.Arr(emptyList()))
                else->if(r==Resource.SONGS)ExactJson.obj("title" to ExactJson.text("Fixture"),"youtube_id" to ExactJson.text(k.removePrefix("youtube:")))else ExactJson.obj("title" to ExactJson.text("Fixture"))
            })}else emptyList()
            val body=bytes(ExactJson.obj("changes" to JsonValue.Arr(mutations.map{it.json()})))
            fun invoke(){if(method=="POST")adapter.push(body,mutations)else if(path.substringBefore('?').endsWith("/changes"))adapter.changes(after)else adapter.list(after)}
            if(status==200){invoke();successes++}else {
                val code=value.objectFields().required("error").objectFields().string("code")
                if(status==409&&code in setOf("reset_required","account_changed"))rejected<ResourceReset>{invoke()}else rejected<ResourceHttpFailure>{invoke()}
                errors++
            }
        }
        assertTrue(successes>=30);assertTrue(errors>=60);assertTrue(guarded>=20)
    }
}
