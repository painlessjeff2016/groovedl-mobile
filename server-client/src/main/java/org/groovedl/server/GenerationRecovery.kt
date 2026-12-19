package org.groovedl.server

import java.security.MessageDigest
import java.util.UUID

class RecoveryDifference(val resource:Resource,val key:String,val oldRemote:JsonValue?,val oldIntents:List<JsonValue>,val newRemote:JsonValue?) {override fun toString()="[recovery difference]"}
class RecoveryReview internal constructor(internal val digest:String,internal val version:Long,internal val oldVersion:Long,
    internal val stage:String,internal val evidence:JsonValue,val differences:List<RecoveryDifference>) {override fun toString()="[generation recovery review]"}
/** All old/new resource namespaces share one writer snapshot. Promotion never reissues old intent. */
class GenerationRecovery(private val old:PartitionKey,private val access:ResourceAccess,private val store:ResourceStorage,
                         private val capabilities:Capabilities,private val localEvidence:RecoveryEvidence=EmptyRecoveryEvidence) {
    private val fresh=access.partition
    init {
        PartitionKey.parse(old.json());PartitionKey.parse(fresh.json())
        need(old.origin==fresh.origin&&old.deployment==fresh.deployment&&old.account==fresh.account&&old.generation!=fresh.generation)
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
        freshTx {t->
            for(r in Resource.entries)t.at(old,r).put("frozen","1")
            if(t.get("stage-id")==null) {
                for(r in Resource.entries) {
                    val v=t.at(fresh,r)
                    need(v.names("remote/").isEmpty()&&v.names("wire/").isEmpty()&&v.get("bootstrap")==null&&v.get("cursor")==null)
                }
                t.put("stage-id",UUID.randomUUID().toString())
            }
            need(t.get("stage-promoted")==null)
        }
    }
    /** Archive and clear an aborted attempt atomically, retaining all original values. */
    fun restartAborted(confirmed:Boolean) {
        need(confirmed)
        freshTx {t->
            need(t.get("stage-aborted")=="1"&&t.get("stage-promoted")==null)
            val id=t.get("stage-id")?:throw ResourceStopped()
            for(r in Resource.entries) {
                val v=t.at(fresh,r)
                for(name in v.names("").filterNot{it.startsWith("abandoned/")||it in setOf("stage-id","stage-aborted")}) {
                    val raw=v.get(name)!!;val archive="abandoned/$id/$name";val retained=v.get(archive)
                    need(retained==null||retained==raw);v.put(archive,raw);v.remove(name)
                }
            }
            t.put("stage-id",UUID.randomUUID().toString());t.remove("stage-aborted")
        }
    }
    fun bootstrap(maxPages:Int):Boolean {
        return try {
            need(freshTx{it.get("stage-id")!=null&&it.get("stage-promoted")==null&&it.get("stage-aborted")==null})
            ResourceEngine(access,store,capabilities).bootstrap(maxPages)
        }catch(e:Exception){
            if(e is ResourceReset||e is StaleSession||e is ExplicitActivationRequired) {
                store.transaction(fresh,Resource.LIBRARY,{it()}){if(it.get("stage-id")!=null)it.put("stage-aborted","1")}
            }
            throw e
        }
    }
    private fun snapshot(t:ResourceTransaction,local:JsonValue):RecoveryReview {
        need(bootstrapReady(t,fresh))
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
        return RecoveryReview(digest.digest().joinToString(""){"%02x".format(it)},t.partitionVersion,oldVersion,stage,local,differences)
    }
    fun review():RecoveryReview = localEvidence.withLease { read ->
        val local=evidence(read) // Only this immutable snapshot is hashed and returned.
        freshTx({need(StructuralJson.equal(evidence(read),local))}){snapshot(it,local)}
    }
    /** Rebuild and validate the same review under the old/new writer snapshot at promotion. */
    fun approve(review:RecoveryReview,confirmed:Boolean) = localEvidence.withLease { read ->
        need(confirmed);val local=evidence(read)
        freshTx({need(StructuralJson.equal(evidence(read),local))}) {t->
            val current=snapshot(t,local)
            need(current.digest==review.digest&&current.version==review.version&&current.oldVersion==review.oldVersion&&
                current.stage==review.stage&&StructuralJson.equal(current.evidence,review.evidence))
            t.put("stage-promoted",current.stage);t.put("review-digest",current.digest)
        }
    }
}
