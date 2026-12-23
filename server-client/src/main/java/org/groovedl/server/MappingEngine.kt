package org.groovedl.server

import java.util.UUID

/** Explicit one-step transport. No candidate search, playback, timer or automatic conflict retry. */
class MappingEngine(private val access:ResourceAccess,storage:ResourceStorage,c:Capabilities,private val now:()->Long={System.currentTimeMillis()/1000},private val jitter:()->Long={kotlin.random.Random.nextLong(1,11)}) {
    private val s=PhaseDStorage(access,storage,"mapping");private val api=PhaseDApi(access,c)
    val partition get()=s.partition
    private fun current(t:PhaseDStorage.Tx,source:MediaRef)=t.value("remote/${source.requireSource().id}")?.let{MediaMapping.parse(it).also{r->need(r.source==source)}}
    fun current(source:MediaRef)=s.tx{current(it,source)}
    fun pending(source:MediaRef):JsonValue?=s.tx{t->pending(t,source)}
    private fun pending(t:PhaseDStorage.Tx,source:MediaRef):JsonValue?=t.value("pending/${source.requireSource().id}")?.also{validateMappingPending(it,source)}

    fun deliverIfCurrent(source:MediaRef,revision:Long,owner:ReviewedSource,deliver:()->Unit)=owner.withLease{valid->
        s.tx({need(valid())},deliver){t->need(valid()&&(current(t,source)?.revision?:0L)==revision)}
    }
    fun lookup(sources:List<MediaRef>):List<MediaMapping?> {
        need(sources.size<=200&&sources.distinct().size==sources.size);sources.forEach{it.requireSource()}
        val f=(try{api.call(PhaseDRoute.MAPPING_LOOKUP,ExactJson.obj("sources" to JsonValue.Arr(sources.map{it.json()})))}catch(e:ResourceReset){s.freeze();throw e}).objectFields();keys(f,"items")
        val rows=array(f.required("items"));need(rows.size==sources.size)
        return rows.mapIndexed{i,v->val row=v.objectFields();keys(row,"source","mapping");need(MediaRef.parse(row.required("source"))==sources[i]);row.required("mapping").let{if(it===JsonValue.Null)null else MediaMapping.parse(it).also{m->need(m.source==sources[i])}}}
    }
    fun pullPage():Boolean {
        val ticket=s.tx{it.number("cursor") to it.currentSerial()}
        val page=try{decodedPage(api.call(PhaseDRoute.MAPPING_CHANGES,after=ticket.first),ticket.first,MediaMapping::parse){it.revision}}catch(e:ResourceReset){s.freeze();throw e}
        return s.tx{t->
            need(t.number("cursor")==ticket.first&&t.currentSerial()==ticket.second)
            for(row in page.first){val old=current(t,row.source);need(old==null||row.revision>old.revision);t.put("remote/${row.source.id}",row.json())}
            t.put("cursor",jlong(page.second));t.put("bootstrap",jbool(!page.third));if(!page.third)t.raw.remove("phase-d/mapping/needs-pull")
            t.bump();!page.third
        }
    }
    fun prepare(intent:MappingIntent,providerEpoch:String,owner:ReviewedSource,confirmed:Boolean,reviewedPending:String?=null) = owner.withLease{currentSource->
        need(confirmed&&currentSource());textLimit(ExactJson.text(providerEpoch),160)
        s.tx({need(currentSource())}){t->
            t.ready();need((current(t,intent.source)?.revision?:0L)==intent.baseRevision)
            val previous=pending(t,intent.source)
            if(previous!=null){val f=previous.objectFields();need(f.string("state") in setOf("acked","conflict","stopped")&&reviewedPending==f.string("id"));t.put("archive/${f.string("id")}",previous)}else need(reviewedPending==null)
            t.put("pending/${intent.source.id}",ExactJson.obj("id" to ExactJson.text(UUID.randomUUID().toString()),"request" to intent.json(),"provider_epoch" to ExactJson.text(providerEpoch),"state" to ExactJson.text("ready"),"attempts" to jlong(0),"due" to jlong(0)))
            t.bump()
        }
    }
    /** Explicitly abandon dispatch, not its evidence. A new assertion needs a journal refresh and review.
     * In-flight requests may still have committed remotely. Never replay with a new catalogue epoch.
     */
    fun archivePending(source:MediaRef,reviewed:JsonValue,owner:ReviewedSource,confirmed:Boolean)=owner.withLease{valid->
        need(confirmed&&valid());s.tx({need(valid())}){t->
            val row=pending(t,source)?:throw ResourceStopped();need(StructuralJson.equal(row,reviewed))
            val f=row.objectFields();need(f.string("state") in setOf("ready","sending"))
            t.put("archive/${f.string("id")}/abandoned",row)
            t.put("pending/${source.id}",JsonValue.Obj(f+("state" to ExactJson.text("stopped"))))
            t.put("needs-pull",jbool(true));t.bump()
        }
    }
    /** After uncertain outcome, explicit review can replay the SAME bytes, never a new base. */
    fun recover(source:MediaRef,providerEpoch:String,owner:ReviewedSource,confirmed:Boolean)=owner.withLease{valid->
        need(confirmed&&valid());s.tx({need(valid())}){t->
            val row=pending(t,source)!!.objectFields();need(row.string("state")=="sending"&&row.string("provider_epoch")==providerEpoch)
            t.put("pending/${source.id}",JsonValue.Obj(row+("state" to ExactJson.text(if(row.long("attempts")<5)"ready"else"stopped"))));t.bump()
        }
    }
    fun pushOne(source:MediaRef,providerEpoch:String,owner:ReviewedSource) {
        val claimed=owner.withLease{valid->s.tx({need(valid())}){t->
            t.ready();need(valid());val f=pending(t,source)!!.objectFields()
            need(f.string("state")=="ready"&&f.string("provider_epoch")==providerEpoch&&f.long("attempts")<5&&(f["due"]?.let{ExactJson.int64(it)}?:0L)<=now())
            val next=JsonValue.Obj(f+mapOf("state" to ExactJson.text("sending"),"attempts" to jlong(f.long("attempts")+1)))
            t.put("pending/${source.id}",next);t.bump();next
        }}
        val sent=MappingIntent.parse(claimed.objectFields().required("request"))
        val raw:JsonValue;val outcome:MappingOutcome
        try {raw=api.call(PhaseDRoute.MAPPING_SET,sent.json());outcome=MappingOutcome.parse(raw,sent)}
        catch(e:Exception){
            if(e is ResourceReset){s.freeze();throw e}
            if(e is StaleSession||e is ExplicitActivationRequired||e is ServerFailure&&e.status in setOf(401,429))throw e
            val due=retryDue(e,claimed.fields.long("attempts"),now(),jitter())
            s.tx{t->need(StructuralJson.equal(pending(t,source),claimed));t.put("pending/${source.id}",JsonValue.Obj(claimed.fields+mapOf("state" to ExactJson.text(if(due==null)"stopped"else"sending"),"due" to jlong(due?:0))));t.bump()}
            throw e
        }
        owner.withLease{valid->s.tx({need(valid())}){t->
            need(valid()&&StructuralJson.equal(pending(t,source),claimed))
            t.put("pending/${source.id}",JsonValue.Obj(claimed.fields+mapOf("state" to ExactJson.text(if(outcome.status=="conflict")"conflict"else"acked"),"outcome" to raw)))
            t.put("needs-pull",jbool(true));t.bump() // An acknowledgement NEVER advances cursor.
        }}
    }
}

internal fun validateMappingPending(v:JsonValue,source:MediaRef) {
        val f=v.objectFields();need(f.keys==setOf("id","request","provider_epoch","state","attempts")+f.keys.intersect(setOf("due","outcome")))
        need(!PortableMetadata.sensitive(v));uuid4(f.string("id"));need(MappingIntent.parse(f.required("request")).source==source)
        need(f.string("state") in setOf("ready","sending","acked","conflict","stopped"));need(f.long("attempts")<=5)
        textLimit(f.required("provider_epoch"),160)
        f["due"]?.let{ExactJson.int64(it)}
        if(f.string("state") in setOf("sending","acked","conflict"))need(f.long("attempts")>0)
        val outcome=f["outcome"]?.let{MappingOutcome.parse(it,MappingIntent.parse(f.required("request")))}
        when(f.string("state")){"acked"->need(outcome?.status in setOf("applied","unchanged"));"conflict"->need(outcome?.status=="conflict");"ready","sending"->need(outcome==null)}
}
