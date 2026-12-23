package org.groovedl.server

import java.util.Locale
import java.util.UUID

/** Catalogue identity/availability is local. No streams, credentials, URL fetching or preview. */
class Recording(val ref:MediaRef,val title:String,val artists:List<String>,val album:String="",val duration:Long?=null,val version:String="",val explicit:Boolean?=null,val artistRefs:List<MediaRef> = emptyList(),val genres:List<String> = emptyList()) {
    init {ref.requireTarget();need(title.length<=2048&&artists.size<=100&&artists.all{it.length<=512}&&album.length<=2048&&version.length<=512&&(duration==null||duration>0));need(artistRefs.all{it.provider=="tido"&&it.kind=="artist"}&&artistRefs.size<=100&&genres.size<=100&&genres.all{it.length<=128})}
    override fun toString()="[catalogue recording]"
}
class ImportedRecording(val source:MediaRef,val title:String,val creditedArtists:List<String>,val creditsAreStructured:Boolean,val album:String="",val duration:Long?=null,val version:String="",val explicit:Boolean?=null,val provenance:String) {
    init {source.requireSource();need(title.length<=2048&&creditedArtists.size<=100&&creditedArtists.all{it.length<=512}&&album.length<=2048&&version.length<=512&&provenance.length<=512)}
}
interface MappingCatalogue {
    val epoch:String
    fun search(query:String):List<Recording>
    /** Must exclude provider-account transitions through block; no provider I/O in the block. */
    fun <T> withLease(block:()->T):T
}
class MappingCandidate internal constructor(val recording:Recording,val score:Int,val reasons:List<String>,internal val query:String)
class MappingSearch internal constructor(val source:ImportedRecording,val revision:Long,internal val providerEpoch:String,internal val nonce:String,internal val pendingId:String?,val observedMapping:MediaMapping?,val pendingState:String?,val conflictCurrent:MediaMapping?,internal val pendingSnapshot:JsonValue?) {
    internal var queries=0
    internal var queryEpoch=0
    internal var candidates:List<MappingCandidate> = emptyList()
}
class MappingCandidateWorkflow(private val engine:MappingEngine,private val catalogue:MappingCatalogue) {
    private val lock=Any();private var current:MappingSearch?=null
    private fun check(s:MappingSearch) {val epoch=catalogue.epoch;synchronized(lock){need(current===s&&s.providerEpoch==epoch)}}
    fun begin(source:ImportedRecording):MappingSearch {
        val mapping=engine.current(source.source);val pending=engine.pending(source.source)?.objectFields()
        return catalogue.withLease { synchronized(lock){MappingSearch(ImportedRecording(source.source,source.title,source.creditedArtists.toList(),source.creditsAreStructured,source.album,source.duration,source.version,source.explicit,source.provenance),mapping?.revision?:0,catalogue.epoch,UUID.randomUUID().toString(),pending?.string("id"),mapping,pending?.string("state"),pending?.get("outcome")?.objectFields()?.get("current")?.let{if(it===JsonValue.Null)null else MediaMapping.parse(it)},pending?.let{JsonValue.Obj(it)}).also{current=it}}}
    }
    /** UI publication is fenced too; render must be synchronous and must not reacquire owners. */
    fun deliver(s:MappingSearch,candidates:List<MappingCandidate>,render:()->Unit)=catalogue.withLease { synchronized(lock) {
        check(s);need(candidates==s.candidates)
        val owner=object:ReviewedSource {override fun <T> withLease(block:(()->Boolean)->T):T=block{check(s);true}}
        engine.deliverIfCurrent(s.source.source,s.revision,owner,render)
    }}
    fun cancel()=synchronized(lock){current=null}
    /** At most two discovery queries; reserve the third for fresh exact-target revalidation. */
    fun search(s:MappingSearch,query:String):List<MappingCandidate> {
        check(s);need(query.length in 1..300&&query.any{!rustWhitespace(it)}&&query!=s.source.source.id)
        val queryEpoch=synchronized(lock){need(s.queries<2);s.queries++;++s.queryEpoch}
        val rows=catalogue.search(query).take(100);check(s)
        need((engine.current(s.source.source)?.revision?:0)==s.revision)
        return catalogue.withLease { synchronized(lock) {
            check(s);need(s.queryEpoch==queryEpoch)
            rows.distinctBy{it.ref}.map{rank(s.source,Recording(it.ref,it.title,it.artists.toList(),it.album,it.duration,it.version,it.explicit,it.artistRefs.toList(),it.genres.toList()),query)}.sortedByDescending{it.score}.also{s.candidates=it}
        }}
    }
    fun use(s:MappingSearch,candidate:MappingCandidate,confirmed:Boolean) {
        need(confirmed);check(s)
        val queryEpoch=synchronized(lock){need(candidate in s.candidates&&s.queries<3);s.queries++;++s.queryEpoch}
        val fresh=catalogue.search(candidate.query).take(100);check(s)
        // Same ID with changed recording metadata requires fresh informed review as well.
        val actual=fresh.singleOrNull{it.ref==candidate.recording.ref}?:throw ResourceStopped()
        need(same(actual,candidate.recording));synchronized(lock){need(s.queryEpoch==queryEpoch)}
        confirm(s,actual.ref,true,queryEpoch)
    }
    fun unmap(s:MappingSearch,confirmed:Boolean){need(confirmed);check(s);need(s.revision>0);val epoch=synchronized(lock){++s.queryEpoch};confirm(s,null,true,epoch)}
    private fun confirm(s:MappingSearch,target:MediaRef?,confirmed:Boolean,queryEpoch:Int) {
        catalogue.withLease { synchronized(lock) {
            check(s);need(s.queryEpoch==queryEpoch)
            val owner=object:ReviewedSource {override fun <T> withLease(block:(()->Boolean)->T):T = block{check(s);true}}
            engine.prepare(MappingIntent(s.source.source,target,s.revision),s.providerEpoch,owner,confirmed,s.pendingId)
            need(current===s);current=null
        }}
    }
    /** Fresh explicit cancellation works with a recreated catalogue. It does not authorize replay.
     * The exact old request/base/epoch/outcome survives; refresh and a new search are then required.
     */
    fun archivePending(s:MappingSearch,confirmed:Boolean)=catalogue.withLease { synchronized(lock) {
        need(confirmed);check(s)
        val owner=object:ReviewedSource {override fun <T> withLease(block:(()->Boolean)->T):T=block{check(s);true}}
        engine.archivePending(s.source.source,s.pendingSnapshot?:throw ResourceStopped(),owner,true)
        current=null
    }}
    /** For sending a previously confirmed pending assertion, not creating a new one. */
    fun pendingOwner(expectedEpoch:String):ReviewedSource=object:ReviewedSource {
        override fun <T> withLease(block:(()->Boolean)->T):T=catalogue.withLease{block{catalogue.epoch==expectedEpoch}}
    }
    companion object {
        private fun norm(s:String)=s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+")," ").trim()
        private fun editions(s:String)=setOf("live","studio","cover","remix","acoustic","instrumental","karaoke","tribute","clean","explicit","remaster").filter{it in norm(s).split(' ')}.toSet()
        private fun same(a:Recording,b:Recording)=a.ref==b.ref&&a.title==b.title&&a.artists==b.artists&&a.album==b.album&&a.duration==b.duration&&a.version==b.version&&a.explicit==b.explicit&&a.artistRefs==b.artistRefs&&a.genres==b.genres
        fun rank(source:ImportedRecording,target:Recording,query:String):MappingCandidate {
            var score=0;val reasons=mutableListOf<String>()
            val credibleTitle=source.title.isNotBlank()&&!source.title.startsWith("YouTube:",true)
            if(credibleTitle&&norm(source.title)==norm(target.title)){score+=100;reasons+="Full title agrees"}
            if(source.creditsAreStructured&&source.creditedArtists.any{a->target.artists.any{norm(a)==norm(it)}}){score+=60;reasons+="Credited artist agrees"}
            else reasons+="Artist identity is not established by channel or display text"
            if(source.album.isNotBlank()&&norm(source.album)==norm(target.album)){score+=15;reasons+="Album agrees"}
            if(source.duration!=null&&source.duration>0&&target.duration!=null&&kotlin.math.abs(source.duration-target.duration)<=5000){score+=10;reasons+="Similar duration; video edits remain possible"}
            if(editions(source.title+" "+source.version)!=editions(target.title+" "+target.version)){score-=100;reasons+="Recording/version labels differ or are unknown"}
            if(source.explicit!=null&&target.explicit!=null&&source.explicit!=target.explicit){score-=100;reasons+="Clean/explicit labels differ"}
            reasons+="Suggestion only; not a verified match or stream authorization"
            return MappingCandidate(target,score,reasons,query)
        }
    }
}
