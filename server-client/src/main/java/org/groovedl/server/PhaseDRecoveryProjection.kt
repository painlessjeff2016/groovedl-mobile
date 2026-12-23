package org.groovedl.server

/** Validate retained D identities and state before exposing a bounded recovery projection. */
internal fun validateDRecoveryValue(name:String,value:JsonValue) {
    need(!PortableMetadata.sensitive(value))
    val parts=name.split('/');need(parts.size>=3&&parts[0]=="phase-d")
    val domain=parts[1];val kind=parts[2]
    need(domain in setOf("mapping","history","history-catalogue","privacy"))
    if(parts.size==3) {
        when(kind){"serial","cursor"->ExactJson.int64(value);"bootstrap"->value.boolean();"needs-pull"->need(value==jbool(true));else->throw ProtocolFailure()}
        return
    }
    when(domain) {
        "mapping"->when(kind) {
            "remote"->{need(parts.size==4);need(MediaMapping.parse(value).source.id==parts[3])}
            "pending"->{need(parts.size==4);validateMappingPending(value,MediaRef("youtube","track",parts[3]))}
            "archive"->{need(parts.size==4||parts.size==5&&parts[4]=="abandoned");need(value.objectFields().string("id")==uuid4(parts[3]));validateMappingPending(value,MappingIntent.parse(value.objectFields().required("request")).source)}
            else->throw ProtocolFailure()
        }
        "history"->{val id=uuid4(parts[3]);when(kind) {
            "remote"->{need(parts.size==4);need(HistoryChange.parse(value).id==id)}
            "pending"->{need(parts.size==4);validateHistoryPending(value,id)}
            "archive"->{need(parts.size==5);ExactJson.int64(JsonValue.Num(parts[4]));validateHistoryPending(value,id)}
            "deleted"->{need(parts.size==4&&value==jbool(true))}
            else->throw ProtocolFailure()
        }}
        "privacy"->{need(kind=="review"&&parts.size==4);uuid4(parts[3]);val f=value.objectFields()
            need(f.keys==setOf("resource","marker","state")+f.keys.intersect(setOf("ack")))
            val r=Resource.entries.singleOrNull{it.path==f.string("resource")}?:throw ProtocolFailure()
            val marker=RemoteRecord.parse(r,f.required("marker"));need(marker.quarantined&&!marker.deleted)
            need(f.string("state") in setOf("review","sending","acked"))
            if(f.string("state")=="acked")parseSanitizeAcknowledgement(f.required("ack"),marker.revision)else need("ack" !in f)
        }
        "history-catalogue"->{need(kind=="record"&&parts.size==4);val f=value.objectFields()
            keys(f,"ref","title","artists","album","duration","version","explicit","artist_refs","genres","provider_epoch")
            val ref=MediaRef.parse(f.required("ref"));need(ref.requireTarget().id==parts[3]);textLimit(f.required("provider_epoch"),160)
            Recording(ref,f.string("title"),array(f.required("artists")).map{it.string()},f.string("album"),f.required("duration").let{if(it===JsonValue.Null)null else ExactJson.int64(it,true)},f.string("version"),f.required("explicit").let{if(it===JsonValue.Null)null else it.boolean()},array(f.required("artist_refs")).map(MediaRef::parse),array(f.required("genres")).map{it.string()})
        }
    }
}
