package org.groovedl.android

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.text.InputType
import android.view.View
import android.widget.*
import org.groovedl.server.*
import java.util.concurrent.Executor

/** Used by actual Settings. Test composition supplies the same component, never a release bypass. */
class ServerSyncUi(private val activity:Activity,private val sync:ManualFavourites,private val executor:Executor) {
    private var dialog:AlertDialog?=null
    private var closed=false
    private var confirmation:AlertDialog?=null
    private var discoveryAttempt=0L
    private var liveStatus:TextView?=null
    private var lastRendered:PartitionKey?=null
    private val progressListener:(String)->Unit={text->activity.runOnUiThread{if(!closed){liveStatus?.text=text;if(dialog?.isShowing==true&&lastRendered!=sync.manager.state.identity?.partition)show()}}}
    init{sync.progress=progressListener}
    private var lastFailure:String?=null
    private var preview:ManualFavourites.Preview?=null
    private fun column()=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setPadding(28,16,28,16)}
    private fun label(text:String)=TextView(activity).apply{this.text=text;textSize=15f;setTextColor(Color.WHITE);setPadding(0,10,0,10)}
    private fun button(parent:LinearLayout,text:String,action:()->Unit){parent.addView(Button(activity).apply{this.text=text;setOnClickListener{runCatching(action).onFailure{complete(dialog,Result.failure(it))}}})}
    private fun open(title:String,body:LinearLayout){lastRendered=sync.manager.state.identity?.partition;confirmation?.dismiss();confirmation=null;dialog?.dismiss();dialog=AlertDialog.Builder(activity).setTitle(title).setView(ScrollView(activity).apply{addView(body)}).setNegativeButton("Stop and close"){_,_->pause()}.show().also{it.setOnCancelListener{pause()}}}
    private fun confirm(message:String,action:()->Unit){
        val reviewedEpoch=sync.operationEpoch();val parent=dialog
        confirmation?.dismiss();confirmation=AlertDialog.Builder(activity).setTitle("Confirm exact destination").setMessage(message).setNegativeButton("Cancel",null).setPositiveButton("Confirm"){_,_->
            if(!closed&&!activity.isDestroyed&&dialog===parent&&parent?.isShowing==true&&sync.operationEpoch()==reviewedEpoch)action()
        }.show()
    }
    private fun complete(parent:AlertDialog?,result:Result<Unit>){activity.runOnUiThread{if(!closed&&!activity.isDestroyed&&dialog===parent&&parent?.isShowing==true){
        lastFailure=result.exceptionOrNull()?.let{error->preview=null;when(error){
            is CooldownRequired->"Server cooldown. Retry in ${error.remainingMillis/1000+if(error.remainingMillis%1000>0)1 else 0} seconds. No automatic retry."
            is ServerFailure->if(error.status==429)"Server cooldown. Retry after ${error.retrySeconds?:300} seconds. No automatic retry."else if(error.status==401)"Server session expired or was revoked. Explicit activation and review required."else"Server rejected the operation (${error.status}). Retained work is unchanged."
            is FavouriteReviewBudget->"Review byte budget exceeded. Originals and pending data retained; no truncation or automatic repair."
            is LiveSynchronizationDisabled->"Live resource access is disabled. Nothing transmitted or discarded."
            is StorageFailure->"Secure storage is blocked. Complete local disconnect recovery before activation."
            else->"Action blocked or interrupted. Recheck identity, readiness and fresh retained evidence."
        }}
        show()
    }}}
    private fun work(action:()->Unit){val reviewedEpoch=sync.operationEpoch();val parent=dialog;executor.execute{complete(parent,runCatching{sync.runUiAction(reviewedEpoch,action)})}}
    private fun disconnect(){
        val parent=dialog;val action=runCatching{sync.disconnectAction()}.getOrElse{complete(parent,Result.failure(it));return}
        preview=null;executor.execute{complete(parent,runCatching(action))}
    }
    private fun destination(p:PartitionKey?=sync.manager.state.identity?.partition):String=p?.let{"${it.origin.value}\nDeployment: ${it.deployment}\nAccount: ${it.account}\nGeneration: ${it.generation}"}?:"No active server identity. Startup requires explicit activation."
    fun show(){
        if(preview?.epoch!=sync.operationEpoch()||preview?.partition!=sync.manager.state.identity?.partition)preview=null
        val body=column();liveStatus=label(sync.status);body.addView(liveStatus);lastFailure?.let{body.addView(label(it))};body.addView(label("GrooveDL Server · manual favourites\n${destination()}\n${sync.status}"))
        body.addView(label("Last confirmed success: ${sync.lastSuccess()?.let{java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it))}?:"none for this active account"}"))
        body.addView(label("Live synchronization is unavailable in this build. Provider sign-in and your local music stay separate. No startup or background synchronization."))
        if(sync.manager.state.identity==null)button(body,"Connect to GrooveDL Server"){login()} else {
            button(body,if(sync.optedIn())"Manual favourites: On"else"Manual favourites: Off"){val p=sync.manager.state.identity!!.partition;val enable=!sync.optedIn();confirm("${destination(p)}\nChange manual favourites opt-in? This does not authorize copying or transmitting data."){work{sync.optIn(enable,p)}}}
            button(body,"Review local ownership"){ownership()}
            button(body,"Account favourites"){favourites()}
            button(body,"Refresh inventory and preview"){work{preview=sync.preview(true)}}
            button(body,"Stop current work"){sync.stop();preview=null;show()}
            button(body,"Disconnect and retain data"){disconnect()}
        }
        button(body,"Retained accounts and recovery"){retained()}
        if(sync.manager.state.identity==null)button(body,"Complete local disconnect"){disconnect()}
        preview?.let{v->
            body.addView(label("Exact preview · ${v.operation}\nOwned local: ${v.plan.retained}\nUpload changes: ${v.plan.uploads}\nDownload changes: ${v.plan.downloads}\nExplicit removals: ${v.plan.removals}\nBlocked: ${v.plan.blocked.size}\nRetained intents: ${v.wires.size}\n${v.plan.blocked.distinct().joinToString("\n")}\nOther resources have no product dispatcher. Accepted C bootstrap reads four journals; writes are favourites only."))
            val states=v.wires.filter{(it as JsonValue.Obj).fields["resolved_by"]==null}.map{((it as JsonValue.Obj).fields["state"] as JsonValue.Str).value}
            body.addView(label("Pending: ${states.count{it=="ready"}} · Unknown: ${states.count{it=="sending"}} · Conflicts: ${states.count{it=="conflict"}} · Stopped: ${states.count{it=="stopped"}} · Resolved evidence: ${v.wires.count{(it as JsonValue.Obj).fields["resolved_by"]!=null}}"))
            if(v.available){
                button(body,"Inspect exact changes and conflicts"){details(v,0)}
                button(body,"Confirm manual upload"){confirm("${destination()}\nNext ${minOf(v.plan.uploads,sync.maximumUploadsPerStep)} of ${v.plan.uploads} exact upload changes; remaining local work stays retained; ${v.plan.removals} total planned removals. No automatic conflict overwrite."){work{sync.dispatch(v,true);preview=null}}}
                button(body,"Confirm account projection"){confirm("${destination()}\n${v.plan.downloads} reviewed download changes; ${v.plan.removals} total planned removals. Local originals stay retained."){work{sync.project(v,true);preview=null}}}
                button(body,"Review uncertain outcome recovery"){confirm("${destination()}\nA request may already have committed. Retain and recover exact same-partition bytes? Conflicts remain blocked."){work{sync.recover(v,true);preview=null}}}
                button(body,"Resume reviewed pending batches"){confirm("${destination()}\nRetry retained exact requests, subject to backoff and current identity? New local edits require another review."){work{sync.resume(v,true);preview=null}}}
            }
        }
        open("Synchronization",body)
    }
    private fun details(v:ManualFavourites.Preview,page:Int) {
        val body=column();val entries=(v.plan.changes.map{it.key}+v.remote.map{it.key}).distinct();val start=page*20
        body.addView(label("${destination()}\nShowing ${start+1}–${minOf(start+20,entries.size)} of ${entries.size}. Review ${v.operation}. No action runs without confirmation."))
        for(key in entries.drop(start).take(20)){
            val r=v.remote.singleOrNull{it.key==key};val change=v.plan.changes.singleOrNull{it.key==key}
            body.addView(label("$key\n${if(r?.quarantined==true)"Quarantine — blocked"else if(r?.deleted==true)"Server tombstone"else if(change==null)"Unchanged or conflict — retained"else if(change.upload)if(key in v.plan.changes.filter{it.upload}.take(sync.maximumUploadsPerStep).map{it.key})"Upload in this step"else"Retained for later manual step"else"Download"}${if(change?.deleted==true)" · removal"else""}"))
            val locals=v.source?.second.orEmpty().map{Row.storageSaved(it.payload)}.filter{runCatching{FavouriteProjection.key(it)==key}.getOrDefault(false)}
            val local=locals.singleOrNull()
            val serverTitle=r?.let{runCatching{FavouriteProjection.row(it).title}.getOrNull()}
            body.addView(label("Local: ${local?.title?:"absent"}\nServer: ${serverTitle?:"absent, tombstone or unsupported"}\nServer revision: ${r?.revision?:0}"))
            val unresolved=v.wires.map{(it as JsonValue.Obj).fields}.filter{it["state"]!=jsonText("acked")&&it["resolved_by"]==null&&(it["mutation"] as JsonValue.Obj).fields["key"]==jsonText(key)}
            if(locals.size<=1&&(local==null||runCatching{FavouriteProjection.metadata(local)}.isSuccess)&&r!=null&&!r.quarantined&&(r.deleted||runCatching{FavouriteProjection.row(r)}.isSuccess)&&unresolved.size<=1&&unresolved.all{it["state"]==jsonText("conflict")}){
                button(body,"Keep owned local value: $key"){confirm("${destination()}\nExplicitly reconcile this key against the exact displayed server revision ${r.revision}? Deletion remains deletion; no send until manual resume."){work{sync.reconcile(v,key,true,true);preview=null}}}
                button(body,"Use server value: $key"){confirm("${destination()}\nReplace/remove this account-owned value at server revision ${r.revision}? Original local/outbox evidence remains retained. The exact conflicted request and original evidence will be retained with your decision. Pending or uncertain requests require recovery first."){work{sync.acceptRemote(v,key,true);preview=null}}}
            }
        }
        val pending=v.wires.map{(it as JsonValue.Obj).fields}
        for(f in pending){val mutation=(f["mutation"] as JsonValue.Obj).fields;body.addView(label("${if(f["resolved_by"]!=null)"Resolved · original evidence retained"else "Retained "+(f["state"] as JsonValue.Str).value}: ${(mutation["key"] as JsonValue.Str).value} · deletion=${mutation["deleted"]}"))}
        if(start+20<entries.size)button(body,"Next 20 reviewed entries"){details(v,page+1)}
        if(page>0)button(body,"Previous reviewed entries"){details(v,page-1)}
        open("Favourites review",body)
    }
    private fun retained(){
        val body=column();body.addView(label("No frozen or disconnected account is automatically adopted, cleared or reissued. Generation recovery remains blocked pending full six-journal/operator review."))
        for((scope,p) in sync.database.syncPartitions())button(body,"${p.origin.value} · ${p.account} · ${p.generation}"){
            val view=column();view.addView(label("${p.origin.value}\nDeployment ${p.deployment}\nAccount ${p.account}\nGeneration ${p.generation}\nRetained owned favourites: ${sync.database.syncCount(scope,"favorites")}\nImmutable local operations: ${sync.database.outbox(scope).size}\nRead only. No reassignment or transmission."));open("Retained account evidence",view)
        }
        open("Retained accounts",body)
    }
    private fun ownership(){
        val review=sync.reviewOwnership();val source=review.source
        val body=column();body.addView(label("${destination(review.partition)}\nUnowned favourites: ${source?.second?.size?:0}\nRecovery sources: ${sync.database.recovery().size}\nCopy only after exact review. No upload on adoption. Unsupported identities remain blocked; no inferred mapping. Original files and entries remain retained."))
        for((key,title) in listOf("artists" to "artists","albums" to "albums"))sync.database.syncSnapshot(LocalMusicDatabase.UNOWNED,key)?.let{other->button(body,"Copy selected verified $title (${other.second.size})"){copySource(sync.reviewOwnership(key),0)}}
        if(source!=null)button(body,"Copy selected verified favourites"){copySource(review,0)}
        if(source!=null)button(body,"Confirm owned copy"){confirm("${destination(review.partition)}\nCopy ${source.second.size} occurrences at source revision ${source.first.revision}? Existing destination cannot be overwritten."){work{sync.adopt(review,true);preview=null}}}
        open("Local ownership",body)
    }
    private fun copySource(review:ManualFavourites.OwnershipReview,page:Int){
        val source=review.source?:return;val body=column()
        body.addView(label("${destination(review.partition)}\nExplicit copy only. Original local entries retained. Unverified identities remain blocked."))
        for(entry in source.second.drop(page*20).take(20)){val row=Row.storageSaved(entry.payload);button(body,"Copy ${row.title}"){confirm("${destination(review.partition)}\nCopy this exact local occurrence into this account? No transmission yet."){work{sync.copy(review,entry.id,true);preview=null}}}}
        if((page+1)*20<source.second.size)button(body,"Next local favourites"){copySource(review,page+1)}
        open("Select owned favourites",body)
    }
    fun favourites(){
        val attempt=runCatching{sync.reviewOwnership()};if(attempt.exceptionOrNull() is FavouriteReviewBudget){complete(dialog,Result.failure(attempt.exceptionOrNull()!!));return}
        val review=attempt.getOrNull()
        val body=column();body.addView(label("${destination(review?.partition)}\nAccount-owned favourites are separate from local originals. Edits remain local until manual review."))
        val entries=review?.target?.second.orEmpty()
        for(entry in entries){val row=Row.storageSaved(entry.payload);body.addView(label(row.title));button(body,"Remove owned favourite: ${row.title}"){confirm("${destination(review!!.partition)}\nRemove this exact owned occurrence locally? Transmission requires another exact review."){work{sync.remove(review,entry.id,true);preview=null}}}}
        if(entries.isEmpty())body.addView(label("No account-owned favourites. Local library and playback remain available."))
        open("Account favourites",body)
    }
    private fun login(){
        val body=column()
        fun field(hint:String,password:Boolean=false)=EditText(activity).apply{this.hint=hint;isSaveEnabled=false;inputType=if(password)InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT;body.addView(this)}
        val origin=field("HTTPS server origin");val user=field("Server username");val password=field("Independent server password",true);val invite=field("Invitation (new account only)")
        body.addView(label("Independent GrooveDL Server sign-in. Never use a provider token. No resource requests or music adoption on login."))
        button(body,"Discover and review identity"){
            val text=origin.text.toString();val username=user.text.toString();val secret=password.text.toString();val invitation=invite.text.toString().takeIf{it.isNotBlank()};password.text.clear()
            val requestEpoch=sync.operationEpoch();val parent=dialog;val attempt=++discoveryAttempt
            executor.execute{val found=runCatching{sync.manager.discover(ServerOrigin.parse(text))};activity.runOnUiThread{
                if(closed||activity.isDestroyed||dialog!==parent||parent?.isShowing!=true||sync.operationEpoch()!=requestEpoch||discoveryAttempt!=attempt)return@runOnUiThread
                found.fold(onSuccess={d->confirm("${d.origin.value}\nDeployment: ${d.dataset.deployment}\nGeneration: ${d.dataset.generation}\nAuthenticate this independent server account? No synchronization follows."){work{sync.stop();sync.manager.login(d.origin,d.dataset.deployment,true,LoginInput(username,secret,"GrooveDL Android",invitation));sync.activationComplete();preview=null}}},onFailure={Toast.makeText(activity,"Discovery blocked. Check the HTTPS origin and certificate.",Toast.LENGTH_LONG).show()})
            }}
        }
        button(body,"Explicitly activate stored session"){
            val text=origin.text.toString()
            val requestEpoch=sync.operationEpoch();val parent=dialog;val attempt=++discoveryAttempt
            executor.execute{val found=runCatching{sync.manager.discover(ServerOrigin.parse(text))};activity.runOnUiThread{
                if(!closed&&!activity.isDestroyed&&dialog===parent&&parent?.isShowing==true&&sync.operationEpoch()==requestEpoch&&discoveryAttempt==attempt)found.fold(onSuccess={d->confirm("${d.origin.value}\nDeployment: ${d.dataset.deployment}\nGeneration: ${d.dataset.generation}\nExplicitly activate the independently stored server session? Review the returned account before any ownership or transmission."){work{sync.stop();sync.manager.activateStored(d.origin,d.dataset.deployment,true);sync.activationComplete();preview=null}}},onFailure={Toast.makeText(activity,"Stored activation blocked; verify HTTPS identity or use fresh login.",Toast.LENGTH_LONG).show()})
            }}
        }
        open("Independent server sign-in",body)
    }
    fun pause(){sync.stop();discoveryAttempt++;preview=null;confirmation?.dismiss();dialog?.dismiss()}
    fun close(){closed=true;if(sync.progress===progressListener)sync.progress=null;pause();dialog?.dismiss()}
}
