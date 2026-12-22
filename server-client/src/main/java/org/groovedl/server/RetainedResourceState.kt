package org.groovedl.server

/** Every retained projection follows the same bounded codec as a fresh response. */
internal fun retainedRemote(t:ResourceTransaction,r:Resource,name:String):RemoteRecord? = t.get(name)?.let {
    val record=RemoteRecord.parse(r,ExactJson.parse(it,1_000_000,4096))
    need(name=="remote/${record.key}");record
}
internal fun retainedWire(t:ResourceTransaction,r:Resource,name:String):JsonValue {
    val value=ExactJson.parse(t.get(name)?:throw ResourceStopped(),3_100_000,4096)
    need(!PortableMetadata.sensitive(value))
    val row=value.objectFields();val intent=row.required("intent").objectFields()
    need(intent.keys==setOf("operation","source_operation","source_revision","key","kind","deleted","metadata")+(if("convert_legacy" in intent)setOf("convert_legacy")else emptySet()))
    val operation=uuid4(intent.string("operation"));val source=uuid4(intent.string("source_operation"))
    need(name=="wire/$operation"&&ExactJson.int64(intent.required("source_revision"),true)>0)
    val mutation=WireMutation.parse(row.required("mutation"))
    need(mutation.convertLegacy==(intent["convert_legacy"]?.boolean()?:false))
    need(mutation.key==intent.string("key")&&mutation.kind==intent.string("kind")&&mutation.deleted==intent.bool("deleted")&&StructuralJson.equal(mutation.metadata,intent.required("metadata")))
    need(t.get("source/$source/${mutation.key}")==operation)
    val base=row.required("base").let{if(it===JsonValue.Null)null else RemoteRecord.parse(r,it)}
    mutation.validate(r,base)
    need(row.string("state") in setOf("ready","sending","stopped","acked","conflict"))
    row.long("attempts");row.long("due")
    row["request"]?.let{uuid4(it.string())}
    if(row.string("state")=="sending")uuid4(row.string("request"))
    if(row.string("state")=="acked")need(ExactJson.int64(row.required("server"),true)>=mutation.baseRevision)
    if(row.string("state")=="conflict"&&row.required("server")!==JsonValue.Null) {
        need(RemoteRecord.parse(r,row.required("server")).key==mutation.key)
    }
    return value
}
internal fun resourceLong(t:ResourceTransaction,k:String)=t.get(k)?.let{ExactJson.int64(ExactJson.parse(it))}?:0L
internal fun bootstrapReady(t:ResourceTransaction,p:PartitionKey):Boolean = Resource.entries.all { r->
    val v=t.at(p,r);if(v.get("frozen")!=null)throw ResourceReset()
    v.get("bootstrap")=="1"&&v.get("needs-pull")==null&&v.get("in-flight")==null
}
internal fun requireResourceAdmission(t:ResourceTransaction,p:PartitionKey) {
    need(bootstrapReady(t,p))
    val lib=t.at(p,Resource.LIBRARY);val stage=lib.get("stage-id")
    need(lib.get("stage-aborted")==null&&(stage==null||lib.get("stage-promoted")==stage))
}
