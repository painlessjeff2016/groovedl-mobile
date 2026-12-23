package org.groovedl.android

import android.content.Context
import android.text.InputFilter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.groovedl.server.*
import java.util.concurrent.Executor

/** Isolated review surface. No navigation registration, playback, provider login or implicit actions. */
class MappingReviewPanel(context:Context,private val workflow:MappingCandidateWorkflow,
    private val review:MappingSearch,private val executor:Executor):LinearLayout(context) {
    private val status=TextView(context)
    val query=EditText(context).apply{hint="Search catalogue (300 characters maximum)";filters=arrayOf(InputFilter.LengthFilter(300))}
    val search=Button(context).apply{text="Search catalogue"}
    val keep=Button(context).apply{text="Keep unresolved / cancel"}
    val unmap=Button(context).apply{text="Remove mapping";isEnabled=review.revision>0}
    val archivePending=Button(context).apply{text="Archive pending assertion (outcome may be unknown)";isEnabled=review.pendingState in setOf("ready","sending")}
    private val candidates=LinearLayout(context).apply{orientation=VERTICAL}
    private var epoch=0;private var closed=false
    init {
        orientation=VERTICAL
        addView(TextView(context).apply{text="Original recording\n${review.source.title}\nCredits: ${review.source.creditedArtists.joinToString()}\n${review.source.album}\nDuration: ${review.source.duration?.takeIf{it>0}?.let{"$it ms"}?:"unknown"}; version: ${review.source.version.ifBlank{"unknown"}}; explicit: ${review.source.explicit?:"unknown"}\n${review.source.source.provider}/${review.source.source.kind}/${review.source.source.id}\nProvenance: ${review.source.provenance}\nChannel/display text is not verified artist identity. Suggestions are not exhaustive or stream authorization."})
        addView(TextView(context).apply{text="Observed mapping revision: ${review.revision}\nCurrent target: ${review.observedMapping?.target?.let{"${it.provider}/${it.kind}/${it.id}"}?:"unmapped / never mapped"}\nPending: ${review.pendingState?:"none"}\nConflict target: ${review.conflictCurrent?.target?.let{"${it.provider}/${it.kind}/${it.id}"}?:"none / unmapped"}\nConflicts require refreshed journal state and a new explicit review."})
        addView(query);addView(search);addView(status);addView(candidates);addView(unmap);addView(archivePending);addView(keep)
        search.setOnClickListener {
            val token=++epoch;val input=query.text.toString();search.isEnabled=false
            executor.execute {
                try{val results=workflow.search(review,input);post{if(!closed&&token==epoch)try{workflow.deliver(review,results){render(results)}}catch(_:Exception){failReview()}}}
                catch(_:Exception){post{if(!closed&&token==epoch)failReview()}}
            }
        }
        archivePending.setOnClickListener{performConfirmation{workflow.archivePending(review,true)}}
        keep.setOnClickListener{closed=true;epoch++;workflow.cancel();status.text="Original retained; no mapping changed.";candidates.removeAllViews()}
        unmap.setOnClickListener{performConfirmation{workflow.unmap(review,true)}}
    }
    private fun render(results:List<MappingCandidate>) {
        search.isEnabled=true;candidates.removeAllViews();status.text=if(results.isEmpty())"No candidates in this bounded search. Keep unresolved or adjust your query."else"Review a recording explicitly. Nothing is preselected."
        for(candidate in results) {
            val r=candidate.recording
            candidates.addView(TextView(context).apply{text="Candidate\n${r.title}\n${r.artists.joinToString()}\n${r.album}\nDuration: ${r.duration?.let{"$it ms"}?:"unknown"}\nVersion: ${r.version.ifBlank{"unknown"}}; explicit: ${r.explicit?:"unknown"}\n${r.ref.provider}/${r.ref.kind}/${r.ref.id}\n${candidate.reasons.joinToString("\n")}"})
            candidates.addView(Button(context).apply{text="Use this recording";setOnClickListener{performConfirmation{workflow.use(review,candidate,true)}}})
        }
    }
    private fun performConfirmation(action:()->Unit) {
        if(closed)return
        val token=++epoch;search.isEnabled=false;unmap.isEnabled=false;candidates.removeAllViews()
        executor.execute{try{action();post{if(token==epoch){closed=true;status.text="Explicit mapping assertion retained locally. Refresh the journal and review afresh before another assertion. Playback and original records are unchanged."}}}
            catch(_:Exception){post{if(token==epoch)failReview()}}}
    }
    private fun failReview(){search.isEnabled=true;status.text="Account, mapping, network or catalogue changed/unavailable. Review afresh; original data is retained."}
}
