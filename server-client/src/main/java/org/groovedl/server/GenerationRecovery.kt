package org.groovedl.server

import java.security.MessageDigest
import java.util.UUID

class RecoveryDifference(val resource:Resource,val key:String,val oldRemote:JsonValue?,val oldIntents:List<JsonValue>,val newRemote:JsonValue?,val namespace:String="resource") {override fun toString()="[recovery difference]"}
class RecoveryReview internal constructor(internal val digest:String,internal val version:Long,internal val oldVersion:Long,
    internal val stage:String,internal val evidence:JsonValue,val differences:List<RecoveryDifference>) {val localEvidence:JsonValue get()=ExactJson.parse(bytes(evidence),1_000_000,4096)
    val productEvidenceKeys:List<String> get()=differences.filter{it.namespace=="phase-f"}.map{it.key}.sorted()
    override fun toString()="[generation recovery review]"}
/** All old/new resource namespaces share one writer snapshot. Promotion never reissues old intent. */
class GenerationRecovery(private val old:PartitionKey,private val access:ResourceAccess,private val store:ResourceStorage,
                         private val capabilities:Capabilities,private val localEvidence:RecoveryEvidence=EmptyRecoveryEvidence,private val phaseD:GenerationLocalEvidence?=null) {
    private val fresh=access.partition
    @Volatile private var stageSeen:String?=null
    init {
        PartitionKey.parse(old.json());PartitionKey.parse(fresh.json())
        need(old.origin==fresh.origin&&old.deployment==fresh.deployment&&old.account==fresh.account&&old.generation!=fresh.generation)
    }
    private val requiresD=capabilities.features["provider_identity"]==true||capabilities.features["listening_history"]==true||capabilities.extensions.isNotEmpty()
    private fun <T> withEvidence(block:(()->JsonValue)->T):T {
        // C-only recovery cannot claim a complete review for a D-capable contract.
        need(!requiresD||phaseD!=null)
        return localEvidence.withLease{readC->
            if(phaseD==null)block(readC) else phaseD.withLease{readD->
                need(phaseD.oldPartition==old&&phaseD.freshPartition==fresh)
                block{ExactJson.obj("local" to readC(),"phase_d" to checkedD(readD()))}
            }
        }
    }
    private fun <T> withStageEvidence(block:(()->JsonValue)->T):T=if(phaseD==null){need(!requiresD);block{JsonValue.Null}}else withEvidence(block)
    private fun checkedD(value:JsonValue):JsonValue {
        val f=value.objectFields();keys(f,"old","fresh")
        for(name in listOf("old","fresh")){val v=f.required(name).objectFields();keys(v,"ownership","drafts");array(v.required("ownership"));array(v.required("drafts"))}
        need(bytes(value).size<=20971520&&!PortableMetadata.sensitive(value));return value
    }
    private fun evidence(read:()->JsonValue):JsonValue {
        val value=ExactJson.parse(bytes(read()),1_000_000,4096)
        need(!PortableMetadata.sensitive(value));return value
    }
    private fun <T> freshTx(finalCheck:()->Unit={},work:(ResourceTransaction)->T):T {
        access.check();need(access.partition==fresh)
        return store.transaction(fresh,Resource.LIBRARY,{commit->
            access.commit({need(access.partition==fresh);finalCheck()},commit)
        }){t->access.check();work(t)}
    }
    fun begin(confirmed:Boolean) {
        need(confirmed)
        val stage=withStageEvidence{read->val local=evidence(read)
        freshTx({need(StructuralJson.equal(evidence(read),local))}) {t->
            if(phaseD==null)for(p in listOf(old,fresh))for(r in Resource.entries)need(t.at(p,r).names("phase-d/").isEmpty())
            // Earlier retain-only ancestry needs a separately reviewed multi-generation inventory.
            need(t.at(old,Resource.LIBRARY).get("product-retention-review")==null)
            for(r in Resource.entries)t.at(old,r).put("frozen","1")
            if(t.get("stage-id")==null) {
                for(r in Resource.entries) {
                    val v=t.at(fresh,r)
                    need(v.names("remote/").isEmpty()&&v.names("wire/").isEmpty()&&v.get("bootstrap")==null&&v.get("cursor")==null&&v.names("phase-d/").isEmpty()&&v.names("phase-f/").isEmpty()&&v.names("source/").isEmpty())
                }
                if(phaseD!=null){val d=local.objectFields().required("phase_d").objectFields().required("fresh").objectFields();need(array(d.required("ownership")).isEmpty()&&array(d.required("drafts")).isEmpty())}
                t.put("stage-id",UUID.randomUUID().toString())
            }
            need(t.get("stage-promoted")==null);t.get("stage-id")!!
        }}
        stageSeen=stage
    }
    /** Archive and clear an aborted attempt atomically, retaining all original values. */
    fun restartAborted(confirmed:Boolean) {
        need(confirmed)
        val stage=withStageEvidence{read->val local=evidence(read)
        freshTx({need(StructuralJson.equal(evidence(read),local))}) {t->
            need(t.get("stage-aborted")=="1"&&t.get("stage-promoted")==null)
            val id=t.get("stage-id")?:throw ResourceStopped()
            for(r in Resource.entries) {
                val v=t.at(fresh,r)
                for(name in v.names("").filterNot{it.startsWith("abandoned/")||it in setOf("stage-id","stage-aborted")}) {
                    val raw=v.get(name)!!;val archive="abandoned/$id/$name";val retained=v.get(archive)
                    need(retained==null||retained==raw);v.put(archive,raw);v.remove(name)
                }
            }
            t.put("stage-id",UUID.randomUUID().toString());t.remove("stage-aborted");t.get("stage-id")!!
        }}
        stageSeen=stage
    }
    fun bootstrap(maxPages:Int):Boolean {
        var failedStage=stageSeen
        return try {
            failedStage=freshTx{need(it.get("stage-id")!=null&&it.get("stage-promoted")==null&&it.get("stage-aborted")==null);it.get("stage-id")!!}
            stageSeen=failedStage
            need(!requiresD||phaseD!=null)
            if(!ResourceEngine(access,store,capabilities).bootstrap(maxPages))return false
            if(phaseD!=null) {
                val mapping=MappingEngine(access,store,capabilities);val history=HistoryEngine(access,store,capabilities)
                for(domain in listOf("mapping","history")) {
                    var pages=0
                    while(!freshTx{dReady(it,domain)}) {
                        if(pages++>=maxPages)return false
                        if(domain=="mapping")mapping.pullPage()else history.pullPage()
                    }
                }
            }
            true
        }catch(e:Exception){
            if(e is ResourceReset||e is StaleSession||e is ExplicitActivationRequired||e is ServerFailure&&e.status==401||e is ResourceHttpFailure&&e.status==401) {
                // A late old failure cannot abort a replaced or already-promoted stage.
                val failed=failedStage
                if(failed!=null)store.transaction(fresh,Resource.LIBRARY,{it()}){if(it.get("stage-id")==failed&&it.get("stage-promoted")==null)it.put("stage-aborted","1")}
            }
            throw e
        }
    }
    private fun dReady(t:ResourceTransaction,domain:String):Boolean {
        val v=t.at(fresh,Resource.LIBRARY)
        return v.get("phase-d/$domain/bootstrap")=="true"&&v.get("phase-d/$domain/needs-pull")==null
    }
    private fun snapshot(t:ResourceTransaction,local:JsonValue):RecoveryReview {
        need(t.at(old,Resource.LIBRARY).get("product-retention-review")==null)
        need(bootstrapReady(t,fresh))
        if(phaseD!=null)need(dReady(t,"mapping")&&dReady(t,"history"))
        else for(p in listOf(old,fresh))for(r in Resource.entries)need(t.at(p,r).names("phase-d/").isEmpty())
        need(t.get("stage-aborted")==null&&t.get("stage-promoted")==null)
        val stage=t.get("stage-id")?:throw ResourceStopped()
        val oldVersion=t.at(old,Resource.LIBRARY).partitionVersion
        val digest=MessageDigest.getInstance("SHA-256")
        fun feed(s:String){val raw=s.toByteArray(Charsets.UTF_8);digest.update(raw.size.toString().toByteArray());digest.update(0);digest.update(raw)}
        feed(ExactJson.encode(old.json()));feed(ExactJson.encode(fresh.json()));feed(stage)
        feed(oldVersion.toString());feed(t.partitionVersion.toString());feed(ExactJson.encode(local))
        val differences=mutableListOf<RecoveryDifference>()
        for(r in Resource.entries) {
            val before=t.at(old,r);val after=t.at(fresh,r)
            need(before.get("frozen")=="1")
            fun remotes(v:ResourceTransaction)=v.names("remote/").associateWith {name->retainedRemote(v,r,name)!!.json()}
            val prior=remotes(before);val current=remotes(after)
            val intents=before.names("wire/").map{retainedWire(before,r,it)}
            for((key,value) in prior.toSortedMap()){feed(key);feed(ExactJson.encode(value))}
            for(value in intents)feed(ExactJson.encode(value))
            for((key,value) in current.toSortedMap()){feed(key);feed(ExactJson.encode(value))}
            val intentKeys=intents.map{it.objectFields().required("mutation").objectFields().string("key")}
            for(name in (prior.keys+current.keys+intentKeys.map{"remote/$it"}).sorted()) {
                val pending=intents.filter{it.objectFields().required("mutation").objectFields().string("key")==name.removePrefix("remote/")}
                if(!StructuralJson.equal(prior[name],current[name])||pending.isNotEmpty())differences+=RecoveryDifference(r,name.removePrefix("remote/"),prior[name],pending,current[name])
            }
        }
        if(phaseD!=null) {
            val before=t.at(old,Resource.LIBRARY);val after=t.at(fresh,Resource.LIBRARY)
            var budget=0L
            fun values(v:ResourceTransaction)=v.names("phase-d/").associateWith{name->
                val raw=v.get(name)!!;budget+=raw.toByteArray(Charsets.UTF_8).size+name.length+64L;need(budget<=20971520)
                val value=ExactJson.parse(raw,1_000_000,4096);validateDRecoveryValue(name,value);value
            }
            val prior=values(before);val current=values(after)
            for(name in (prior.keys+current.keys).sorted()) {
                feed(name);feed(prior[name]?.let(ExactJson::encode)?:"absent");feed(current[name]?.let(ExactJson::encode)?:"absent")
                if(!StructuralJson.equal(prior[name],current[name])||name.contains("/pending/")||name.contains("/archive/")||name.contains("/deleted/"))differences+=RecoveryDifference(Resource.LIBRARY,name,prior[name],if(name.contains("/pending/")||name.contains("/archive/")||name.contains("/deleted/"))listOfNotNull(prior[name])else emptyList(),current[name],"phase-d")
            }
        }
        // F auxiliary records and B decision lineage are scoped evidence, not replay instructions.
        val bLocal=(local as? JsonValue.Obj)?.fields?.get("phase_d") as? JsonValue.Obj
        val product=mutableMapOf<String,JsonValue>()
        for(side in listOf("old","fresh")){
            val ownership=(bLocal?.fields?.get(side) as? JsonValue.Obj)?.fields?.get("ownership") as? JsonValue.Arr
            val records=ownership?.items.orEmpty().filter{(it as? JsonValue.Obj)?.fields?.containsKey("phase_f")==true}
            need(records.size<=1)
            if(records.isNotEmpty()){
                product[side]=records.single().objectFields().required("phase_f")
                differences+=RecoveryDifference(Resource.FAVOURITES,"local/$side",records.single(),emptyList(),null,"phase-f")
            }
        }
        for((side,p) in listOf("old" to old,"fresh" to fresh)){
            val f=t.at(p,Resource.FAVOURITES)
            val productNames=f.names("phase-f/")
            val names=productNames+(if(productNames.isNotEmpty()||product[side]!=null)f.names("source/")else emptyList())
            if(names.isNotEmpty())need(product[side]!=null) // Never promote missing B product provenance.
            val ownership=(bLocal?.fields?.get(side) as? JsonValue.Obj)?.fields?.get("ownership") as? JsonValue.Arr
            val legitimate=mutableSetOf<String>();val children=mutableMapOf<String,Map<String,JsonValue>>()
            for(v in ownership?.items.orEmpty())(v as? JsonValue.Obj)?.fields?.get("portable_drafts")?.let{a->for(d in array(a))legitimate+=d.objectFields().string("operation")}
            product[side]?.objectFields()?.required("decisions")?.let{a->for(d in array(a)){
                val child=d.objectFields().required("child").objectFields();val id=child.string("operation");legitimate+=id;children[id]=child.required("payload").objectFields()
            }}
            if(names.isNotEmpty())for(name in f.names("wire/")){
                val wire=retainedWire(f,Resource.FAVOURITES,name).objectFields()
                wire["resolved_by"]?.let{resolution->
                    val id=uuid4(resolution.string());val next=f.get("wire/$id")
                    if(next==null)need(children[id]?.string("choice")=="use-server"&&children[id]?.string("key")==wire.required("intent").objectFields().string("key")&&f.get("phase-f/accepted-server/$id")!=null)
                    else{val i=retainedWire(f,Resource.FAVOURITES,"wire/$id").objectFields().required("intent").objectFields();need(i.string("source_operation") in children&&children.getValue(i.string("source_operation")).string("choice")=="keep-local"&&i.string("key")==wire.required("intent").objectFields().string("key"))}
                }
            }
            for(name in names.sorted()){
                val raw=f.get(name)!!;val value=if(name.startsWith("source/")||name.startsWith("phase-f/item/"))ExactJson.text(uuid4(raw))else ExactJson.parse(raw,3_100_000,4096);need(!PortableMetadata.sensitive(value))
                if(name.startsWith("source/")){
                    val parts=name.split('/',limit=3);need(parts.size==3&&parts[1] in legitimate)
                    val op=value.string();val wire=retainedWire(f,Resource.FAVOURITES,"wire/$op").objectFields().required("intent").objectFields()
                    need(wire.string("source_operation")==parts[1]&&wire.string("key")==parts[2])
                    children[parts[1]]?.let{need(it.string("choice")=="keep-local"&&it.string("key")==parts[2])}
                }else if(name.startsWith("phase-f/accepted-server/")){
                    val id=name.removePrefix("phase-f/accepted-server/");val child=children[id]?:throw ProtocolFailure()
                    val marker=value.objectFields();keys(marker,"source_operation","key","remote","review")
                    need(marker.string("source_operation")==id&&marker.string("key")==child.string("key")&&marker.string("review")==child.string("review")&&child.string("choice")=="use-server")
                    need(RemoteRecord.parse(Resource.FAVOURITES,marker.required("remote")).key==marker.string("key"))
                }else need(name.startsWith("phase-f/intent/")||name.startsWith("phase-f/item/")||name.startsWith("phase-f/reconciliation/"))
                feed(side);feed(name);feed(raw)
                differences+=RecoveryDifference(Resource.FAVOURITES,"$side/$name",value,listOf(value),null,"phase-f")
            }
        }
        return RecoveryReview(digest.digest().joinToString(""){"%02x".format(it)},t.partitionVersion,oldVersion,stage,local,differences)
    }
    fun review():RecoveryReview = withEvidence { read ->
        val local=evidence(read) // Only this immutable snapshot is hashed and returned.
        freshTx({need(StructuralJson.equal(evidence(read),local))}){snapshot(it,local)}
    }
    /** Rebuild and validate the same review under the old/new writer snapshot at promotion. */
    fun approve(review:RecoveryReview,confirmed:Boolean)=approveInternal(review,confirmed,null)
    /** Retain-only review: no old B/C data, consent or operation is copied/reissued. */
    fun approveRetainingProduct(review:RecoveryReview,selectedEvidence:Set<String>,confirmed:Boolean)=approveInternal(review,confirmed,selectedEvidence.toSet())
    private fun approveInternal(review:RecoveryReview,confirmed:Boolean,selectedEvidence:Set<String>?) = withEvidence { read ->
        need(confirmed);val local=evidence(read)
        freshTx({need(StructuralJson.equal(evidence(read),local))}) {t->
            val current=snapshot(t,local)
            need(current.digest==review.digest&&current.version==review.version&&current.oldVersion==review.oldVersion&&
                current.stage==review.stage&&StructuralJson.equal(current.evidence,review.evidence))
            val required=current.productEvidenceKeys.toSet()
            if(required.isNotEmpty())need(selectedEvidence==required)else need(selectedEvidence==null||selectedEvidence.isEmpty())
            t.put("stage-promoted",current.stage);t.put("review-digest",current.digest)
            if(required.isNotEmpty())t.put("product-retention-review",ExactJson.encode(ExactJson.obj("digest" to ExactJson.text(current.digest),"evidence" to JsonValue.Arr(required.sorted().map(ExactJson::text)),"action" to ExactJson.text("retain-old-frozen"))))
        }
    }
}
