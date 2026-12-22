package org.groovedl.server

import java.util.UUID

/** Explicitly reviewed resource projection; no automatic provider/B-row conversion exists. */
class ApprovedResourceIntent(val operation:String,val sourceRevision:Long,val key:String,val kind:String,val deleted:Boolean,val metadata:JsonValue,val sourceOperation:String=operation,val convertLegacy:Boolean=false) {
    override fun toString()="[approved local intent]"
    fun json():JsonValue {val f=ExactJson.obj("operation" to ExactJson.text(operation),"source_operation" to ExactJson.text(sourceOperation),"source_revision" to jlong(sourceRevision),"key" to ExactJson.text(key),"kind" to ExactJson.text(kind),"deleted" to jbool(deleted),"metadata" to metadata);return if(convertLegacy)JsonValue.Obj(f.fields+("convert_legacy" to jbool(true)))else f}
}
class ResourceView(val remote:RemoteRecord?,val intents:List<JsonValue>) {override fun toString()="[resource view]"}
class PreparedBatch internal constructor(val resource:Resource,internal val operations:List<String>,internal val mutations:List<WireMutation>,internal val body:ByteArray) {override fun toString()="[prepared batch]"}
enum class PushProgress { EMPTY, ACKNOWLEDGED, RETRY_LATER, SPLIT, STOPPED }

