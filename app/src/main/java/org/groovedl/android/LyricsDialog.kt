package org.groovedl.android

import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController

/** Lyrics have their own edge-to-edge surface; the shared audio session remains untouched. */
@UnstableApi
class LyricsDialog(private val activity:ComponentActivity,private val app:GrooveApplication,private val player:()->MediaController?,private val resolve:(String)->Row?,private val onArtist:((Row)->Unit)?=null) : Dialog(activity,R.style.LyricsTheme) {
    private val handler=Handler(Looper.getMainLooper())
    private val ink=Color.rgb(247,244,246);private val muted=Color.rgb(163,157,163);private val accent=Color.rgb(250,75,103)
    private val artwork=ArtworkLoader(app.api.mediaClient)
    private val root=LinearLayout(context).apply {
        orientation=LinearLayout.VERTICAL
        background=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(Color.rgb(55,32,45),Color.rgb(27,23,31),Color.rgb(16,16,19)))
    }
    private val title=text("Lyrics",22,true).apply { setSingleLine();ellipsize=TextUtils.TruncateAt.MARQUEE;marqueeRepeatLimit=-1;isSelected=true }
    private val artist=text("",15).apply { setTextColor(accent);setSingleLine();ellipsize=TextUtils.TruncateAt.MARQUEE;marqueeRepeatLimit=-1;isSelected=true }
    private val cover=ImageView(context).apply { scaleType=ImageView.ScaleType.CENTER_CROP;background=rounded(Color.rgb(49,38,49),12);clipToOutline=true;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val state=text("Eclipse lyrics",11).apply { setTextColor(muted) }
    private val scroll=ScrollView(context).apply {
        isFillViewport=true;isVerticalScrollBarEnabled=false;isVerticalFadingEdgeEnabled=true;setFadingEdgeLength(dp(36))
    }
    private val body=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL;setPadding(0,dp(24),0,dp(80)) }
    private val follow=text("Following lyrics",13,true).apply {
        gravity=Gravity.CENTER;minHeight=dp(44);setPadding(dp(16),dp(10),dp(16),dp(10));isClickable=true;isFocusable=true
        setOnClickListener { following=true;active=-2;updateFollow();updateHighlight() }
    }
    private var following=true
    private var document:LyricsDocument?=null
    private var active=-2
    private var mediaId:String?=null
    private var accountGeneration=-1
    private var request=0
    private val rows=ArrayList<TextView>()
    init {
        val header=LinearLayout(context).apply { gravity=Gravity.CENTER_VERTICAL }
        val close=ImageButton(context).apply {
            setImageDrawable(PlayerIcon("down",ink));scaleType=ImageView.ScaleType.FIT_CENTER;contentDescription="Close lyrics";setPadding(dp(10),dp(10),dp(10),dp(10))
            background=RippleDrawable(ColorStateList.valueOf(Color.argb(32,255,255,255)),rounded(Color.TRANSPARENT,24),null)
            setOnClickListener { dismiss() }
        }
        header.addView(close,LinearLayout.LayoutParams(dp(44),dp(44)))
        header.addView(text("LYRICS",11,true).apply { setTextColor(muted);letterSpacing=.16f;gravity=Gravity.CENTER },LinearLayout.LayoutParams(0,dp(44),1f))
        header.addView(Space(context),LinearLayout.LayoutParams(dp(44),1));root.addView(header)
        val track=LinearLayout(context).apply { gravity=Gravity.CENTER_VERTICAL;setPadding(0,dp(16),0,dp(16)) }
        track.addView(cover,LinearLayout.LayoutParams(dp(56),dp(56)).apply { marginEnd=dp(16) })
        val identity=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
        identity.addView(title);identity.addView(artist,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(5) })
        track.addView(identity,LinearLayout.LayoutParams(0,-2,1f));root.addView(track)
        scroll.addView(body);root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val footer=LinearLayout(context).apply { gravity=Gravity.CENTER_VERTICAL;setPadding(0,dp(12),0,dp(4)) }
        footer.addView(state,LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd=dp(16) });footer.addView(follow)
        root.addView(footer);updateFollow()
        scroll.setOnTouchListener { _,event ->
            if(event.actionMasked==android.view.MotionEvent.ACTION_DOWN){following=false;updateFollow()};false
        }
        artist.setOnClickListener {
            val row=player()?.currentMediaItem?.mediaId?.let(resolve)
            if(row!=null&&onArtist!=null){dismiss();onArtist.invoke(row)}
        }
        artist.contentDescription="View artist discography"
        setContentView(root)
        setOnDismissListener { request++;handler.removeCallbacksAndMessages(null);artwork.close() }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view,insets ->
            val bars=insets.getInsets(WindowInsetsCompat.Type.systemBars());view.setPadding(bars.left+dp(24),bars.top+dp(8),bars.right+dp(24),bars.bottom+dp(12));insets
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
        document=null;rows.clear();body.removeAllViews();active=-2;following=true;updateFollow();follow.visibility=View.GONE;scroll.scrollTo(0,0)
        val row=resolve(id)
        title.text=row?.title?:"Your soundtrack";artist.text=row?.artist.orEmpty();artist.visibility=if(row?.artist.isNullOrBlank())View.GONE else View.VISIBLE
        cover.setImageDrawable(PlayerIcon("music",accent));if(row!=null)artwork.load(cover,row.artwork,192)
        state.text="Eclipse lyrics"
        if(row==null){empty("The words live here","Choose a song to see its lyrics.");return}
        empty("Finding the words…","Looking up lyrics on Eclipse.",loading=true)
        app.executor.execute {
            val result=runCatching { app.api.lyrics(row) }
            handler.post {
                if(!isShowing||ticket!=request||app.account.generation.get()!=generation)return@post
                result.fold(onSuccess={ render(it) },onFailure={
                    empty("Lyrics couldn't load",if(it is UserError)it.message.orEmpty() else "Check your connection and try again.",retry=true)
                })
            }
        }
    }
    private fun render(value:LyricsDocument) {
        document=value;body.removeAllViews();rows.clear();body.gravity=Gravity.TOP
        state.text="${when { value.instrumental->"Instrumental";value.lines.isEmpty()&&value.plain.isBlank()->"Eclipse lyrics";value.lines.isEmpty()->"Text lyrics";else->"Synced lyrics" }}\n${value.source.ifBlank { "Eclipse" }} · via Eclipse"
        follow.visibility=if(value.lines.isEmpty())View.GONE else View.VISIBLE
        when {
            value.instrumental->empty("Just the music","This recording is instrumental.")
            value.lines.isEmpty()&&value.plain.isBlank()->empty("No lyrics yet","We couldn't find words for this recording.")
            value.lines.isEmpty()->body.addView(text(value.plain,22).apply { setTextIsSelectable(true);setLineSpacing(dp(8).toFloat(),1f) })
            else->for(line in value.lines) {
                val view=text(line.text.ifBlank { "♪" },26,true).apply { setTextColor(muted);setLineSpacing(dp(4).toFloat(),1f);setPadding(0,dp(14),0,dp(14)) }
                rows.add(view);body.addView(view)
            }
        }
        active=-2;updateFollow();updateHighlight()
    }
    private fun empty(heading:String,message:String,loading:Boolean=false,retry:Boolean=false) {
        body.removeAllViews();body.gravity=Gravity.CENTER
        if(loading)body.addView(ProgressBar(context).apply { indeterminateTintList=ColorStateList.valueOf(accent) },LinearLayout.LayoutParams(dp(28),dp(28)).apply { gravity=Gravity.CENTER_HORIZONTAL;bottomMargin=dp(20) })
        body.addView(text(heading,24,true).apply { gravity=Gravity.CENTER })
        body.addView(text(message,15).apply { setTextColor(muted);gravity=Gravity.CENTER;setLineSpacing(dp(4).toFloat(),1f) },LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(12) })
        if(retry)body.addView(text("Try again",14,true).apply {
            gravity=Gravity.CENTER;minHeight=dp(48);setPadding(dp(24),dp(12),dp(24),dp(12));setTextColor(accent);background=pill(false);isClickable=true;isFocusable=true
            setOnClickListener { mediaId=null;refreshTrack() }
        },LinearLayout.LayoutParams(-2,-2).apply { gravity=Gravity.CENTER_HORIZONTAL;topMargin=dp(24) })
    }
    private fun updateFollow(){follow.text=if(following)"Following lyrics"else"Follow lyrics";follow.setTextColor(if(following)accent else ink);follow.background=pill(following)}
    private fun updateHighlight() {
        val value=document?:return;if(value.lines.isEmpty())return
        val next=value.activeLine(player()?.currentPosition?:0)
        if(next==active)return
        rows.getOrNull(active)?.setTextColor(muted);rows.getOrNull(next)?.setTextColor(accent);active=next
        if(following){rows.getOrNull(next)?.let { line -> scroll.post { if(isShowing&&following)scroll.smoothScrollTo(0,(line.top-scroll.height/3).coerceAtLeast(0)) } }}
    }
    private fun pill(selected:Boolean)=RippleDrawable(ColorStateList.valueOf(Color.argb(36,255,255,255)),rounded(if(selected)Color.argb(28,250,75,103)else Color.argb(15,255,255,255),24),null)
    private fun rounded(color:Int,radius:Int)=GradientDrawable().apply { setColor(color);cornerRadius=dp(radius).toFloat() }
    private fun text(value:String,size:Int,bold:Boolean=false)=TextView(context).apply { text=value;textSize=size.toFloat();setTextColor(ink);typeface=Typeface.create(if(bold)"sans-serif-medium"else"sans-serif",Typeface.NORMAL) }
    private fun dp(value:Int)=(value*context.resources.displayMetrics.density).toInt()
}
