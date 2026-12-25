package org.groovedl.android

import android.content.Context
import org.groovedl.server.*
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** No worker, timer, startup request, provider credential or readiness override. */
class ManualFavourites(val database:LocalMusicDatabase,val manager:ServerSessionManager,
                       private val storage:ResourceStorage,private val maxBatches:Int=16,private val accessFactory:()->ResourceAccess) {
    companion object {
        fun production(context:Context):ManualFavourites {
            val manager=ServerSessionManager(AndroidServerStorage(context).vault,HttpsServerTransport())
            return ManualFavourites(LocalMusicDatabase(context),manager,SQLiteResourceStorage(context)){manager.resourceAccess()}
        }
    }
    init {require(maxBatches in 1..16)}
    val maximumUploadsPerStep get()=maxBatches*100
    private val flight=AtomicBoolean(false)
    private val epoch=AtomicLong(0)
    private val uiFlight=AtomicBoolean(false)
    private val disconnectPending=AtomicBoolean(false)
    private val uiTicket=ThreadLocal<Long?>()
    fun operationEpoch():Long=epoch.get()
    fun runUiAction(expected:Long,action:()->Unit){
        check(expected);if(disconnectPending.get())throw UserError("Complete pending disconnect first.");if(!uiFlight.compareAndSet(false,true))throw UserError("A foreground action is already running.")
        try{check(expected);if(disconnectPending.get())throw UserError("Disconnect pending.");uiTicket.set(expected);action()}finally{uiTicket.remove();uiFlight.set(false)}
    }
    private fun actionTicket():Long=uiTicket.get()?:epoch.get()
    @Volatile var progress:((String)->Unit)?=null
    @Volatile var status="Disconnected. Synchronization is off."
        private set(value){field=value;progress?.invoke(value)}
    val running get()=flight.get()
    fun stop(){epoch.incrementAndGet();status="Stopped. An in-flight request may have committed; review retained work before resuming."}
    fun disconnectAction():()->Unit {
        if(!disconnectPending.compareAndSet(false,true))throw UserError("Disconnect is already pending.")
        stop();status="Completing secure local disconnect. No new work admitted."
        return {try{val result=manager.logout(false);if(!result.localComplete)throw StorageFailure();status="Disconnected. Local and remote data retained."}catch(e:Exception){status="Secure disconnect incomplete. Complete local disconnect recovery; data retained.";throw e}finally{disconnectPending.set(false)}}
    }
    fun disconnect(){disconnectAction().invoke()}
    fun activationComplete(){status="Connected. Review the displayed account, opt-in and exact source before any transmission."}
    private fun identity()=manager.state.identity?:throw ExplicitActivationRequired()
    fun scope():String=database.partition(identity().partition)
    private fun state(scope:String)=database.syncState(scope)
    private fun fields(raw:String?)=raw?.let(::jsonObject).orEmpty()
    fun lastSuccess():Long?=runCatching{fields(state(scope()))["last_success"]?.let{ExactJson.int64(it)}}.getOrNull()
    fun optedIn():Boolean=runCatching{fields(state(scope()))["consent"]==JsonValue.Bool(true)}.getOrDefault(false)
    fun optIn(yes:Boolean,approved:PartitionKey=identity().partition){if(identity().partition!=approved)throw StaleSession();stop();val s=database.partition(approved);val old=state(s);database.syncCheckpoint(s,old,jsonEncode(fields(old)+("consent" to JsonValue.Bool(yes))));status=if(yes)"Manual favourites selected. Review required; live access is still gated."else"Synchronization is off."}
    data class OwnershipReview internal constructor(val partition:PartitionKey,val scope:String,val source:Pair<LocalRecord,List<LocalEntry>>?,val target:Pair<LocalRecord,List<LocalEntry>>?,val state:String?,val epoch:Long){override fun toString()="[ownership review]"}
    fun reviewOwnership(collection:String="favorites"):OwnershipReview {
        val n=actionTicket();check(n);val p=identity().partition;val s=database.partition(p)
        val source=database.syncSnapshot(LocalMusicDatabase.UNOWNED,collection);val target=database.syncSnapshot(s,"favorites");val raw=state(s)
        check(n);if(identity().partition!=p)throw StaleSession()
        return OwnershipReview(p,s,source,target,raw,n)
    }
    private fun approved(v:OwnershipReview){check(v.epoch);if(disconnectPending.get())throw UserError("Disconnect pending.");if(actionTicket()!=v.epoch||identity().partition!=v.partition||!optedIn()||state(v.scope)!=v.state)throw UserError("Destination, consent or review changed.")}
    fun adopt(v:OwnershipReview,confirmed:Boolean) {
        if(!confirmed)throw UserError("Explicit ownership confirmation required.");approved(v)
        val source=v.source?:throw UserError("No local source.")
        if(source.first.id!="favorites"||v.target!=null)throw UserError("Review individual copies or existing conflicts instead.")
        val captured=access(v.epoch);if(captured.partition!=v.partition)throw StaleSession()
        database.adoptFavourites(source,v.scope,v.state){commit->captured.commit({check(v.epoch)},commit)}
        status="Owned copy created. Original local favourites retained. Nothing transmitted."
    }
    fun owned():List<Row> = database.syncSnapshot(scope(),"favorites")?.second.orEmpty().map{Row.storageSaved(it.payload)}
    fun remove(v:OwnershipReview,occurrence:String,confirmed:Boolean){
        if(!confirmed)throw UserError("Explicit removal confirmation required.");approved(v)
        val current=v.target?:throw UserError("Owned favourite changed.")
        if(!epoch.compareAndSet(v.epoch,Math.addExact(v.epoch,1)))throw UserError("Stop or newer action invalidated this removal.")
        val n=Math.addExact(v.epoch,1)
        database.removeFavourite(v.scope,current,occurrence,v.state){commit->check(n);if(identity().partition!=v.partition)throw StaleSession();commit()}
        status="Owned local edit saved; review before transmission."
    }
    fun copy(v:OwnershipReview,entry:String,confirmed:Boolean){
        if(!confirmed)throw UserError("Explicit current ownership review required.");approved(v)
        val source=v.source?:throw UserError("No local source.");val captured=access(v.epoch)
        if(captured.partition!=v.partition)throw StaleSession()
        database.copyFavourite(source,entry,v.scope,v.target,v.state){commit->captured.commit({check(v.epoch)},commit)}
        status="Selected verified favourite copied locally. Review before transmission."
    }
    data class Preview internal constructor(val partition:PartitionKey,val scope:String,val source:Pair<LocalRecord,List<LocalEntry>>?,val state:String?,val cVersion:Long,
        val digest:String,val remote:List<RemoteRecord>,val wires:List<JsonValue>,val plan:FavouriteProjection.Plan,val available:Boolean,val operation:String,val epoch:Long) {
        override fun toString()="[scoped favourites preview]"
    }
    private fun remote(t:ResourceTransaction)=t.names("remote/").map{RemoteRecord.parse(Resource.FAVOURITES,ExactJson.parse(t.get(it)!!))}
    private fun digest(t:ResourceTransaction):String {
        val hash=MessageDigest.getInstance("SHA-256");var size=0L
        for(name in t.names("").sorted()){
            val key=name.toByteArray();val value=t.get(name)!!.toByteArray();size+=key.size+value.size
            if(size>32L*1024*1024)throw FavouriteReviewBudget()
            hash.update(java.nio.ByteBuffer.allocate(8).putInt(key.size).putInt(value.size).array());hash.update(key);hash.update(value)
        }
        return hash.digest().joinToString(""){"%02x".format(it)}
    }
    private fun boundedReads():ResourceStorage=object:ResourceStorage {
        override fun <T> transaction(partition:PartitionKey,resource:Resource,finalCommit:((()->Unit)->Unit),work:(ResourceTransaction)->T):T=storage.transaction(partition,resource,finalCommit){t->
            var size=0L;val seen=mutableSetOf<String>()
            fun view(tx:ResourceTransaction,r:Resource):ResourceTransaction=object:ResourceTransaction by tx {
                override fun at(partition:PartitionKey,resource:Resource):ResourceTransaction {if(partition!=this@ManualFavourites.identity().partition)throw ResourceReset();return view(tx.at(partition,resource),resource)}
                override fun get(key:String):String?=tx.get(key).also{raw->if(raw!=null&&seen.add(r.path+"/"+key)){size+=raw.toByteArray().size;if(size>32L*1024*1024)throw FavouriteReviewBudget()}}
            }
            work(view(t,resource))
        }
    }
    private fun base(raw:String?)=(fields(raw)["baseline"] as? JsonValue.Arr)?.items.orEmpty().map{RemoteRecord.parse(Resource.FAVOURITES,it)}.associateBy{it.key}
    private fun access(ticket:Long):ResourceAccess {
        val delegate=accessFactory()
        return object:ResourceAccess by delegate {
            override fun check(){this@ManualFavourites.check(ticket);delegate.check();if(manager.state.identity?.partition!=delegate.partition)throw StaleSession()}
            override fun commit(block:()->Unit)=delegate.commit({this@ManualFavourites.check(ticket)},{this@ManualFavourites.check(ticket);block()})
            override fun commit(afterWait:()->Unit,block:()->Unit)=delegate.commit({this@ManualFavourites.check(ticket);afterWait()},{this@ManualFavourites.check(ticket);block()})
            override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?):ServerResponse {
                check();return delegate.exchange(resource,path,method,body).also{check()}
            }
        }
    }
    private fun check(ticket:Long){if(epoch.get()!=ticket)throw UserError("Stopped; re-review retained state.")}
    private fun <T> single(block:(Long)->T):T {
        if(disconnectPending.get())throw UserError("Disconnect pending.")
        if(!flight.compareAndSet(false,true))throw UserError("A manual operation is already running.")
        val n=actionTicket()
        try{check(n);return block(n)}catch(e:Exception){status=when(e){is LiveSynchronizationDisabled->"Live synchronization unavailable: client and server readiness remain disabled.";is StaleSession,is ResourceReset,is DatasetChanged,is ExplicitActivationRequired->"Identity changed or activation expired. Work frozen; explicitly reconnect and review.";is ServerFailure->"Server rejected the operation (${e.status}). Pending work retained.";else->"Operation blocked or interrupted. Retained work needs a fresh review."};throw e}
        finally{flight.set(false)}
    }
    /** Explicit refresh only. Accepted C requires four read-only feeds before favourite mutation. */
    fun preview(refresh:Boolean):Preview=single {ticket->
        val p=identity().partition;val s=database.partition(p);val raw=state(s)
        val source=database.syncSnapshot(s,"favorites")
        val rows=source?.second.orEmpty().map{Row.storageSaved(it.payload)}
        val access=try{access(ticket)}catch(_:LiveSynchronizationDisabled){
            status="Preview only. Live resource access is disabled; no resource request was sent."
            return@single Preview(p,s,source,raw,0,"",emptyList(),emptyList(),FavouriteProjection.Plan(emptyList(),listOf("Server inventory unavailable while readiness is disabled"),rows.size),false,uuid(),ticket)
        }
        if(access.partition!=p||!optedIn())throw UserError("Confirm this exact account before reading server collections.")
        val engine=ResourceEngine(access,storage,manager.discover(p.origin).capabilities)
        if(refresh){var pages=0;for(r in Resource.entries){var done=false;while(!done){check(ticket);if(++pages>64)throw UserError("Page budget reached. Review and refresh again.");done=engine.pullPage(r)}}}
        check(ticket)
        val checkedWires=ResourceEngine(access,boundedReads(),manager.discover(p.origin).capabilities).retained(Resource.FAVOURITES)
        storage.transaction(p,Resource.FAVOURITES,{commit->access.commit({check(ticket)},commit)}){t->
            if(t.get("frozen")!=null)throw ResourceReset()
            val hash=digest(t);val remotes=remote(t);val wires=t.names("wire/").map{ExactJson.parse(t.get(it)!!)}
            if(!StructuralJson.equal(JsonValue.Arr(wires),JsonValue.Arr(checkedWires)))throw UserError("Retained requests changed; review again.")
            val plan=FavouriteProjection.plan(rows,remotes,base(raw))
            status="Fresh review required. No changes have been sent or projected."
            Preview(p,s,source,raw,t.partitionVersion,hash,remotes,wires,plan,true,uuid(),ticket)
        }
    }
    private fun validate(v:Preview,t:ResourceTransaction){if(t.partitionVersion!=v.cVersion||digest(t)!=v.digest||t.get("frozen")!=null)throw UserError("Server evidence changed; review again.")}
    /** Local-only decisions must retain C's bootstrap and D staging admission too. */
    private fun validateDecision(v:Preview,t:ResourceTransaction){
        validate(v,t)
        if(!StructuralJson.equal(JsonValue.Arr(v.wires),JsonValue.Arr(t.names("wire/").map{ExactJson.parse(t.get(it)!!)}))||
            !StructuralJson.equal(JsonValue.Arr(v.remote.map{it.json()}),JsonValue.Arr(remote(t).map{it.json()})))throw UserError("Reviewed decision evidence differs from retained originals.")
        for(resource in Resource.entries){val feed=t.at(v.partition,resource)
            if(feed.get("bootstrap")!="1"||feed.get("needs-pull")!=null||feed.get("in-flight")!=null||feed.get("frozen")!=null)throw UserError("Complete the current journal review first.")
        }
        val library=t.at(v.partition,Resource.LIBRARY);val stage=library.get("stage-id")
        if(library.get("stage-aborted")!=null||stage!=null&&library.get("stage-promoted")!=stage)throw UserError("Dataset recovery remains blocked.")
    }
    /** B owner precedes C and credential backing fence. No network in this scope. */
    private fun <T> owner(v:Preview,access:ResourceAccess,block:(ReviewedSource)->T):T {
        val op=database.latestFavouriteOperation(v.scope)
        if(v.plan.uploads>0&&op==null)throw UserError("No owned edit source; review required.")
        val source=op?.let{ReviewedResourceSource.review(database,v.scope,it.id,32L*1024*1024).also{reviewed->if(!reviewed.matches(v.source))throw UserError("Reviewed snapshot differs from preview.")}}?:object:ReviewedSource{override fun <R> withLease(block:(()->Boolean)->R)=block{true}}
        if(database.syncSnapshot(v.scope,"favorites")!=v.source||state(v.scope)!=v.state)throw UserError("Local evidence changed; review again.")
        return block(source)
    }
    /** Queue preparation is version-CAS throughout; only this reviewed builder's own
     * commits may advance the accepted native partition version (+1 per dirty tx). */
    private fun reviewedStorage(v:Preview):ResourceStorage {
        var expected=v.cVersion
        return object:ResourceStorage {
            override fun <T> transaction(partition:PartitionKey,resource:Resource,finalCommit:((()->Unit)->Unit),work:(ResourceTransaction)->T):T {
                if(partition!=v.partition)throw ResourceReset()
                var dirty=false
                val result=storage.transaction(partition,resource,finalCommit){t->
                    if(t.partitionVersion!=expected)throw UserError("Concurrent server evidence changed the reviewed plan.")
                    fun wrapped(tx:ResourceTransaction):ResourceTransaction=object:ResourceTransaction by tx {
                        override fun at(partition:PartitionKey,resource:Resource):ResourceTransaction {if(partition!=v.partition)throw ResourceReset();return wrapped(tx.at(partition,resource))}
                        override fun put(key:String,value:String){dirty=true;tx.put(key,value)}
                        override fun remove(key:String){dirty=true;tx.remove(key)}
                    }
                    work(wrapped(t))
                }
                if(dirty)expected=Math.addExact(expected,1)
                return result
            }
        }
    }
    private fun sendingEngine(v:Preview,access:ResourceAccess,caps:Capabilities,backing:ResourceStorage=storage):ResourceEngine {
        val owned=object:ResourceStorage {
            override fun <T> transaction(partition:PartitionKey,resource:Resource,finalCommit:((()->Unit)->Unit),work:(ResourceTransaction)->T):T =
                database.withFavouriteOwner(v.scope,v.source,v.state){valid->backing.transaction(partition,resource,{commit->finalCommit{if(!valid())throw UserError("Owner changed.");commit()}},work)}
        }
        val network=object:ResourceAccess by access {
            override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?):ServerResponse {
                database.withFavouriteOwner(v.scope,v.source,v.state){valid->if(!valid())throw UserError("Owner changed.")}
                // Both owners have been released before actual I/O. Reacquire B before C ack.
                return access.exchange(resource,path,method,body)
            }
        }
        return ResourceEngine(network,owned,caps)
    }
    fun dispatch(v:Preview,confirmed:Boolean)=single {ticket->
        if(!confirmed||!v.available||!optedIn()||identity().partition!=v.partition||v.epoch!=ticket||v.plan.uploads==0)throw UserError("Explicit current upload review required.")
        val access=access(ticket);if(access.partition!=v.partition)throw StaleSession();access.check();check(ticket)
        val caps=manager.discover(v.partition.origin).capabilities;val reviewed=reviewedStorage(v);val engine=ResourceEngine(access,reviewed,caps)
        // Any unresolved intent requires a separate explicit recovery review, never silent replay.
        if(v.wires.any{val f=(it as JsonValue.Obj).fields;(f["state"] as? JsonValue.Str)?.value!="acked"&&f["resolved_by"]==null})throw UserError("Pending, uncertain or conflicting intent requires recovery first.")
        val uploads=v.plan.changes.filter{it.upload}.take(maximumUploadsPerStep)
        owner(v,access){source->source.withLease{valid->
            if(!valid())throw UserError("Local source changed under its owner lease.")
            reviewed.transaction(v.partition,Resource.FAVOURITES,{commit->access.commit({check(ticket);if(!valid())throw UserError("Source changed.")},commit)}){t->validate(v,t);t.put("phase-f/intent/${v.operation}",ExactJson.encode(ExactJson.obj("digest" to jsonText(v.digest),"review_total_uploads" to JsonValue.Num(v.plan.uploads.toString()),"selected_uploads" to JsonValue.Num(uploads.size.toString()),"changes" to JsonValue.Arr(uploads.map{c->ExactJson.obj("key" to jsonText(c.key),"upload" to JsonValue.Bool(c.upload),"deleted" to JsonValue.Bool(c.deleted),"base" to (c.remote?.json()?:JsonValue.Null),"metadata" to (c.local?.let{FavouriteProjection.metadata(it)}?:ExactJson.obj()))}))))}
        }}
        // A review intent is durable before preparing/sending. Each item gets a deterministic UUID.
        for((index,change) in uploads.withIndex()) {
            status="Preparing reviewed favourite ${index+1}/${uploads.size} of ${v.plan.uploads}…"
            check(ticket)
            owner(v,access){source->
                val op=database.latestFavouriteOperation(v.scope)?:throw UserError("Owned operation missing.")
                val id=java.util.UUID.nameUUIDFromBytes((v.operation+change.key).toByteArray()).toString()
                // Contract requires UUIDv4; retain a generated operation per item before C enqueue.
                val marker="phase-f/item/$id"
                val operation=reviewed.transaction(v.partition,Resource.FAVOURITES,{commit->access.commit({check(ticket)},commit)}){t->t.get(marker)?:uuid().also{t.put(marker,it)}}
                engine.prepare(Resource.FAVOURITES,ApprovedResourceIntent(operation,op.record.revision,change.key,change.local?.kind?:change.remote!!.kind,change.deleted,
                    if(change.deleted)ExactJson.obj()else FavouriteProjection.metadata(change.local!!),op.id),source,change.remote?.json()?:JsonValue.Null)
            }
        }
        val sender=sendingEngine(v,access,caps,reviewed)
        var batches=0;var pages=0
        while(true){check(ticket);if(batches==maxBatches)break;batches++;status="Sending bounded favourites batch $batches…"
            when(sender.pushOne(Resource.FAVOURITES)){
                PushProgress.EMPTY->break
                PushProgress.ACKNOWLEDGED->{var done=false;while(!done){check(ticket);if(++pages>64)throw UserError("Pull budget reached. Retained work needs review.");done=sender.pullPage(Resource.FAVOURITES)}}
                PushProgress.SPLIT->Unit
                else->throw UserError("Unknown or delayed outcome retained. Review before resuming.")
            }
        }
        check(ticket)
        // Materialization is a second explicit review, because sends may encounter remote CAS changes.
        status="Dispatch finished. Reviewed step: ${uploads.size} of ${v.plan.uploads} upload changes. Refresh to review remaining local work and outcomes."
    }
    fun project(v:Preview,confirmed:Boolean)=single {ticket->materialize(v,confirmed,ticket)}
    private fun materialize(v:Preview,confirmed:Boolean,ticket:Long){
        if(!confirmed||!v.available||!optedIn()||identity().partition!=v.partition||v.epoch!=ticket||v.plan.uploads>0)throw UserError("Review downloads separately after pending uploads.")
        val changed=v.plan.changes.map{it.key}.toSet()
        if(v.wires.any{val f=(it as JsonValue.Obj).fields;f["state"]!=jsonText("acked")&&f["resolved_by"]==null&&((f["mutation"] as JsonValue.Obj).fields["key"] as JsonValue.Str).value in changed})throw UserError("Resolve retained work for these keys before projection.")
        val access=access(ticket);if(access.partition!=v.partition)throw StaleSession()
        val rows=v.source?.second.orEmpty().map{Row.storageSaved(it.payload)}.toMutableList()
        for(c in v.plan.changes.filter{!it.upload}){val index=rows.indexOfFirst{runCatching{FavouriteProjection.key(it)==c.key}.getOrDefault(false)}
            if(c.deleted){if(index>=0)rows.removeAt(index)}else{val remote=FavouriteProjection.row(c.remote!!);if(index>=0)rows[index]=rows[index].copy(title=remote.title,artist=remote.artist,album=remote.album)else rows+=remote}}
        val baseline=base(v.state).toMutableMap()
        // Advance only entries whose values were actually reconciled. A blocked conflict must
        // never become an apparently clean base on the next preview.
        for(remote in v.remote) {
            if(remote.quarantined||v.wires.any{val f=(it as JsonValue.Obj).fields;f["state"]!=jsonText("acked")&&f["resolved_by"]==null&&(f["mutation"] as JsonValue.Obj).fields["key"]==jsonText(remote.key)})continue
            val local=rows.singleOrNull{runCatching{FavouriteProjection.key(it)==remote.key}.getOrDefault(false)}
            if(remote.deleted){if(local==null&&remote.key in baseline)baseline[remote.key]=remote}
            else if(local!=null&&runCatching{FavouriteProjection.row(remote);StructuralJson.equal(FavouriteProjection.metadata(local),remote.metadata)}.getOrDefault(false))baseline[remote.key]=remote
        }
        val stamp=if(v.plan.blocked.isEmpty())"last_success"else"last_partial_confirmation"
        val next=jsonEncode(fields(v.state)+mapOf("baseline" to JsonValue.Arr(baseline.values.map{it.json()}),stamp to JsonValue.Num(System.currentTimeMillis().toString())))
        database.syncProject(v.scope,v.source,v.state,next,rows){commitB->
            storage.transaction(v.partition,Resource.FAVOURITES,{commitC->access.commit({check(ticket)},{commitB();commitC()})}){t->validate(v,t)}
        }
        status="Confirmed favourites materialized. No echo outbox created."
    }
    private fun decision(v:Preview,key:String,choice:String,access:ResourceAccess,ticket:Long):PendingEdit {
        val evidence=ExactJson.encode(ExactJson.obj("archive_version" to JsonValue.Num("2"),"partition" to ExactJson.obj("origin" to jsonText(v.partition.origin.value),"deployment" to jsonText(v.partition.deployment),"account" to jsonText(v.partition.account),"generation" to jsonText(v.partition.generation)),"review" to jsonText(v.operation),"digest" to jsonText(v.digest),
            "local_record" to (v.source?.first?.let{ExactJson.obj("payload" to jsonText(it.payload),"revision" to JsonValue.Num(it.revision.toString()),"deleted" to JsonValue.Bool(it.deleted))}?:JsonValue.Null),"state" to (v.state?.let(::jsonText)?:JsonValue.Null),"remote" to JsonValue.Arr(v.remote.map{it.json()}),"wires" to JsonValue.Arr(v.wires)))
        return database.favouriteDecision(v.scope,v.source,v.state,v.operation,key,choice,evidence){commitB->
            storage.transaction(v.partition,Resource.FAVOURITES,{commitC->access.commit({check(ticket)},{commitB();commitC()})}){validateDecision(v,it)}
        }
    }
    private fun conflictReview(v:Preview,key:String,confirmed:Boolean,ticket:Long):RemoteRecord {
        if(!confirmed||!v.available||!optedIn()||identity().partition!=v.partition||v.epoch!=ticket)throw UserError("Fresh exact conflict review required.")
        val r=v.remote.singleOrNull{it.key==key}?:throw UserError("Refresh the current server entry first.")
        if(r.quarantined)throw UserError("Quarantine remains blocked.")
        if(!r.deleted)FavouriteProjection.row(r)
        val locals=v.source?.second.orEmpty().map{Row.storageSaved(it.payload)}.filter{runCatching{FavouriteProjection.key(it)==key}.getOrDefault(false)}
        if(locals.size>1)throw UserError("Duplicate owned identities remain retained and blocked.")
        locals.singleOrNull()?.let{FavouriteProjection.metadata(it)}
        val unresolved=v.wires.filter{val f=(it as JsonValue.Obj).fields;f["state"]!=jsonText("acked")&&f["resolved_by"]==null&&((f["mutation"] as JsonValue.Obj).fields["key"]==jsonText(key))}
        if(unresolved.size>1||unresolved.any{(it as JsonValue.Obj).fields["state"]!=jsonText("conflict")})throw UserError("Pending or uncertain request requires explicit recovery first.")
        return r
    }
    fun reconcile(v:Preview,key:String,keepLocal:Boolean,confirmed:Boolean)=single {ticket->
        if(!keepLocal)throw UserError("Use the separately reviewed server-value action.")
        val r=conflictReview(v,key,confirmed,ticket);val access=access(ticket)
        val local=v.source?.second.orEmpty().map{Row.storageSaved(it.payload)}.singleOrNull{runCatching{FavouriteProjection.key(it)==key}.getOrDefault(false)}
        val child=decision(v,key,"keep-local",access,ticket)
        val source=database.decisionSource(v.scope,child,v.source,v.state)
        // One stable C operation per immutable B child; no invented UUID-only lineage.
        val intent=ApprovedResourceIntent(child.id,child.record.revision,key,r.kind,local==null,local?.let{FavouriteProjection.metadata(it)}?:ExactJson.obj(),child.id)
        val reviewed=reviewedStorage(v)
        source.withLease{valid->reviewed.transaction(v.partition,Resource.FAVOURITES,{commit->access.commit({check(ticket);if(!valid())throw UserError("Source changed.")},commit)}){validateDecision(v,it)}}
        val engine=ResourceEngine(access,reviewed,manager.discover(v.partition.origin).capabilities)
        val previous=v.wires.singleOrNull{val f=(it as JsonValue.Obj).fields;f["state"]==jsonText("conflict")&&f["resolved_by"]==null&&((f["mutation"] as JsonValue.Obj).fields["key"]==jsonText(key))}
        if(previous!=null)engine.reconcile(Resource.FAVOURITES,(((previous as JsonValue.Obj).fields.getValue("intent") as JsonValue.Obj).fields.getValue("operation") as JsonValue.Str).value,intent,r.json(),true,source)
        else engine.prepare(Resource.FAVOURITES,intent,source,r.json())
        status="Reviewed B-owned reconciliation prepared. Refresh and resume exact pending bytes manually."
    }
    fun acceptRemote(v:Preview,key:String,confirmed:Boolean)=single {ticket->
        val r=conflictReview(v,key,confirmed,ticket);val access=access(ticket)
        val child=decision(v,key,"use-server",access,ticket)
        val source=database.decisionSource(v.scope,child,v.source,v.state)
        // Archive only this exact conflict; no replacement wire or server mutation is created.
        source.withLease{valid->storage.transaction(v.partition,Resource.FAVOURITES,{commit->access.commit({check(ticket);if(!valid())throw UserError("Source changed.")},commit)}){t->
            validateDecision(v,t)
            // Archive native evidence, never a caller-owned projection of a wire.
            for(name in t.names("wire/")){val f=jsonObject(t.get(name)!!)
                if(f["state"]==jsonText("conflict")&&f["resolved_by"]==null&&(f["mutation"] as JsonValue.Obj).fields["key"]==jsonText(key)){
                    t.put(name,jsonEncode(f+("resolved_by" to jsonText(child.id))))
                }
            }
            t.put("phase-f/accepted-server/${child.id}",ExactJson.encode(ExactJson.obj("source_operation" to jsonText(child.id),"key" to jsonText(key),"remote" to r.json(),"review" to jsonText(v.operation))))
        }}
        // Crash between C decision and B projection leaves both original evidence and a durable
        // decision. A fresh explicit server review completes projection; no implicit startup work.
        val current=storage.transaction(v.partition,Resource.FAVOURITES,{commit->access.commit({check(ticket)},commit)}){t->
            if(t.partitionVersion!=Math.addExact(v.cVersion,1)||t.get("remote/$key")?.let{!StructuralJson.equal(ExactJson.parse(it),r.json())}!=false)throw UserError("Server evidence changed after decision; review again.")
            v.copy(cVersion=t.partitionVersion,digest=digest(t),wires=t.names("wire/").map{ExactJson.parse(t.get(it)!!)})
        }
        val local=v.source?.second.orEmpty().map{Row.storageSaved(it.payload)}.singleOrNull{runCatching{FavouriteProjection.key(it)==key}.getOrDefault(false)}
        materialize(current.copy(plan=FavouriteProjection.Plan(listOf(FavouriteProjection.Change(key,local,r,false,r.deleted)),v.plan.blocked,v.plan.retained)),true,ticket)
    }
    fun resume(v:Preview,confirmed:Boolean)=single {ticket->
        if(!confirmed||!optedIn()||identity().partition!=v.partition||v.epoch!=ticket)throw UserError("Current exact retry review required.")
        val access=access(ticket);val engine=sendingEngine(v,access,manager.discover(v.partition.origin).capabilities,reviewedStorage(v))
        if(database.syncSnapshot(v.scope,"favorites")!=v.source||state(v.scope)!=v.state)throw UserError("Local evidence changed; retry blocked.")
        storage.transaction(v.partition,Resource.FAVOURITES,{commit->access.commit(commit)}){validate(v,it)}
        if(v.wires.any{(it as JsonValue.Obj).fields["state"]==jsonText("sending")})throw UserError("Review unknown outcome recovery first.")
        var pages=0
        repeat(maxBatches){check(ticket);when(engine.pushOne(Resource.FAVOURITES)){
            PushProgress.EMPTY->{if(engine.retained(Resource.FAVOURITES).any{val f=(it as JsonValue.Obj).fields;f["state"]!=jsonText("acked")&&f["resolved_by"]==null})throw UserError("Pending backoff or conflict retained; no success claimed.");status="Pending batches finished. Refresh and review projection.";return@single}
            PushProgress.ACKNOWLEDGED->{var done=false;while(!done){check(ticket);if(++pages>64)throw UserError("Pull budget reached.");done=engine.pullPage(Resource.FAVOURITES)}}
            PushProgress.SPLIT->Unit
            else->throw UserError("Backoff, conflict or uncertain outcome retained.")
        }}
        throw UserError("Batch budget reached; retained for review.")
    }
    fun recover(v:Preview,confirmed:Boolean)=single {ticket->
        if(!confirmed||!v.available||identity().partition!=v.partition||!optedIn()||v.epoch!=ticket)throw UserError("Review retained exact intent first.")
        val access=access(ticket);val engine=sendingEngine(v,access,manager.discover(v.partition.origin).capabilities,reviewedStorage(v))
        if(database.syncSnapshot(v.scope,"favorites")!=v.source||state(v.scope)!=v.state)throw UserError("Local evidence changed.")
        storage.transaction(v.partition,Resource.FAVOURITES,{commit->access.commit({check(ticket)},commit)}){validate(v,it)}
        // Only uncertain same-partition bytes become ready. Conflicts/quarantine stay blocked.
        engine.recoverInterrupted(Resource.FAVOURITES,true);status="Exact pending requests retained for explicit bounded resume. Refresh and review."
    }
}