/** No timer/worker/application hook. Calls are synchronous and only use an injected, pinned access. */
class ResourceEngine(private val access:ResourceAccess,private val storage:ResourceStorage,private val capabilities:Capabilities,
                     private val nowSeconds:()->Long={System.currentTimeMillis()/1000},private val jitter:()->Long={kotlin.random.Random.nextLong(1,11)}) {
    private val p=access.partition
    init {PartitionKey.parse(p.json());Resource.entries.forEach{it.capabilities(capabilities)}}
    val partition:PartitionKey get()=p
    private fun <T> tx(r:Resource,finalCheck:()->Unit={},work:(ResourceTransaction)->T):T {
        access.check();if(access.partition!=p)throw ResourceReset()
        return storage.transaction(p,r,{commit->access.check();access.commit({if(access.partition!=p)throw ResourceReset();finalCheck()},commit)}){t->
            access.check();if(t.get("frozen")!=null)throw ResourceReset();work(t)
        }
    }
    private fun freeze() {
        access.freeze()
        // Only append the captured OLD partition's frozen marker. No credential or new pin is used.
        for(r in Resource.entries)storage.transaction(p,r,{it()}){it.put("frozen","1")}
    }
    private fun adapter(r:Resource)=ResourceAdapter(r,access,capabilities)
    private fun long(t:ResourceTransaction,k:String)=resourceLong(t,k)
    private fun record(t:ResourceTransaction,r:Resource,k:String)=retainedRemote(t,r,"remote/$k")
    fun cursor(r:Resource):Long=tx(r){long(it,"cursor")}
    fun view(r:Resource,key:String):ResourceView=tx(r){t->ResourceView(record(t,r,key),t.names("wire/").mapNotNull{n->val v=retainedWire(t,r,n);v.takeIf{it.objectFields().required("mutation").objectFields().string("key")==key}})}
    fun bootstrapComplete():Boolean=tx(Resource.LIBRARY){bootstrapReady(it,p)}
    fun pullPage(r:Resource):Boolean {
        val ticket=tx(r){Triple(long(it,"cursor"),long(it,"serial"),long(it,"refresh-epoch"))}
        val page=try{adapter(r).changes(ticket.first)}catch(e:ResourceReset){freeze();throw e}
        access.check()
        return tx(r){t->
            need(long(t,"cursor")==ticket.first&&long(t,"serial")==ticket.second&&long(t,"refresh-epoch")==ticket.third)
            for(v in page.changes) {
                val previous=record(t,r,v.key)
                need(previous==null||v.revision>previous.revision&&v.kind==previous.kind)
                t.put("remote/${v.key}",ExactJson.encode(v.json()))
            }
            t.put("cursor",page.cursor.toString());t.put("serial",Math.addExact(ticket.second,1).toString())
            if(page.more)t.put("bootstrap","0")else{t.put("bootstrap","1");t.remove("needs-pull")}
            !page.more
        }
    }
    /** First bootstrap every journal from zero. Caller bounds work/time; there is no collection cap. */
    fun bootstrap(maxPages:Int):Boolean {
        need(maxPages>0);var pages=0
        for(r in Resource.entries) {
            while(tx(r){it.get("bootstrap")!="1"||it.get("needs-pull")!=null}) {
                if(pages++==maxPages)return false
                pullPage(r)
            }
        }
        return bootstrapComplete()
    }
    /** Hold the source owner through storage/vault waits AND native commit, not just validation. */
    fun prepare(r:Resource,intent:ApprovedResourceIntent,source:ReviewedSource,expectedBase:JsonValue?=null) = source.withLease { reviewedSource ->
        uuid4(intent.operation);uuid4(intent.sourceOperation);need(intent.sourceRevision>0);need(reviewedSource());need(bootstrapComplete())
        tx(r,{need(reviewedSource())}){t->
            requireResourceAdmission(t,p);need(reviewedSource())
            if(expectedBase!=null)need(StructuralJson.equal(record(t,r,intent.key)?.json()?:JsonValue.Null,expectedBase))
            prepareInTransaction(t,r,intent)
        }
    }
    private fun prepareInTransaction(t:ResourceTransaction,r:Resource,supplied:ApprovedResourceIntent) {
            // Detach from caller-owned maps/lists before validation and durable serialization.
            val intent=ApprovedResourceIntent(supplied.operation,supplied.sourceRevision,supplied.key,supplied.kind,supplied.deleted,
                ExactJson.parse(bytes(supplied.metadata),1_000_000,4096),supplied.sourceOperation,supplied.convertLegacy)
            val mapping="source/${intent.sourceOperation}/${intent.key}"
            val mapped=t.get(mapping);need(mapped==null||mapped==intent.operation)
            val name="wire/${intent.operation}";val existing=t.get(name)
            if(existing!=null){need(StructuralJson.equal(retainedWire(t,r,name).objectFields().required("intent"),intent.json()));return}
            need(t.names("wire/").none { name->
                val other=retainedWire(t,r,name).objectFields()
                other.required("mutation").objectFields().string("key")==intent.key&&other.string("state")!="acked"&&other["resolved_by"]==null
            })
            val base=record(t,r,intent.key)
            val mutation=WireMutation(intent.key,intent.kind,base?.revision?:0L,intent.deleted,intent.metadata,intent.convertLegacy)
            mutation.validate(r,base)
            ExactJson.parse(bytes(mutation.json()),1_000_000,4096) // C budgets never change the B parser defaults.
            if(intent.kind=="selection") {
                val selected=intent.metadata.objectFields().required("profile_key")
                if(selected!==JsonValue.Null){val target=record(t,r,selected.string());need(target!=null&&!target.deleted&&!target.quarantined&&target.kind=="profile")}
            }
            val wire=ExactJson.obj("intent" to intent.json(),"mutation" to mutation.json(),"base" to (base?.json()?:JsonValue.Null),
                "state" to ExactJson.text("ready"),"attempts" to jlong(0),"due" to jlong(0),"server" to JsonValue.Null)
            need(bytes(ExactJson.obj("changes" to JsonValue.Arr(listOf(mutation.json())))).size<=r.budget.requestBytes)
            t.put(name,ExactJson.encode(wire));t.put(mapping,intent.operation)
    }
    /** An explicit NEW reviewed edit after conflict; no retry-time merging or implicit rebase. */
    fun reconcile(r:Resource,previousOperation:String,newIntent:ApprovedResourceIntent,reviewedRemote:JsonValue,
                  confirmed:Boolean,source:ReviewedSource) = source.withLease { reviewedSource ->
        need(confirmed&&reviewedSource());need(bootstrapComplete())
        uuid4(newIntent.operation);uuid4(newIntent.sourceOperation);need(newIntent.sourceRevision>0)
        tx(r,{need(reviewedSource())}){t->
            requireResourceAdmission(t,p);need(reviewedSource())
            val previous=retainedWire(t,r,"wire/$previousOperation").objectFields()
            need(previous.string("state")=="conflict")
            if(previous["resolved_by"]!=null){need(previous.string("resolved_by")==newIntent.operation);prepareInTransaction(t,r,newIntent);return@tx}
            need(previous.required("mutation").objectFields().string("key")==newIntent.key)
            val current=record(t,r,newIntent.key)?.json()?:JsonValue.Null
            need(StructuralJson.equal(current,reviewedRemote))
            // Both changes commit together; failure leaves the prior conflict untouched.
            t.put("wire/$previousOperation",ExactJson.encode(JsonValue.Obj(previous+("resolved_by" to ExactJson.text(newIntent.operation)))))
            prepareInTransaction(t,r,newIntent)
        }
    }
    private fun batch(r:Resource):PreparedBatch?=tx(r){t->
        requireResourceAdmission(t,p)
        fun names(raw:String)=array(ExactJson.parse(raw)).map{it.string()}
        fun encoded(ops:List<String>)=ExactJson.encode(JsonValue.Arr(ops.map{ExactJson.text(it)}))
        fun choose():PreparedBatch? {
        var ops=t.get("retry-batch")?.let(::names)
        if(ops==null) {
            val queue=t.get("batch-queue")?.let{array(ExactJson.parse(it)).map{v->array(v).map{it.string()}}}.orEmpty()
            if(queue.isNotEmpty()) {
                ops=queue.first()
                t.put("batch-queue",ExactJson.encode(JsonValue.Arr(queue.drop(1).map{group->JsonValue.Arr(group.map{ExactJson.text(it)})})))
            }else {
                val selected=mutableListOf<String>();val mutations=mutableListOf<WireMutation>();val used=mutableSetOf<String>()
                for(n in t.names("wire/")) {
                    val o=retainedWire(t,r,n).objectFields()
                    if(o.string("state")!="ready"||o.long("due")>nowSeconds())continue
                    if(o.long("attempts")>=5){t.put(n,ExactJson.encode(JsonValue.Obj(o+("state" to ExactJson.text("stopped")))));continue}
                    val m=WireMutation.parse(o.required("mutation"));if(!used.add(m.key))continue
                    val next=bytes(ExactJson.obj("changes" to JsonValue.Arr((mutations+m).map{it.json()})))
                    if(next.size>r.budget.requestBytes||selected.size==r.budget.mutations.toInt())break
                    selected+=n.removePrefix("wire/");mutations+=m
                }
                ops=selected
            }
            if(ops.isNotEmpty())t.put("retry-batch",encoded(ops))
        }
        if(ops.isEmpty())return null
        val rows=ops.map{retainedWire(t,r,"wire/$it").objectFields()}
        if(rows.all{it.string("state")=="stopped"}){t.remove("retry-batch");return choose()}
        if(rows.any{it.string("state")!="ready"||it.long("due")>nowSeconds()})return null
        val mutations=rows.map{row->
            val mutation=WireMutation.parse(row.required("mutation"))
            val base=row.required("base").let{if(it===JsonValue.Null)null else RemoteRecord.parse(r,it)}
            mutation.validate(r,base) // Revalidate retained state against its FROZEN base, never live rows.
            mutation
        }
        return PreparedBatch(r,ops,mutations,bytes(ExactJson.obj("changes" to JsonValue.Arr(mutations.map{it.json()}))))
        }
        choose()
    }
    fun pushOne(r:Resource):PushProgress {
        need(bootstrapComplete())
        val b=batch(r)?:return PushProgress.EMPTY
        // Claim durably BEFORE send. In-flight state also survives response loss/process death.
        val requestId=UUID.randomUUID().toString()
        tx(r){t->
            requireResourceAdmission(t,p)
            for((i,op) in b.operations.withIndex()) {
                val n="wire/$op";val o=retainedWire(t,r,n).objectFields()
                need(o.string("state")=="ready"&&StructuralJson.equal(o.required("mutation"),b.mutations[i].json()))
                t.put(n,ExactJson.encode(JsonValue.Obj(o+mapOf("state" to ExactJson.text("sending"),"request" to ExactJson.text(requestId),"attempts" to jlong(Math.addExact(o.long("attempts"),1))))))
            }
            t.put("in-flight",requestId);t.put("refresh-epoch",Math.addExact(long(t,"refresh-epoch"),1).toString())
        }
        val results=try{adapter(r).push(b.body,b.mutations)}catch(e:ResourceReset){freeze();throw e}
        catch(e:Exception){
            if(e is StaleSession||e is ExplicitActivationRequired||e is ServerFailure&&e.status in setOf(401,429)||e is ResourceHttpFailure&&e.status==401)throw e
            val status=(e as? ResourceHttpFailure)?.status
            val split=status in setOf(413,507)&&b.operations.size>1
            val retry=e is TransportFailure || status==429 || status in 500..599 && status!=507
            tx(r){t->
                need(t.get("in-flight")==requestId)
                t.remove("in-flight");t.put("refresh-epoch",Math.addExact(long(t,"refresh-epoch"),1).toString())
                if(split) {
                    val middle=(b.operations.size/2).coerceAtLeast(1)
                    val groups=listOf(b.operations.take(middle),b.operations.drop(middle))
                    val queued=t.get("batch-queue")?.let{array(ExactJson.parse(it))}.orEmpty()
                    t.put("batch-queue",ExactJson.encode(JsonValue.Arr(groups.map{group->JsonValue.Arr(group.map{ExactJson.text(it)})}+queued)))
                    t.remove("retry-batch")
                }
                for(op in b.operations){val n="wire/$op";val o=retainedWire(t,r,n).objectFields();need(o.string("request")==requestId&&o.string("state")=="sending")
                    val attempts=o.long("attempts");val delay=if(status==429)(e as ResourceHttpFailure).retrySeconds?:300 else (1L shl attempts.toInt().coerceAtMost(8))
                    val j=jitter();need(j in 1..10)
                    val ready=split||retry&&attempts<5
                    t.put(n,ExactJson.encode(JsonValue.Obj(o+mapOf("state" to ExactJson.text(if(ready)"ready"else"stopped"),"due" to jlong(if(split)0 else RetryAfter.add(nowSeconds(),RetryAfter.add(delay,j)))))))
                }
            }
            return if(split)PushProgress.SPLIT else if(retry)PushProgress.RETRY_LATER else PushProgress.STOPPED
        }
        tx(r){t->
            // Parse/validate the complete response before entering this transaction.
            for((i,op) in b.operations.withIndex()) {
                val n="wire/$op";val o=retainedWire(t,r,n).objectFields()
                need(o.string("request")==requestId&&o.string("state")=="sending"&&StructuralJson.equal(o.required("mutation"),b.mutations[i].json()))
                val result=results[i]
                val evidence=if(result.status=="conflict")result.current?.json()?:JsonValue.Null else jlong(result.revision!!)
                t.put(n,ExactJson.encode(JsonValue.Obj(o+mapOf("state" to ExactJson.text(if(result.status=="conflict")"conflict"else"acked"),"server" to evidence))))
            }
            need(t.get("in-flight")==requestId)
            t.remove("in-flight");t.put("refresh-epoch",Math.addExact(long(t,"refresh-epoch"),1).toString())
            t.remove("retry-batch")
            t.put("needs-pull","1") // Push revisions are NEVER cursors. Re-pull even for unchanged/conflict.
        }
        return PushProgress.ACKNOWLEDGED
    }
    /** Explicit restart action after verifying the same captured partition, never unattended. */
    fun recoverInterrupted(r:Resource,confirmed:Boolean) {
        need(confirmed)
        tx(r){t->
            t.remove("in-flight");t.put("refresh-epoch",Math.addExact(long(t,"refresh-epoch"),1).toString())
            for(n in t.names("wire/")){val o=retainedWire(t,r,n).objectFields();if(o.string("state")=="sending"){
            val next=if(o.long("attempts")<5)"ready"else"stopped"
            t.put(n,ExactJson.encode(JsonValue.Obj(o+ ("state" to ExactJson.text(next)))))
        }}}
    }
    /** Durable conflicts are inspectable; reconciliation is a NEW explicit intent, never retry. */
    fun retained(r:Resource):List<JsonValue> = tx(r){t->t.names("wire/").map{retainedWire(t,r,it)}}
}
