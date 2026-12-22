package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class PhaseDActualCaptureTest {
    @Test fun all360ActualPinnedResponsesUseProductionCodecsAndStaticErrors() {
        val raw=javaClass.classLoader!!.getResourceAsStream("contract/phase-d/actual-http.jsonl")!!.readBytes()
        val provenance=fixture("phase-d/CAPTURE_PROVENANCE.json").objectFields()
        assertEquals(provenance.string("sha256"),MessageDigest.getInstance("SHA-256").digest(raw).joinToString(""){"%02x".format(it)})
        var successes=0;var failures=0;var guarded=0
        for(line in raw.toString(Charsets.UTF_8).lineSequence().filter{it.isNotBlank()}) {
            val c=ExactJson.parse(line).objectFields();val path=c.string("path");val route=PhaseDRoute.entries.single{it.path==path.substringBefore('?')}
            val status=c.long("status").toInt();val value=ExactJson.parse(c.string("raw"));val h=c["headers"]?.objectFields().orEmpty()
            val p=if("X-GrooveDL-Deployment" in h)partitionA.copy(deployment=h.string("X-GrooveDL-Deployment"),generation=h.string("X-GrooveDL-Generation"))else partitionA
            val access=FakePhaseD(p);val headers=mapOf("Content-Type" to listOf(c.string("content_type")),"Cache-Control" to listOf("no-store"),"X-GrooveDL-Deployment" to listOf(p.deployment),"X-GrooveDL-Generation" to listOf(p.generation))+h.mapValues{listOf(it.value.string())}
            val response=ServerResponse(status,headers,c.string("raw").toByteArray())
            if(c["guarded"]==jbool(true))guarded++
            if(status!=200){val code=value.objectFields().required("error").objectFields().string("code");if(status==409&&code in setOf("account_changed","reset_required"))rejected<ResourceReset>{guardedResourceJson(access,p,response)}else rejected<ResourceHttpFailure>{guardedResourceJson(access,p,response)};failures++;continue}
            guardedResourceJson(access,p,response)
            val after=path.substringAfter("after=","0").substringBefore('&').toLong()
            when(route) {
                PhaseDRoute.MAPPING_SET->{val f=value.objectFields();val row=(f["mapping"]?:f["current"]).let{if(it==null||it===JsonValue.Null)null else MediaMapping.parse(it)};MappingOutcome.parse(value,MappingIntent(row?.source?:youtube,if(f.string("status")=="conflict")null else row!!.target,0))}
                PhaseDRoute.MAPPING_LOOKUP->{val rows=array(value.objectFields().required("items"));for(item in rows){val f=item.objectFields();keys(f,"source","mapping");val source=MediaRef.parse(f.required("source")).requireSource();if(f.required("mapping")!==JsonValue.Null)assertEquals(source,MediaMapping.parse(f.required("mapping")).source)}}
                PhaseDRoute.MAPPING_CHANGES->decodedPage(value,after,MediaMapping::parse){it.revision}
                PhaseDRoute.HISTORY_APPEND,PhaseDRoute.HISTORY_DELETE->{val ids=array(value.objectFields().required("results")).map{it.objectFields().string("event_id")};HistoryResult.parse(value,ids,route==PhaseDRoute.HISTORY_DELETE)}
                PhaseDRoute.HISTORY_CHANGES->decodedPage(value,after,HistoryChange::parse){it.revision}
                PhaseDRoute.SANITIZE->parseSanitizeAcknowledgement(value,0)
                PhaseDRoute.EXPORT->TastePrivacy.validateExport(value)
            }
            successes++
        }
        assertEquals(360,successes+failures);assertTrue(successes>200);assertTrue(failures>50);assertEquals(provenance.long("guarded").toInt(),guarded)
    }
}
