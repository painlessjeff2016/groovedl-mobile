package org.groovedl.server

internal class FakePhaseD(override val partition:PartitionKey=partitionA):ResourceAccess {
    var active=true
    val calls=mutableListOf<Triple<PhaseDRoute,Long?,ByteArray?>>()
    var handler:(PhaseDRoute,Long?,ByteArray?)->ServerResponse={_,_,_->resourceResponse(page(emptyList()),partition)}
    override fun check(){if(!active)throw StaleSession()}
    override fun commit(block:()->Unit){check();block()}
    override fun freeze(){active=false}
    override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?)=resourceResponse(page(emptyList()),partition)
    override fun exchangeD(route:PhaseDRoute,after:Long?,body:ByteArray?):ServerResponse {check();calls+=Triple(route,after,body?.clone());return handler(route,after,body)}
}
internal val youtube get()=MediaRef("youtube","track","AAAAAAAAAAA")
internal val tido get()=MediaRef("tido","track","radio:Case:opaque")
internal fun dReady(s:MemoryResources,p:PartitionKey=partitionA){engine(FakeResourceAccess(p),s).bootstrap(4)}
internal fun mappingPage(rows:List<MediaMapping>,after:Long=0,more:Boolean=false)=ExactJson.obj("changes" to JsonValue.Arr(rows.map{it.json()}),"cursor" to jlong(rows.lastOrNull()?.revision?:after),"has_more" to jbool(more))
internal fun historyPage(rows:List<HistoryChange>,after:Long=0,more:Boolean=false)=ExactJson.obj("changes" to JsonValue.Arr(rows.map{it.json()}),"cursor" to jlong(rows.lastOrNull()?.revision?:after),"has_more" to jbool(more))
internal fun event(id:String="00000000-0000-4000-8000-000000000055",at:Long=1000)=ListeningEvent.measured(id,deviceA,tido,at,30000,null)
internal class FakeCatalogue:MappingCatalogue {
    private val lock=Any();private var account="provider-1"
    var hook:((String)->List<Recording>)?=null
    val queries=mutableListOf<String>()
    val row get()=Recording(tido,"Title",listOf("Artist"),"Album",180000)
    override val epoch get()=synchronized(lock){account}
    fun switch()=synchronized(lock){account="provider-2"}
    override fun <T> withLease(block:()->T):T=synchronized(lock){block()}
    override fun search(query:String):List<Recording>{queries+=query;return hook?.invoke(query)?:listOf(row)}
}
internal fun imported()=ImportedRecording(youtube,"Title",listOf("Artist"),true,"Album",180000,provenance="Synthetic structured music credits")

internal fun exportEvidence(local:AccountDraftEvidence):CompositeAccountDraftEvidence=CompositeAccountDraftEvidence(local,object:PortableDraftStore {
    override val partition=local.partition
    override fun <T> withLease(block:(()->JsonValue)->T):T=block{JsonValue.Arr(emptyList())}
    override fun create(value:JsonValue):PortableDraft=throw AssertionError()
    override fun createFrom(id:String,revision:Long,value:JsonValue):PortableDraft=throw AssertionError()
    override fun replace(id:String,revision:Long,value:JsonValue):PortableDraft=throw AssertionError()
    override fun <T> withDraft(id:String,block:(PortableDraft)->T):T=throw AssertionError()
})
