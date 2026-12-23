package org.groovedl.server

/** Durable immutable event journal/outbox. Cache hydration and derived taste are separate. */
class HistoryEngine(private val access:ResourceAccess,storage:ResourceStorage,c:Capabilities,private val now:()->Long={System.currentTimeMillis()},private val jitter:()->Long={kotlin.random.Random.nextLong(1,11)}) {
    private val s=PhaseDStorage(access,storage,"history");private val api=PhaseDApi(access,c)
    val partition get()=s.partition
    private fun remote(t:PhaseDStorage.Tx,id:String)=t.value("remote/${uuid4(id)}")?.let{HistoryChange.parse(it).also{r->need(r.id==id)}}
    private fun pending(t:PhaseDStorage.Tx,id:String)=t.value("pending/${uuid4(id)}")?.also{validateHistoryPending(it,id)}

    fun pending(id:String)=s.tx{pending(it,id)}
    fun enqueue(event:ListeningEvent,owner:ReviewedSource)=owner.withLease{valid->s.tx({need(valid())}){t->
        need(valid());need(event.version==2L)
        val existing=pending(t,event.id)
        if(existing!=null){val f=existing.objectFields();need(f.string("kind")=="append"&&StructuralJson.equal(f.required("event"),event.json()))}
        else {
            val baseline=remote(t,event.id);need(baseline==null||baseline.event!=null&&StructuralJson.equal(baseline.event.json(),event.json()))
            t.put("pending/${event.id}",ExactJson.obj("kind" to ExactJson.text("append"),"event" to event.json(),"state" to ExactJson.text(if(event.sendableAt(now()))"ready"else"invalid"),"attempts" to jlong(0),"due" to jlong(0)))
            t.bump()
        }
    }}
    /** Explicit deletion reserves even an unknown ID; never called by eviction. */
    fun delete(id:String,confirmed:Boolean)=s.tx{t->
        uuid4(id);need(confirmed)
        pending(t,id)?.let{t.put("archive/$id/${t.currentSerial()}",it)}
        t.put("pending/$id",ExactJson.obj("kind" to ExactJson.text("delete"),"state" to ExactJson.text("ready"),"attempts" to jlong(0),"due" to jlong(0)))
        // Local scoring stops immediately; immutable original B event is retained independently.
        t.put("deleted/$id",jbool(true));t.bump()
    }
    fun pullPage():Boolean {
        val ticket=s.tx{it.number("cursor") to it.currentSerial()}
        val page=try{decodedPage(api.call(PhaseDRoute.HISTORY_CHANGES,after=ticket.first),ticket.first,HistoryChange::parse){it.revision}}catch(e:ResourceReset){s.freeze();throw e}
        return s.tx{t->
            need(t.number("cursor")==ticket.first&&t.currentSerial()==ticket.second)
            for(row in page.first){
                val old=remote(t,row.id)
                // Earlier journal payloads may be scrubbed; UUID tombstones are permanent.
                if(old==null||row.revision>old.revision) {
                    need(old?.event!=null||old==null||row.event==null)
                    if(old?.event!=null&&row.event!=null)need(StructuralJson.equal(old.event.json(),row.event.json()))
                    t.put("remote/${row.id}",row.json())
                }
                if(row.event==null) {
                    t.put("deleted/${row.id}",jbool(true))
                    pending(t,row.id)?.let{pending->
                        val fields=pending.objectFields()
                        val revision=maxOf(row.revision,fields["server_revision"]?.let{ExactJson.int64(it,true)}?:0L)
                        t.put("pending/${row.id}",JsonValue.Obj(fields+mapOf("state" to ExactJson.text("deleted"),"server_revision" to jlong(revision))))
                    }
                }
            }
            t.put("cursor",jlong(page.second));t.put("bootstrap",jbool(!page.third));if(!page.third)t.raw.remove("phase-d/history/needs-pull")
            t.bump();!page.third
        }
    }
    fun recover(id:String,confirmed:Boolean)=s.tx{t->
        need(confirmed);val f=pending(t,id)!!.objectFields();need(f.string("state")=="sending")
        t.put("pending/$id",JsonValue.Obj(f+("state" to ExactJson.text(if(f.long("attempts")<5)"ready"else"stopped"))));t.bump()
    }
    fun pushOne(delete:Boolean=false) {
        val selected=s.tx{t->
            t.ready();val result=mutableListOf<Pair<String,JsonValue>>();var changed=false
            for(name in t.names("pending/")) {
                val id=name.removePrefix("pending/");val value=pending(t,id)!!;val f=value.objectFields()
                if(f.string("state")!="ready"||(f.string("kind")=="delete")!=delete)continue
                if(f.long("attempts")>=5||(f["due"]?.let{ExactJson.int64(it)}?:0L)>now()/1000)continue
                if(!delete&&!ListeningEvent.parse(f.required("event")).sendableAt(now())) {
                    t.put(name,JsonValue.Obj(f+("state" to ExactJson.text("invalid"))));changed=true;continue
                }
                val proposed=result+(id to value);if(bytes(body(proposed,delete)).size>262144||proposed.size>100)break
                result+=id to value
            }
            if(changed)t.bump();result
        }
        if(selected.isEmpty())return
        val claimed=s.tx{t->
            t.ready();selected.map{(id,value)->need(StructuralJson.equal(pending(t,id),value));val f=value.objectFields();val next=JsonValue.Obj(f+mapOf("state" to ExactJson.text("sending"),"attempts" to jlong(f.long("attempts")+1)))
                t.put("pending/$id",next);id to next}.also{t.bump()}
        }
        val raw:JsonValue;val results:List<HistoryResult>
        try {raw=api.call(if(delete)PhaseDRoute.HISTORY_DELETE else PhaseDRoute.HISTORY_APPEND,body(claimed,delete));results=HistoryResult.parse(raw,claimed.map{it.first},delete)}
        catch(e:Exception){
            if(e is ResourceReset){s.freeze();throw e}
            if(e is StaleSession||e is ExplicitActivationRequired||e is ServerFailure&&e.status in setOf(401,429))throw e
            s.tx{t->for((id,value) in claimed){need(StructuralJson.equal(pending(t,id),value));val f=value.objectFields();val due=retryDue(e,f.long("attempts"),now()/1000,jitter())
                t.put("pending/$id",JsonValue.Obj(f+mapOf("state" to ExactJson.text(if(due==null)"stopped"else"sending"),"due" to jlong(due?:0))))};t.bump()}
            throw e
        }
        s.tx{t->
            for((i,item) in claimed.withIndex()) {
                val (id,value)=item;need(StructuralJson.equal(pending(t,id),value));val result=results[i]
                t.put("pending/$id",JsonValue.Obj(value.objectFields()+mapOf("state" to ExactJson.text(if(result.status in setOf("conflict","deleted"))result.status else "acked"),"server_revision" to jlong(result.revision))))
                if(result.status=="deleted")t.put("deleted/$id",jbool(true))
            }
            t.put("needs-pull",jbool(true));t.bump()
        }
    }
    private fun body(rows:List<Pair<String,JsonValue>>,delete:Boolean)=if(delete)ExactJson.obj("event_ids" to JsonValue.Arr(rows.map{ExactJson.text(it.first)}))
        else ExactJson.obj("events" to JsonValue.Arr(rows.map{it.second.objectFields().required("event")}))
    /** Durable, including unhydrated events; never the 1000-entry scoring cache. */
    fun events():List<ListeningEvent> = s.tx{t->
        val events=linkedMapOf<String,ListeningEvent>()
        for(name in t.names("remote/")){val row=remote(t,name.removePrefix("remote/"))!!;row.event?.let{events[row.id]=it}}
        for(name in t.names("pending/")){val id=name.removePrefix("pending/");val f=pending(t,id)!!.objectFields()
            if(f.string("kind")=="append"&&f.string("state") !in setOf("conflict","deleted","invalid","stopped"))events.putIfAbsent(id,ListeningEvent.parse(f.required("event")))
        }
        events.filterKeys{t.get("deleted/$it")==null}.values.toList()
    }
}

internal fun validateHistoryPending(v:JsonValue,id:String) {
        val f=v.objectFields();need(f.string("kind") in setOf("append","delete"))
        need(f.keys==setOf("kind","state","attempts")+(if(f.string("kind")=="append")setOf("event")else emptySet())+f.keys.intersect(setOf("due","server_revision")))
        need(!PortableMetadata.sensitive(v));f["due"]?.let{ExactJson.int64(it)};f["server_revision"]?.let{ExactJson.int64(it,true)}
        if(f.string("state") in setOf("acked","conflict","deleted"))ExactJson.int64(f.required("server_revision"),true)
        if(f.string("state") in setOf("sending","acked","conflict"))need(f.long("attempts")>0)
        need(f.string("state") in setOf("ready","sending","acked","conflict","deleted","invalid","stopped"))
        need(f.long("attempts")<=5);if(f.string("kind")=="append")need(ListeningEvent.parse(f.required("event")).id==id)
}
