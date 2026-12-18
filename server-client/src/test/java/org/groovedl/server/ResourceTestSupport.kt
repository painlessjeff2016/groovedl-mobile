package org.groovedl.server

import java.util.UUID

internal val resourceCaps get()=Capabilities.parse(fixture("phase-c/capabilities-response.json"))
internal val partitionA=PartitionKey(origin,deployment,"opaque-account-A",generation)
internal class MemoryResources:ResourceStorage {
    val data=mutableMapOf<Pair<PartitionKey,Resource>,MutableMap<String,String>>()
    val versions=mutableMapOf<PartitionKey,Long>()
    var beforeCommit:(()->Unit)?=null
    var afterCommit:(()->Unit)?=null
    @Synchronized override fun <T> transaction(partition:PartitionKey,resource:Resource,finalCommit:((()->Unit)->Unit),work:(ResourceTransaction)->T):T {
        val k=partition to resource;val local=data[k].orEmpty().toMutableMap();var dirty=false
        val t=object:ResourceTransaction {
            override val partitionVersion=versions[partition]?:0L
            override fun get(key:String)=local[key]
            override fun put(key:String,value:String){dirty=true;local[key]=value}
            override fun remove(key:String){dirty=true;local.remove(key)}
            override fun names(prefix:String)=local.keys.filter{it.startsWith(prefix)}.sorted()
        }
        val v=work(t);if(dirty)beforeCommit?.invoke();finalCommit{if(dirty){data[k]=local;versions[partition]=Math.addExact(t.partitionVersion,1)}};if(dirty)afterCommit?.invoke();return v
    }
}
internal class FakeResourceAccess(override val partition:PartitionKey=partitionA):ResourceAccess {
    var active=true
    val calls=mutableListOf<Triple<Resource,String,ByteArray?>>()
    var handler:(Resource,String,ByteArray?)->ServerResponse={_,_,_->resourceResponse(page(emptyList(),0),partition)}
    override fun check(){if(!active)throw StaleSession()}
    override fun commit(block:()->Unit){check();block()}
    override fun freeze(){active=false}
    override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?):ServerResponse {check();calls+=Triple(resource,path,body?.clone());return handler(resource,path,body)}
}
internal fun resourceResponse(v:JsonValue,p:PartitionKey=partitionA,status:Int=200)=response(v,status,mapOf("X-GrooveDL-Deployment" to listOf(p.deployment),"X-GrooveDL-Generation" to listOf(p.generation)))
internal fun page(a:List<RemoteRecord>,after:Long=0,more:Boolean=false)=ExactJson.obj("changes" to JsonValue.Arr(a.map{it.json()}),"cursor" to jlong(a.lastOrNull()?.revision?:after),"has_more" to jbool(more))
internal fun fav(k:String="track:one",rev:Long=1,title:String="Example")=RemoteRecord(k,"track",rev,false,ExactJson.obj("title" to ExactJson.text(title)))
internal fun approved(k:String="track:one",title:String="Local",op:String=UUID.randomUUID().toString())=ApprovedResourceIntent(op,1,k,"track",false,ExactJson.obj("title" to ExactJson.text(title)))
internal fun engine(a:FakeResourceAccess=FakeResourceAccess(),s:MemoryResources=MemoryResources(),now:()->Long={10000})=ResourceEngine(a,s,resourceCaps,now){1}
internal fun applied(sent:ByteArray,status:String="applied",revision:Long=7):JsonValue {
    val a=array(ExactJson.parse(sent).objectFields().required("changes"))
    return ExactJson.obj("results" to JsonValue.Arr(a.map{ExactJson.obj("key" to it.objectFields().required("key"),"status" to ExactJson.text(status),"revision" to jlong(revision))}))
}
