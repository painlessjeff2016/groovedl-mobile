package org.groovedl.android

import org.groovedl.server.*
import java.util.UUID

/** Not registered in Application, playback or sync workers. Explicit isolated workflow adapter. */
class IsolatedTidoCatalogue internal constructor(private val sessions:SessionStore,private val catalogueSearch:(String)->List<Row>):MappingCatalogue {
    constructor(sessions:SessionStore,api:TidoApi):this(sessions,{q->api.search(q,"tracks")})
    private val instance=UUID.randomUUID().toString()
    override val epoch:String get()=instance+":"+sessions.catalogueEpoch()
    override fun <T> withLease(block:()->T):T=sessions.withCatalogueLease{
        if(sessions.get()==null)throw UserError("Sign in to the local catalogue first.")
        block()
    }
    override fun search(query:String):List<Recording> {
        if(query.length !in 1..300||query.isBlank())throw UserError("Use a nonblank query of at most 300 characters.")
        val before=epoch
        val result=catalogueSearch(query).take(100).map{row->
            Recording(MediaRef("tido",row.kind,row.id).requireTarget(),row.title,row.artists.map{it.name}.filter{it.isNotBlank()}.ifEmpty{listOf(row.artist).filter{it.isNotBlank()}},row.album,row.duration.takeIf{it>0},artistRefs=row.artists.map{MediaRef("tido","artist",it.id)})
        }
        if(epoch!=before)throw UserError("The catalogue account changed; search again.")
        return result
    }
    val byIdVerificationSupported=false // Existing API has search/children, not a verified typed track lookup.
    val cataloguePaginationSupported=false
    val typedFormatRetrySupported=false // Existing stream errors are unclassified UserError, not safe retry codes.
    val qualityLimitation="Request labels do not prove audio format. Current adapter has no typed format-only retry signal."
}
