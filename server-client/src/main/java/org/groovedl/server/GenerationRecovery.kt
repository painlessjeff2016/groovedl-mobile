package org.groovedl.server

import java.security.MessageDigest
import java.util.UUID

class RecoveryDifference(val resource:Resource,val key:String,val oldRemote:JsonValue?,val oldIntents:List<JsonValue>,val newRemote:JsonValue?) {override fun toString()="[recovery difference]"}
class RecoveryReview internal constructor(internal val digest:String,internal val version:Long,internal val evidence:JsonValue,val differences:List<RecoveryDifference>) {override fun toString()="[generation recovery review]"}
/** Explicit isolated new-generation bootstrap. Does not move, replay, rebase or delete old work. */
class GenerationRecovery(private val old:PartitionKey,private val access:ResourceAccess,private val store:ResourceStorage,
                         private val capabilities:Capabilities,private val localEvidence:()->JsonValue={JsonValue.Null}) {
    private val fresh=access.partition
    init {
        need(old.origin==fresh.origin&&old.deployment==fresh.deployment&&old.account==fresh.account&&old.generation!=fresh.generation)
    }
    private fun <T> freshTx(r:Resource,finalCheck:()->Unit={},work:(ResourceTransaction)->T)=store.transaction(fresh,r,{c->access.check();access.commit{finalCheck();c()}}){t->access.check();work(t)}
    fun begin(confirmed:Boolean) {
        need(confirmed);access.check()
        // Freeze the captured old partition first, never bind its requests to the new headers.
        for(r in Resource.entries)store.transaction(old,r,{it()}){it.put("frozen","1")}
        val existing=freshTx(Resource.LIBRARY){it.get("stage-id")}
        val version=freshTx(Resource.LIBRARY){it.partitionVersion}
        if(existing==null)for(r in Resource.entries)freshTx(r){t->need(t.names("remote/").isEmpty()&&t.names("wire/").isEmpty()&&t.get("bootstrap")==null&&t.get("cursor")==null)}
        freshTx(Resource.LIBRARY){t->
            if(t.get("stage-id")==null){need(t.partitionVersion==version);t.put("stage-id",UUID.randomUUID().toString())}
            need(t.get("stage-promoted")==null)
        }
    }
    /** Explicit restart after a frozen attempt. Archive partial staged values before clearing
     * its active namespace; every interrupted boundary remains blocked and recoverable. */
    fun restartAborted(confirmed:Boolean) {
        need(confirmed);access.check()
        val id=freshTx(Resource.LIBRARY){t->need(t.get("stage-aborted")=="1"&&t.get("stage-promoted")==null);t.get("stage-id")?:throw ResourceStopped()}
        for(r in Resource.entries)freshTx(r){t->
            for(name in t.names("").filterNot{it.startsWith("abandoned/")||it in setOf("stage-id","stage-aborted")}) {
                val value=t.get(name)!!;val archive="abandoned/$id/$name";val retained=t.get(archive)
                need(retained==null||retained==value);t.put(archive,value);t.remove(name)
            }
        }
        freshTx(Resource.LIBRARY){t->t.put("stage-id",UUID.randomUUID().toString());t.remove("stage-aborted")}
    }
    fun bootstrap(maxPages:Int):Boolean {
        return try {
            need(freshTx(Resource.LIBRARY){it.get("stage-id")!=null&&it.get("stage-promoted")==null})
            ResourceEngine(access,store,capabilities).bootstrap(maxPages)
        }catch(e:Exception){
            if(e is ResourceReset||e is StaleSession||e is ExplicitActivationRequired){store.transaction(fresh,Resource.LIBRARY,{it()}){if(it.get("stage-id")!=null)it.put("stage-aborted","1")}}
            throw e
        }
    }
    private fun snapshot():Triple<String,Long,List<RecoveryDifference>> {
        access.check();need(ResourceEngine(access,store,capabilities).bootstrapComplete())
        val stage=freshTx(Resource.LIBRARY){need(it.get("stage-aborted")==null&&it.get("stage-id")!=null);it.get("stage-id")!!}
        val version=freshTx(Resource.LIBRARY){it.partitionVersion}
        val oldVersion=store.transaction(old,Resource.LIBRARY,{it()}){it.partitionVersion}
        val digest=MessageDigest.getInstance("SHA-256")
        fun feed(s:String){val raw=s.toByteArray(Charsets.UTF_8);digest.update(raw.size.toString().toByteArray());digest.update(0);digest.update(raw)}
        feed(ExactJson.encode(old.json()));feed(ExactJson.encode(fresh.json()));feed(stage)
        val evidence=localEvidence();need(!PortableMetadata.sensitive(evidence));feed(ExactJson.encode(evidence))
        val differences=mutableListOf<RecoveryDifference>()
        for(r in Resource.entries) {
            val before=store.transaction(old,r,{it()}){t->t.names("remote/").associateWith{t.get(it)!!} to t.names("wire/").map{t.get(it)!!}}
            val after=freshTx(r){t->t.names("remote/").associateWith{t.get(it)!!}}
            for((k,v) in before.first.toSortedMap()){feed(k);feed(v)}
            before.second.forEach(::feed)
            for((k,v) in after.toSortedMap()){feed(k);feed(v)}
            val intents=before.second.map{ExactJson.parse(it,3_100_000,4096).also{v->need(!PortableMetadata.sensitive(v))}}
            val intentKeys=intents.map{it.objectFields().required("mutation").objectFields().string("key")}
            for(k in (before.first.keys+after.keys+intentKeys.map{"remote/$it"}).sorted()) {
                val b=before.first[k]?.let{ExactJson.parse(it)};val a=after[k]?.let{ExactJson.parse(it)}
                val pending=intents.filter{it.objectFields().required("mutation").objectFields().string("key")==k.removePrefix("remote/")}
                if(!StructuralJson.equal(a,b)||pending.isNotEmpty())differences+=RecoveryDifference(r,k.removePrefix("remote/"),b,pending,a)
            }
        }
        access.check();need(freshTx(Resource.LIBRARY){it.partitionVersion}==version)
        need(store.transaction(old,Resource.LIBRARY,{it()}){it.partitionVersion}==oldVersion)
        return Triple(digest.digest().joinToString(""){"%02x".format(it)},version,differences)
    }
    fun review():RecoveryReview {val (hash,version,diff)=snapshot();return RecoveryReview(hash,version,localEvidence(),diff)}
    /** Approval promotes staged remote baseline only. Reissuing reconciled intents is separate. */
    fun approve(review:RecoveryReview,confirmed:Boolean) {
        need(confirmed);val current=snapshot();need(current.first==review.digest)
        freshTx(Resource.LIBRARY,{need(StructuralJson.equal(localEvidence(),review.evidence))}){t->need(t.partitionVersion==review.version&&t.get("stage-aborted")==null);t.put("stage-promoted",t.get("stage-id")!!);t.put("review-digest",review.digest)}
    }
}
