package org.groovedl.server

/** Additive namespaces in the existing FULL/WAL C database. Independent journals, no B rewrite. */
internal class PhaseDStorage(val access:ResourceAccess,val storage:ResourceStorage,val namespace:String) {
    val partition=access.partition
    init {PartitionKey.parse(partition.json())}
    private val prefix="phase-d/$namespace/"
    inner class Tx(val raw:ResourceTransaction) {
        fun get(k:String)=raw.get(prefix+k)
        fun value(k:String)=get(k)?.let{ExactJson.parse(it,1_000_000,4096)}
        fun put(k:String,v:JsonValue)=raw.put(prefix+k,ExactJson.encode(v))
        fun text(k:String,v:String)=put(k,ExactJson.text(v))
        fun names(p:String)=raw.names(prefix+p).map{it.removePrefix(prefix)}
        fun number(k:String)=value(k)?.let{ExactJson.int64(it)}?:0L
        fun currentSerial()=number("serial")
        fun bump(){put("serial",jlong(Math.addExact(currentSerial(),1)))}
        fun ready(){requireResourceAdmission(raw,partition);need(value("bootstrap")==JsonValue.Bool(true)&&get("needs-pull")==null)}
    }
    fun <T> tx(finalCheck:()->Unit={},finalDelivery:()->Unit={},work:(Tx)->T):T {
        access.check();need(access.partition==partition)
        return storage.transaction(partition,Resource.LIBRARY,{commit->access.commit({need(access.partition==partition);finalCheck()},{commit();finalDelivery()})}) {raw->
            access.check();for(r in Resource.entries)if(raw.at(partition,r).get("frozen")!=null)throw ResourceReset()
            val lib=raw.at(partition,Resource.LIBRARY);need(lib.get("stage-aborted")==null)
            work(Tx(raw))
        }
    }
    fun freeze(){access.freeze();storage.transaction(partition,Resource.LIBRARY,{it()}){it.put("frozen","1")}}
}
