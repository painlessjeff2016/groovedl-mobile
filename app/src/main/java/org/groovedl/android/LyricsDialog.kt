package org.groovedl.android

import android.app.Dialog
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController

/** Lyrics scroll independently; the Now Playing layout and audio session stay intact. */
@UnstableApi
class LyricsDialog(private val activity:ComponentActivity,private val app:GrooveApplication,private val player:()->MediaController?,private val resolve:(String)->Row?) : Dialog(activity) {
    private val handler=Handler(Looper.getMainLooper())
    private val ink=Color.rgb(247,244,246);private val muted=Color.rgb(163,157,163);private val accent=Color.rgb(250,75,103)
    private val root=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL;setBackgroundColor(Color.rgb(22,19,25)) }
    private val title=text("Lyrics",22).apply { setSingleLine();ellipsize=TextUtils.TruncateAt.MARQUEE;marqueeRepeatLimit=-1;isSelected=true }
    private val artist=text("",15)
    private val state=text("",12)
    private val scroll=ScrollView(context)
    private val body=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL;setPadding(0,dp(20),0,dp(60)) }
    private val follow=Button(context).apply { text="Following lyrics";setOnClickListener { following=true;active=-2;updateHighlight() } }
    private var following=true
    private var document:LyricsDocument?=null
    private var active=-2
    private var mediaId:String?=null
    private var accountGeneration=-1
    private var request=0
    private val rows=ArrayList<TextView>()
    init {
        val header=LinearLayout(context).apply { gravity=Gravity.CENTER_VERTICAL }
        header.addView(title,LinearLayout.LayoutParams(0,-2,1f))
        header.addView(Button(context).apply { text="Close";setOnClickListener { dismiss() } },LinearLayout.LayoutParams(-2,dp(48)))
        root.addView(header);root.addView(artist);root.addView(state)
        scroll.addView(body);root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f));root.addView(follow,LinearLayout.LayoutParams(-1,dp(48)))
        scroll.setOnTouchListener { _,event ->
            if(event.actionMasked==android.view.MotionEvent.ACTION_DOWN){following=false;follow.text="Follow lyrics"};false
        }
        setContentView(root)
        setOnDismissListener { request++;handler.removeCallbacksAndMessages(null) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view,insets ->
            val bars=insets.getInsets(WindowInsetsCompat.Type.systemBars());view.setPadding(bars.left+dp(24),bars.top+dp(12),bars.right+dp(24),bars.bottom+dp(12));insets
        }
    }
    override fun show() {
        super.show();window?.let { WindowCompat.setDecorFitsSystemWindows(it,false);it.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT) }
        ViewCompat.requestApplyInsets(root);handler.post(tick)
    }
    private val tick=object:Runnable { override fun run(){if(!isShowing)return;refreshTrack();updateHighlight();handler.postDelayed(this,300)} }
    private fun refreshTrack() {
        val id=player()?.currentMediaItem?.mediaId.orEmpty();val generation=app.account.generation.get()
        if(id==mediaId&&generation==accountGeneration)return
        mediaId=id;accountGeneration=generation;request++;val ticket=request
        document=null;rows.clear();body.removeAllViews();active=-2;following=true;follow.visibility=android.view.View.GONE;scroll.scrollTo(0,0)
        val row=resolve(id)
        title.text=row?.title?:"Lyrics";artist.text=row?.artist.orEmpty()
        if(row==null){state.text="Choose a song to see its lyrics.";return}
        state.text="Looking up lyrics on Eclipse…"
        app.executor.execute {
            val result=runCatching { app.api.lyrics(row) }
            handler.post {
                if(!isShowing||ticket!=request||app.account.generation.get()!=generation)return@post
                result.fold(onSuccess={ render(it) },onFailure={
                    state.text=if(it is UserError)it.message else "Could not load lyrics."
                    body.addView(Button(context).apply { text="Retry";setOnClickListener { mediaId=null;refreshTrack() } })
                })
            }
        }
    }
    private fun render(value:LyricsDocument) {
        document=value
        state.text=when { value.instrumental->"Instrumental · no lyrics";value.lines.isEmpty()&&value.plain.isBlank()->"No lyrics found for this recording.";else->"Via Eclipse · ${value.source}${if(value.lines.isEmpty())" · text lyrics"else" · synced lyrics"}" }
        follow.visibility=if(value.lines.isEmpty())android.view.View.GONE else android.view.View.VISIBLE
        if(value.lines.isEmpty())body.addView(text(value.plain,20).apply { setTextIsSelectable(true);setLineSpacing(dp(8).toFloat(),1f) })
        else for(line in value.lines) {
            val view=text(line.text.ifBlank { "♪" },24).apply { setTextColor(muted);setPadding(0,dp(12),0,dp(12)) }
            rows.add(view);body.addView(view)
        }
        active=-2;updateHighlight()
    }
    private fun updateHighlight() {
        val value=document?:return;if(value.lines.isEmpty())return
        val next=value.activeLine(player()?.currentPosition?:0)
        if(next==active)return
        rows.getOrNull(active)?.setTextColor(muted);rows.getOrNull(next)?.setTextColor(accent);active=next
        if(following){follow.text="Following lyrics";rows.getOrNull(next)?.let { line -> scroll.post { if(isShowing&&following)scroll.smoothScrollTo(0,(line.top-scroll.height/3).coerceAtLeast(0)) } }}
    }
    private fun text(value:String,size:Int)=TextView(context).apply { text=value;textSize=size.toFloat();setTextColor(ink) }
    private fun dp(value:Int)=(value*context.resources.displayMetrics.density).toInt()
}
