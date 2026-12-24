package org.groovedl.android

import android.Manifest
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONObject
import java.util.Locale

@UnstableApi
class MainActivity : ComponentActivity() {
    private val app get() = application as GrooveApplication
    private val ink=Color.rgb(247,244,246)
    private val muted=Color.rgb(163,157,163)
    private val accent=Color.rgb(250,75,103)
    private val canvasColor=Color.rgb(16,16,19)
    private val surface=Color.rgb(31,30,35)
    private val lineColor=Color.rgb(48,46,53)
    private val handler=Handler(Looper.getMainLooper())
    private lateinit var artwork: ArtworkLoader
    private var controller: MediaController?=null
    private var controllerFuture: ListenableFuture<MediaController>?=null
    private lateinit var frame: FrameLayout
    private lateinit var shell: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var heading: TextView
    private lateinit var eyebrow: TextView
    private lateinit var backButton: ImageButton
    private lateinit var status: TextView
    private lateinit var searchControls: LinearLayout
    private lateinit var query: EditText
    private lateinit var filters: LinearLayout
    private lateinit var nav: LinearLayout
    private lateinit var miniArt: ImageView
    private lateinit var miniTitle: TextView
    private lateinit var miniSubtitle: TextView
    private lateinit var miniQuality: TextView
    private lateinit var miniPlay: ImageButton
    private lateinit var miniProgress: ProgressBar
    private lateinit var expanded: NowPlayingViewport
    private lateinit var fullArt: ImageView
    private lateinit var fullTitle: TextView
    private lateinit var fullArtist: TextView
    private lateinit var fullAlbum: TextView
    private lateinit var qualityButton: TextView
    private lateinit var fullPlay: ImageButton
    private lateinit var favouriteButton: ImageButton
    private lateinit var shuffleButton: ImageButton
    private lateinit var repeatButton: ImageButton
    private lateinit var seek: SeekBar
    private lateinit var elapsed: TextView
    private lateinit var remaining: TextView
    private lateinit var playingState: TextView
    private var lyricsDialog:LyricsDialog?=null
    private lateinit var updateUi:UpdateUi
    private var dragging=false
    private var generation=0
    private var mixesHost: LinearLayout?=null
    private var mixesLoading=false
    private var seenTasteRevision=-1L
    private var mixesError: String?=null
    private var field="tracks"
    private var lastSearch: List<Row> = emptyList()
    private data class Page(val title:String, val rows:List<Row>, val parent:Row?=null, val section:String="library", val home:Boolean=false, val radioSeed:RadioSeed?=null, val collection:String?=null)
    private var page=Page("Library",emptyList(),home=true)
    private val history=ArrayDeque<Page>()
    private val importFile=registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) work("Connecting your Eclipse account…", {
            val bytes=contentResolver.openInputStream(uri)?.use { input ->
                val data=java.io.ByteArrayOutputStream(); val chunk=ByteArray(4096)
                while(true){val n=input.read(chunk);if(n<0)break;if(data.size()+n>128*1024)throw UserError("Setup file is too large.");data.write(chunk,0,n)}
                data.toByteArray()
            } ?: throw UserError("Could not open the setup file.")
            val profile=try { Profile.parse(JSONObject(String(bytes,Charsets.UTF_8))) } catch(e:UserError){throw e} catch(_:Exception){throw UserError("This is not a valid private setup file.")}
            app.api.importProfile(profile)
        }) { status.text="Connected. Find something you love." }
    }
    private val notifications=registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        updateUi=UpdateUi(this,app)
        artwork=ArtworkLoader(app.api.mediaClient)
        frame=FrameLayout(this).apply { setBackgroundColor(canvasColor) }
        ViewCompat.setOnApplyWindowInsetsListener(frame) { view,insets ->
            val bars=insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val keyboard=insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left,bars.top,bars.right,maxOf(bars.bottom,keyboard.bottom));insets
        }
        shell=vertical()
        val top=horizontal().apply { setPadding(dp(20),dp(12),dp(20),dp(8)) }
        backButton=icon("back","Go back") { back() }; top.addView(backButton,lp(44,52))
        val titles=vertical()
        eyebrow=label("YOUR MUSIC",10,muted,true).apply { letterSpacing=.16f }
        heading=label("Library",34,ink,true)
        titles.addView(eyebrow);titles.addView(heading)
        top.addView(titles,LinearLayout.LayoutParams(0,-2,1f))
        top.addView(icon("settings","Account and settings") { account() },lp(44,44))
        shell.addView(top)
        searchControls=vertical().apply { setPadding(dp(24),dp(8),dp(24),0) }
        val searchBox=horizontal().apply { background=rounded(surface,12);setPadding(dp(12),0,dp(4),0) }
        searchBox.addView(ImageView(this).apply { setImageDrawable(PlayerIcon("search",muted));importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO },lp(22,22))
        query=EditText(this).apply {
            hint="Artists, songs, albums";setTextColor(ink);setHintTextColor(muted);textSize=16f
            background=null;setSingleLine();setPadding(dp(10),0,0,0);imeOptions=EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _,_,_ -> search();true }
        }
        searchBox.addView(query,LinearLayout.LayoutParams(0,dp(48),1f))
        searchBox.addView(icon("search","Search Tido") { search() },lp(44,44))
        searchControls.addView(searchBox)
        filters=horizontal().apply { setPadding(0,dp(12),0,dp(4)) }
        val filterScroll=HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled=false;addView(filters) }
        searchControls.addView(filterScroll);shell.addView(searchControls)
        status=label("",12,muted).apply { setPadding(dp(24),dp(4),dp(24),dp(4));accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE }
        shell.addView(status)
        body=vertical().apply { setPadding(dp(24),dp(12),dp(24),dp(20)) }
        scroll=ScrollView(this).apply { isFillViewport=true;isVerticalScrollBarEnabled=false;addView(body) }
        shell.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        shell.addView(buildMiniPlayer())
        nav=horizontal().apply { setPadding(dp(12),dp(6),dp(12),dp(4)) }
        shell.addView(nav,lp(-1,66));frame.addView(shell,FrameLayout.LayoutParams(-1,-1))
        expanded=buildNowPlaying();expanded.visibility=View.GONE
        frame.addView(expanded,FrameLayout.LayoutParams(-1,-1))
        setContentView(frame)
        onBackPressedDispatcher.addCallback(this) { back() }
        renderPage()
        status.text=try { if(app.account.get()==null) "Connect your account in Settings to get started." else "" } catch(e:UserError){e.message}
        connect()
        if(Build.VERSION.SDK_INT>=33 && ContextCompat.checkSelfPermission(this,Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun buildMiniPlayer():View {
        val outer=vertical().apply { setPadding(dp(12),dp(4),dp(12),0) }
        val card=vertical().apply { background=rounded(Color.rgb(39,37,43),16);elevation=dp(5).toFloat();clipToOutline=true }
        val row=horizontal().apply { setPadding(dp(10),dp(10),dp(4),dp(10));setOnClickListener { expandPlayer() };contentDescription="Open Now Playing" }
        miniArt=cover(9);row.addView(miniArt,lp(50,50))
        val text=vertical().apply { setPadding(dp(12),0,dp(6),0) }
        miniTitle=label("Your next favourite",14,ink,true).singleLine()
        miniSubtitle=label("Find something to play",12,muted).singleLine()
        miniQuality=label("",9,accent,true).apply { letterSpacing=.06f }
        text.addView(miniTitle);text.addView(miniSubtitle);text.addView(miniQuality)
        row.addView(text,LinearLayout.LayoutParams(0,-2,1f))
        miniPlay=icon("play","Play") { togglePlay() };row.addView(miniPlay,lp(46,48))
        row.addView(icon("next","Next track") { controller?.seekToNextMediaItem() },lp(42,48))
        card.addView(row)
        miniProgress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply { max=1000;progressTintList=ColorStateList.valueOf(accent);progressBackgroundTintList=ColorStateList.valueOf(lineColor) }
        card.addView(miniProgress,lp(-1,2));outer.addView(card);return outer
    }

    private fun buildNowPlaying():NowPlayingViewport {
        val top=horizontal()
        top.addView(icon("down","Close Now Playing") { collapsePlayer() },lp(44,44))
        val nowHeader=label("NOW PLAYING",11,muted,true).singleLine().apply { gravity=Gravity.CENTER;letterSpacing=.12f }
        top.addView(nowHeader,LinearLayout.LayoutParams(0,dp(44),1f))
        top.addView(icon("lyrics","Show lyrics") { showLyrics() },lp(44,44))
        top.addView(icon("more","Track options") { currentRow()?.let { trackMenu(it) } },lp(44,44))
        fullArt=cover(18).apply { elevation=dp(12).toFloat() }
        val content=vertical()
        val identity=horizontal();val titles=vertical()
        fullTitle=label("Nothing playing",26,ink,true).apply {
            id=R.id.now_playing_title
            setOnClickListener { showTrackInformation() };contentDescription="Track title. Tap for full track information."
        }
        fullArtist=label("Choose a song from your library",18,accent).apply { setOnClickListener { currentRow()?.let { viewArtist(it) } };contentDescription="View artist discography" }
        fullAlbum=label("",13,muted).apply { setOnClickListener { currentRow()?.let { viewAlbum(it) } };contentDescription="View current album" }
        titles.addView(fullTitle);titles.addView(fullArtist,lp(-1,-2).apply { topMargin=dp(4) });titles.addView(fullAlbum,lp(-1,-2).apply { topMargin=dp(2) })
        identity.addView(titles,LinearLayout.LayoutParams(0,-2,1f))
        favouriteButton=icon("heart","Save to favourites") { toggleFavourite() }
        identity.addView(favouriteButton,lp(48,48));content.addView(identity)
        qualityButton=label("Waiting for audio",11,ink,true).apply {
            background=rounded(Color.argb(22,255,255,255),8);setPadding(dp(12),dp(8),dp(12),dp(8));minHeight=dp(44);gravity=Gravity.CENTER
            setOnClickListener { if(controller?.playerError!=null)showPlaybackError()else showQuality() };contentDescription="Current stream quality. Tap for details."
        }
        content.addView(qualityButton,lp(-2,-2).apply { topMargin=0;bottomMargin=dp(4) })
        val timeline=vertical()
        seek=SeekBar(this).apply {
            max=1000;progressTintList=ColorStateList.valueOf(ink);thumbTintList=ColorStateList.valueOf(ink);progressBackgroundTintList=ColorStateList.valueOf(lineColor)
            setPadding(dp(6),0,dp(6),0)
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar:SeekBar?,progress:Int,fromUser:Boolean) { if(fromUser)controller?.let { if(it.duration>0)elapsed.text=time(it.duration*progress/1000) } }
                override fun onStartTrackingTouch(bar:SeekBar?) { dragging=true }
                override fun onStopTrackingTouch(bar:SeekBar?) { dragging=false;controller?.let { if(it.duration>0&&it.isCurrentMediaItemSeekable)it.seekTo(it.duration*(bar?.progress?:0)/1000) } }
            })
        }
        timeline.addView(seek,lp(-1,32))
        val times=horizontal();elapsed=label("0:00",12,muted).singleLine();remaining=label("−0:00",12,muted).singleLine().apply { gravity=Gravity.END }
        times.addView(elapsed,LinearLayout.LayoutParams(0,-2,1f));times.addView(remaining,LinearLayout.LayoutParams(0,-2,1f));timeline.addView(times);content.addView(timeline)
        val transport=horizontal().apply { gravity=Gravity.CENTER }
        shuffleButton=icon("shuffle","Shuffle") { controller?.let { it.shuffleModeEnabled=!it.shuffleModeEnabled;updatePlayer() } }
        repeatButton=icon("repeat","Repeat") { controller?.let { it.repeatMode=when(it.repeatMode){Player.REPEAT_MODE_OFF->Player.REPEAT_MODE_ALL;Player.REPEAT_MODE_ALL->Player.REPEAT_MODE_ONE;else->Player.REPEAT_MODE_OFF};updatePlayer() } }
        fun transportGap(){transport.addView(Space(this),LinearLayout.LayoutParams(0,1,1f))}
        transport.addView(shuffleButton,lp(44,48));transportGap()
        transport.addView(icon("previous","Previous track",36) { controller?.seekToPreviousMediaItem() },lp(52,72));transportGap()
        fullPlay=icon("play","Play",42) { togglePlay() }.apply { background=rounded(Color.argb(22,255,255,255),44) }
        transport.addView(fullPlay,lp(84,84));transportGap()
        transport.addView(icon("next","Next track",36) { controller?.seekToNextMediaItem() },lp(52,72));transportGap()
        transport.addView(repeatButton,lp(44,48));content.addView(transport,lp(-1,84))
        playingState=label("",11,muted).singleLine().apply { gravity=Gravity.CENTER;ellipsize=TextUtils.TruncateAt.MARQUEE;marqueeRepeatLimit=-1;isSelected=true }
        content.addView(playingState,lp(-1,28))
        val artSize=minOf(resources.configuration.screenWidthDp-64,(resources.configuration.screenHeightDp*.42f).toInt(),420).coerceAtLeast(0)
        var mode=""
        return NowPlayingViewport(this,top,fullArt,content,dp(artSize),spacing={ gap ->
            for(view in listOf(qualityButton,timeline,transport,playingState)) {
                if(view.parent===content)(view.layoutParams as LinearLayout.LayoutParams).topMargin=gap
            }
        }) { marquee,wide ->
            val key="$marquee:$wide";if(key!=mode) {
                mode=key
                if(wide&&playingState.parent!==top) {
                    content.removeView(playingState);top.removeView(nowHeader)
                    top.addView(playingState,1,LinearLayout.LayoutParams(0,dp(44),1f))
                } else if(!wide&&playingState.parent!==content) {
                    top.removeView(playingState);top.addView(nowHeader,1,LinearLayout.LayoutParams(0,dp(44),1f))
                    content.addView(playingState,lp(-1,28))
                }
                for(view in listOf(fullTitle,fullArtist,fullAlbum)) {
                    view.setSingleLine(marquee)
                    view.maxLines=if(marquee)1 else Int.MAX_VALUE
                    view.ellipsize=if(marquee)TextUtils.TruncateAt.MARQUEE else null
                    view.marqueeRepeatLimit=-1;view.isSelected=marquee
                }
            }
        }.apply {
            id=R.id.now_playing_viewport
            background=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(Color.rgb(59,36,46),Color.rgb(27,24,31),canvasColor))
            setPadding(dp(16),0,dp(16),dp(8))
        }
    }
    private fun showTrackInformation() {
        currentRow()?.let { showTrackInfo(it);return }
        val metadata=controller?.mediaMetadata?:return
        AlertDialog.Builder(this).setTitle("Now Playing").setMessage(listOfNotNull(metadata.title,metadata.artist,metadata.albumTitle).joinToString("\n\n")).setPositiveButton("Done",null).show()
    }
    private fun playbackError():String {
        val player=controller?:return "Playback is unavailable."
        val id=player.currentMediaItem?.mediaId.orEmpty()
        return player.sessionExtras.getString("playback.error")?.takeIf { it.isNotBlank()&&player.sessionExtras.getString("playback.error.id")==id }
            ?:player.playerError?.let { PlaybackErrors.explain(it) }?:"Playback is unavailable."
    }
    private fun showPlaybackError(){AlertDialog.Builder(this).setTitle("Playback unavailable").setMessage(playbackError()).setPositiveButton("Done",null).show()}
    private fun toggleAutoplay() {
        app.settings.continuePlaying=!app.settings.continuePlaying
        status.text=if(app.settings.continuePlaying)"Continue playing is on. More music will follow the queue."else"Continue playing is off."
        updatePlayer()
    }

    private var rowWindow=0
    private var rowWindowKey=""
    private fun renderPage() {
        val key="${page.section}/${page.collection}/${page.parent?.key}/${page.title}"
        if(key!=rowWindowKey){rowWindow=0;rowWindowKey=key}
        rowWindow=rowWindow.coerceAtMost(((page.rows.size-1).coerceAtLeast(0)/200)*200)
        heading.text=if(page.parent!=null) when(page.parent?.kind){"artist"->"Artist";"album"->"Album";"mix"->"Made for you";"station"->"Radio";else->"Playlist"} else page.title
        eyebrow.text=if(page.section=="search") "EXPLORE TIDO" else "YOUR MUSIC"
        backButton.visibility=if(history.isEmpty())View.GONE else View.VISIBLE
        searchControls.visibility=if(page.section=="search"&&page.parent==null)View.VISIBLE else View.GONE
        renderFilters();renderNav();mixesHost=null;body.removeAllViews()
        if(page.home) renderHome() else {
            page.parent?.let { renderHero(it) }
            if(page.rows.any { it.kind=="track" }) renderActions()
            if(page.rows.isEmpty()&&page.collection=="artists")emptyState("Keep your artists close","Tap Favourite artist on an artist's page, or long-press an artist to save their discography here.")
            else if(page.rows.isEmpty()) emptyState(if(page.section=="search")"Find your sound" else if(page.section=="queue")"The queue is quiet" else "A little room for music",
                if(page.section=="search")"Search Tido for a favourite artist, a song, or your next great album." else "Find music in Search, then save it or add it to the queue.")
            else if(page.rows.all { it.kind=="album"||it.kind=="playlist" }) albumGrid(page.rows.drop(rowWindow).take(200))
            else page.rows.drop(rowWindow).take(200).forEachIndexed { index,row -> songRow(row,index+rowWindow) }
            if(page.rows.size>200) {
                val paging=horizontal()
                if(rowWindow>0)paging.addView(pill("Previous 200",false){rowWindow-=200;renderPage()},lp(-2,42))
                paging.addView(label("${rowWindow+1}–${minOf(rowWindow+200,page.rows.size)} of ${page.rows.size}",12,muted),LinearLayout.LayoutParams(0,-2,1f))
                if(rowWindow+200<page.rows.size)paging.addView(pill("Next 200",false){rowWindow+=200;renderPage()},lp(-2,42))
                body.addView(paging)
            }
        }
        scroll.scrollTo(0,0)
    }

    private fun renderHome() {
        mixesHost=vertical().also { body.addView(it) };renderMixes()
        val welcome=vertical().apply { background=rounded(surface,20);setPadding(dp(20),dp(22),dp(20),dp(20)) }
        welcome.addView(label("A soundtrack of your own.",27,ink,true))
        welcome.addView(label("All your favourites. One place to listen.",14,muted).apply { setPadding(0,dp(10),0,dp(18)) })
        welcome.addView(pill("Explore music",true) { navigate("search");query.requestFocus() },lp(-2,46));body.addView(welcome)
        space(body,24)
        libraryLink("heart","Favourites","The songs you keep coming back to","favorites")
        libraryLink("artist","Favourite artists","Your discographies, one tap away","artists")
        libraryLink("queue","Playlists","Mixes you’ve saved to keep","saved_playlists")
        libraryLink("album","Saved albums","A collection worth listening to","albums")
        libraryLink("heart","Account favourites","Explicit server ownership · manual review","server_favorites")
        libraryLink("clock","Recently played","Pick up where you left off","recent")
        body.addView(pill("Local data review",false) {
            val db=app.library.database
            val recoveries=db.recovery()
            AlertDialog.Builder(this).setTitle("Local data review").setMessage(
                "Local music remains unowned and offline. Signing in never assigns it to a server account.\n\n"+
                "Saved playlists: ${db.records(LocalMusicDatabase.UNOWNED,"playlist").size}\n"+
                "Retained listening events: ${db.records(LocalMusicDatabase.UNOWNED,"history").size}\n\n"+
                if(recoveries.isEmpty())"No legacy recovery items. Original migration snapshots are retained."
                else recoveries.joinToString("\n\n"){it.source+": "+it.reason}
            ).setPositiveButton("Done",null).show()
        },lp(-2,42))
        val recent=app.library.list("recent").take(5)
        if(recent.isNotEmpty()) { sectionLabel("On repeat");recent.forEachIndexed { index,row -> songRow(row,index) } }
        val albums=app.library.list("albums").take(4)
        if(albums.isNotEmpty()) { sectionLabel("In your collection");albumGrid(albums) }
    }
    private fun renderMixes() {
        val host=mixesHost?:return
        host.removeAllViews()
        val title=horizontal()
        title.addView(label("Daily Mixes",24,ink,true),LinearLayout.LayoutParams(0,-2,1f))
        title.addView(pill(if(mixesLoading)"Building…"else"Refresh",false) { refreshDailyMixes(true) }.apply {
            isEnabled=!mixesLoading;alpha=if(mixesLoading).5f else 1f;contentDescription="Refresh Daily Mixes"
        },lp(-2,42))
        host.addView(title)
        val mixes=app.dailyMixes.cached()
        val note=when {
            mixesLoading->"Finding favourites and deeper cuts for you…"
            mixesError!=null->mixesError!!
            mixes.isEmpty()&&(app.dailyMixes.incomplete||app.dailyMixes.lastRefreshIncomplete)->"Songs couldn't load for your favourites. Check your connection/account and refresh."
            mixes.isEmpty()->"Save favourite songs or artists, or listen for a while. Your first mix starts there."
            app.dailyMixes.incomplete||app.dailyMixes.lastRefreshIncomplete->"Made from your saved music. Some deeper cuts couldn’t load; refresh to retry."
            app.dailyMixes.currentDay!=java.time.LocalDate.now().toString()->"Your last mixes, ready to play. Refresh for today’s rotation."
            else->"Made for you · refreshed daily"
        }
        host.addView(label(note,12,muted).apply { setPadding(0,dp(6),0,dp(16)) })
        if(mixes.isNotEmpty()) {
            val cards=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
            for((i,mix)in mixes.withIndex()) {
                val card=vertical().apply { setOnClickListener { showPage(Page(mix.title,mix.tracks,mix.row,"library")) };contentDescription="${mix.title}. ${mix.row.artist}. ${mix.tracks.size} songs. Open mix." }
                val art=FrameLayout(this).apply { background=rounded(surface,16);clipToOutline=true }
                val cover=cover(16);artwork.load(cover,mix.row.artwork)
                art.addView(cover,FrameLayout.LayoutParams(-1,-1))
                val gradient=View(this).apply { background=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.argb(65,22,12,32),Color.argb(225,24+20*i,14,30+12*i))) }
                art.addView(gradient,FrameLayout.LayoutParams(-1,-1))
                val words=vertical().apply { setPadding(dp(18),dp(18),dp(18),dp(18));gravity=Gravity.BOTTOM }
                words.addView(label("DAILY",11,Color.WHITE,true).apply { letterSpacing=.18f })
                words.addView(label("MIX ${i+1}",34,Color.WHITE,true))
                words.addView(label("${mix.tracks.size} songs · made for you",11,Color.rgb(220,211,220)))
                art.addView(words,FrameLayout.LayoutParams(-1,-1));card.addView(art,lp(210,210))
                card.addView(label(mix.title,16,ink,true).apply { setPadding(0,dp(10),0,dp(3)) })
                card.addView(label(mix.row.artist.ifBlank { "Your favourites and recent listening" },12,muted).apply { maxLines=2;ellipsize=TextUtils.TruncateAt.END })
                cards.addView(card,lp(210,-2).apply { rightMargin=dp(16) })
            }
            host.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled=false;addView(cards) })
        }
        space(host,24)
    }
    private fun refreshDailyMixes(force:Boolean=false) {
        if(mixesLoading)return
        seenTasteRevision=app.library.tasteRevision.get()
        mixesLoading=true;mixesError=null;renderMixes()
        app.mixExecutor.execute {
            val result=runCatching { app.dailyMixes.getOrGenerate(force) }
            runOnUiThread {
                if(!isDestroyed) {
                    mixesLoading=false
                    result.exceptionOrNull()?.let { mixesError=if(it is UserError)it.message else "Couldn’t refresh your mixes. Your saved mixes are still available." }
                    renderMixes()
                }
            }
        }
    }
    private fun libraryLink(symbol:String,title:String,subtitle:String,key:String) {
        val row=horizontal().apply { setPadding(0,dp(14),0,dp(14));setOnClickListener { if(key=="server_favorites"){syncUi.favourites();return@setOnClickListener};showPage(Page(title,if(key=="saved_playlists")app.playlists.list()else app.library.list(key),section="library",collection=key)) } }
        row.addView(ImageView(this).apply { setImageDrawable(PlayerIcon(symbol,accent)) },lp(28,28))
        val text=vertical().apply { setPadding(dp(16),0,dp(8),0);addView(label(title,18,ink,true));addView(label(subtitle,12,muted)) }
        row.addView(text,LinearLayout.LayoutParams(0,-2,1f));row.addView(ImageView(this).apply { setImageDrawable(PlayerIcon("chevron",muted)) },lp(18,18));body.addView(row);divider(body)
    }
    private fun renderHero(row:Row) {
        val art=cover(if(row.kind=="artist")90 else 14);artwork.load(art,row.artwork)
        body.addView(art,lp(170,170).apply { gravity=Gravity.CENTER_HORIZONTAL;topMargin=dp(8);bottomMargin=dp(20) })
        body.addView(label(row.title,27,ink,true).apply { gravity=Gravity.CENTER })
        if(row.artist.isNotBlank()) body.addView(label(row.artist,17,accent).apply { gravity=Gravity.CENTER;setOnClickListener { viewArtist(row) };contentDescription="View artist: ${row.artist}" })
        if(row.kind=="artist") {
            val saved=app.library.list("artists").any { it.key==row.key }
            val actions=horizontal()
            actions.addView(pill(if(saved)"Favourited"else"Favourite artist",saved) { toggleArtist(row) }.apply {
                val heart=PlayerIcon(if(saved)"heartFilled"else"heart",ink).apply { setBounds(0,0,dp(18),dp(18)) }
                setCompoundDrawablesRelative(heart,null,null,null);compoundDrawablePadding=dp(6)
            },LinearLayout.LayoutParams(0,dp(46),1f).apply { rightMargin=dp(8) })
            actions.addView(pill("Start artist radio",false) { startRadio(RadioSeed.artist(row)) },LinearLayout.LayoutParams(0,dp(46),1f))
            body.addView(actions,lp(-1,46).apply { topMargin=dp(12);bottomMargin=dp(8) })
        }
        val count=page.rows.size
        body.addView(label("$count ${if(page.rows.all { it.kind=="album" })"albums" else "songs"}",12,muted).apply { gravity=Gravity.CENTER;setPadding(0,dp(6),0,dp(10)) })
    }
    private fun renderActions() {
        val row=horizontal().apply { setPadding(0,dp(8),0,dp(18)) }
        row.addView(pill("Play",true) { playRows(page.rows.filter { it.kind=="track" },0) },LinearLayout.LayoutParams(0,dp(46),1f).apply { rightMargin=dp(10) })
        row.addView(pill("Shuffle",false) { val tracks=page.rows.filter { it.kind=="track" };if(tracks.isNotEmpty())playRows(tracks,tracks.indices.random(),true) },LinearLayout.LayoutParams(0,dp(46),1f))
        if(page.parent?.kind in setOf("mix","station"))row.addView(pill("Save",false) { savePlaylist() }.apply { contentDescription="Save as playlist" },lp(-2,46))
        else if(page.section=="queue")row.addView(icon("plus","Save as playlist") { savePlaylist() },lp(44,46))
        if(page.parent?.kind=="saved")row.addView(icon("more","Playlist options") { playlistMenu(page.parent!!) },lp(44,46))
        if(page.parent?.kind=="album") {
            val album=page.parent!!
            lateinit var button:ImageButton
            button=icon("heart","Save or remove album") {
                if(localToggle("albums",album)!=null) {
                    bindFavourite(button,"albums",album,"album")
                    status.text=if(button.isSelected)"Album saved to your library."else"Album removed from your library."
                }
            }
            bindFavourite(button,"albums",album,"album");row.addView(button,lp(48,46))
        }
        if(page.section=="queue") row.addView(icon("more","Queue options") { AlertDialog.Builder(this).setItems(arrayOf("Clear queue")) { _,_->controller?.clearMediaItems();page=page.copy(rows=emptyList());renderPage() }.show() },lp(44,46))
        body.addView(row)
    }
    private fun albumGrid(rows:List<Row>) {
        val columns=if(resources.configuration.screenWidthDp>=700)3 else 2
        val width=(resources.configuration.screenWidthDp-48-(columns-1)*16)/columns
        rows.chunked(columns).forEach { chunk ->
            val line=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL;gravity=Gravity.TOP }
            chunk.forEachIndexed { index,row ->
                val card=vertical().apply { setOnClickListener { open(row) };setOnLongClickListener { albumMenu(row);true } }
                val image=cover(12);artwork.load(image,row.artwork);card.addView(image,lp(-1,width))
                card.addView(label(row.title,15,ink,true).apply { maxLines=2;ellipsize=TextUtils.TruncateAt.END;setPadding(0,dp(10),0,0) })
                card.addView(label(row.artist,12,muted).singleLine().apply { setOnClickListener { viewArtist(row) };contentDescription="View artist: ${row.artist}" })
                line.addView(card,LinearLayout.LayoutParams(0,-2,1f).apply { if(index<columns-1)rightMargin=dp(16);bottomMargin=dp(24) })
            }
            repeat(columns-chunk.size) { line.addView(View(this),LinearLayout.LayoutParams(0,1,1f)) }
            body.addView(line)
        }
    }
    private fun songRow(row:Row,index:Int) {
        val line=horizontal().apply { minimumHeight=dp(76);setPadding(0,dp(8),0,dp(8));setOnClickListener { open(row) };setOnLongClickListener { if(row.kind=="track")trackMenu(row) else if(row.kind=="artist")artistMenu(row) else albumMenu(row);true } }
        val image=cover(if(row.kind=="artist")32 else 8);artwork.load(image,row.artwork,256);line.addView(image,lp(54,54))
        val texts=vertical().apply { setPadding(dp(14),0,dp(8),0) }
        val playing=controller?.currentMediaItem?.mediaId==row.key
        texts.addView(label(row.title,16,if(playing)accent else ink,playing).singleLine())
        texts.addView(linkedMetadata(row,page.parent==null))
        line.addView(texts,LinearLayout.LayoutParams(0,-2,1f))
        if(row.kind=="track") {
            if(row.duration>0)line.addView(label(time(row.duration),11,muted).apply { setPadding(dp(4),0,dp(4),0) })
            line.addView(icon("more","Options for ${row.title}") { trackMenu(row) },lp(40,48))
        } else line.addView(ImageView(this).apply { setImageDrawable(PlayerIcon("chevron",muted)) },lp(20,20))
        body.addView(line);divider(body)
    }
    private fun emptyState(title:String,subtitle:String) {
        val container=vertical().apply { gravity=Gravity.CENTER;setPadding(dp(12),dp(40),dp(12),dp(32)) }
        container.addView(ImageView(this).apply { setImageDrawable(PlayerIcon(if(page.section=="search")"search" else "music",accent)) },lp(52,52))
        container.addView(label(title,23,ink,true).apply { gravity=Gravity.CENTER;setPadding(0,dp(20),0,dp(8)) })
        container.addView(label(subtitle,15,muted).apply { gravity=Gravity.CENTER;setLineSpacing(dp(4).toFloat(),1f) });body.addView(container)
    }
    private fun sectionLabel(value:String) { body.addView(label(value,23,ink,true).apply { setPadding(0,dp(28),0,dp(10)) }) }
    private fun renderFilters() {
        filters.removeAllViews()
        for((key,title)in listOf("tracks" to "Songs","artists" to "Artists","albums" to "Albums","playlists" to "Playlists")) {
            filters.addView(pill(title,field==key) { field=key;renderFilters();if(query.text.isNotBlank())search() },lp(-2,38).apply { rightMargin=dp(8) })
        }
    }
    private fun renderNav() {
        nav.removeAllViews()
        for((section,symbol,title)in listOf(Triple("library","library","Library"),Triple("search","search","Search"),Triple("queue","queue","Queue"))) {
            val selected=page.section==section
            val cell=vertical().apply { gravity=Gravity.CENTER;setOnClickListener { navigate(section) };contentDescription=title;isSelected=selected }
            cell.addView(ImageView(this).apply { setImageDrawable(PlayerIcon(symbol,if(selected)accent else muted)) },lp(24,24))
            cell.addView(label(title,10,if(selected)accent else muted,true).apply { gravity=Gravity.CENTER;setPadding(0,dp(4),0,0) })
            nav.addView(cell,LinearLayout.LayoutParams(0,-1,1f))
        }
    }

    private fun navigate(section:String) {
        generation++;history.clear();status.text=""
        page=when(section) {
            "search"->Page("Search",lastSearch,section="search")
            "queue"->Page("Queue",queueRows(),section="queue")
            else->Page("Library",emptyList(),home=true)
        }
        renderPage();if(page.home)refreshDailyMixes()
    }
    private fun showPage(next:Page) { history.addLast(page);page=next;renderPage() }
    private fun search() {
        val text=query.text.toString().trim();if(text.isEmpty())return
        (getSystemService(INPUT_METHOD_SERVICE)as InputMethodManager).hideSoftInputFromWindow(query.windowToken,0);query.clearFocus()
        work("Searching Tido…", { app.api.search(text,field) }) { results ->
            lastSearch=results;history.clear();page=Page("Search",results,section="search");renderPage();status.text="${results.size} results for “$text”"
        }
    }
    private fun open(row:Row) {
        if(row.kind=="track") {
            val tracks=(if(page.home)app.library.list("recent").take(5)else page.rows).filter { it.kind=="track" }
            if(page.section=="queue")controller?.let { it.seekToDefaultPosition(tracks.indexOf(row).coerceAtLeast(0));it.prepare();it.play() }
            else playRows(tracks,tracks.indexOf(row).coerceAtLeast(0))
        } else if(row.kind=="saved")work("Opening playlist…",{app.playlists.get(row.id)?:throw UserError("Playlist no longer exists.")}) { saved ->
            saved.tracks.forEach { app.api.rows[it.key]=it };showPage(Page(saved.title,saved.tracks,saved.row,"library"))
        }
        else if(row.kind=="artist")work("Loading ${row.title}…",{app.api.children(row)}) { showPage(Page(row.title,it,row,page.section)) }
        else if(row.kind=="mix") app.dailyMixes.find(row.key)?.let { showPage(Page(it.title,it.tracks,it.row,"library")) }
        else work("Loading ${row.title}…", { app.api.children(row) }) { showPage(Page(row.title,it,row,page.section)) }
    }
    private fun back() {
        if(expanded.visibility==View.VISIBLE){collapsePlayer();return}
        generation++
        if(history.isEmpty()){if(!page.home)navigate("library")else moveTaskToBack(true);return}
        page=history.removeLast()
        page.collection?.let { key -> page=page.copy(rows=if(key=="saved_playlists")app.playlists.list()else app.library.list(key)) }
        status.text="";renderPage()
    }
    private fun playRows(tracks:List<Row>,index:Int,shuffle:Boolean=false,radioSeed:RadioSeed?=page.radioSeed) {
        val player=controller?:return;if(tracks.isEmpty())return
        tracks.forEach { app.api.rows[it.key]=it }
        player.shuffleModeEnabled=shuffle;player.setMediaItems(tracks.map { RadioExtras.attach(it.mediaItem(),radioSeed) },index,0);player.prepare();player.play()
        status.text=""
    }
    private fun togglePlay() {
        controller?.let { player ->
            if(player.mediaItemCount==0){status.text="Choose something to play from Search or your library.";return}
            if(player.isPlaying)player.pause() else { if(player.playbackState==Player.STATE_IDLE)player.prepare();player.play() }
        }
    }
    private fun queueRows():List<Row> = controller?.let { player -> (0 until player.mediaItemCount).mapNotNull { i -> val id=player.getMediaItemAt(i).mediaId;app.api.rows[id]?:app.library.find(id) } } ?: emptyList()
    private fun currentRow():Row?=controller?.currentMediaItem?.mediaId?.let { app.api.rows[it]?:app.library.find(it) }
    private fun linkedMetadata(row:Row,includeAlbum:Boolean):TextView {
        val album=if(includeAlbum)row.album else ""
        val value=listOf(row.artist,album).filter { it.isNotBlank() }.joinToString(" · ")
        val spans=android.text.SpannableString(value)
        fun link(start:Int,end:Int,action:()->Unit) {
            spans.setSpan(object:android.text.style.ClickableSpan() {
                override fun onClick(widget:View){action()}
                override fun updateDrawState(paint:android.text.TextPaint){paint.color=muted;paint.isUnderlineText=false}
            },start,end,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if(row.artist.isNotBlank())link(0,row.artist.length){viewArtist(row)}
        if(album.isNotBlank())link(value.length-album.length,value.length){viewAlbum(row)}
        return label(value,12,muted).singleLine().apply {
            text=spans
            if(value.isNotBlank()){movementMethod=android.text.method.LinkMovementMethod.getInstance();highlightColor=Color.TRANSPARENT;if(row.kind=="track")setOnLongClickListener { trackMenu(row);true }}
        }
    }
    private fun openRelated(row:Row) {
        collapsePlayer();app.api.rows[row.key]=row
        work("Loading ${row.title}…",{app.api.children(row)}) { showPage(Page(row.title,it,row,"library")) }
    }
    private fun chooseRelated(rows:List<Row>,kind:String) {
        if(rows.size==1){openRelated(rows.single());return}
        AlertDialog.Builder(this).setTitle("Choose $kind").setItems(rows.map { listOf(it.title,it.artist).filter { text->text.isNotBlank() }.joinToString(" · ") }.toTypedArray()) { _,index -> openRelated(rows[index]) }.setNegativeButton("Cancel",null).show()
    }
    private fun viewArtist(row:Row) {
        collapsePlayer()
        work("Finding artist…",{app.api.relatedArtists(row)}) { chooseRelated(it,"artist") }
    }
    private fun viewAlbum(row:Row) {
        collapsePlayer()
        work("Finding album…",{app.api.relatedAlbums(row)}) { chooseRelated(it,"album") }
    }
    private fun showTrackInfo(row:Row) {
        val dialog=AlertDialog.Builder(this).setTitle(row.title).setMessage(listOf(row.artist,row.album).filter { it.isNotBlank() }.joinToString("\n")).setNegativeButton("Done",null)
        if(row.artist.isNotBlank()||row.artists.isNotEmpty())dialog.setPositiveButton("View artist"){_,_->viewArtist(row)}
        if(row.album.isNotBlank()||row.albumId.isNotBlank())dialog.setNeutralButton("View album"){_,_->viewAlbum(row)}
        dialog.show()
    }
    private fun trackMenu(row:Row) {
        val saved=app.library.list("favorites").any { it.key==row.key }
        val actions=mutableListOf<Pair<String,()->Unit>>()
        fun action(title:String,run:()->Unit){actions.add(title to run)}
        action("Play next") { app.api.rows[row.key]=row;controller?.let { it.addMediaItem((it.currentMediaItemIndex+1).coerceIn(0,it.mediaItemCount),row.mediaItem()) };status.text="Playing next: ${row.title}" }
        action("Add to queue") { app.api.rows[row.key]=row;controller?.addMediaItem(row.mediaItem());status.text="Added to queue: ${row.title}" }
        action(if(saved)"Remove favourite"else"Add to favourites") { if(localToggle("favorites",row)==null)return@action;status.text="Favourites updated.";updatePlayer();if(page.home)refreshDailyMixes() }
        if(row.album.isNotBlank()||row.albumId.isNotBlank())action("View album"){viewAlbum(row)}
        if(row.artist.isNotBlank()||row.artists.isNotEmpty())action("View artist"){viewArtist(row)}
        action("Start song radio"){startRadio(RadioSeed.song(row),row)}
        action("Start artist radio"){startRadio(RadioSeed.artist(row))}
        action("Current stream quality"){showQuality()}
        action("Track information"){showTrackInfo(row)}
        action(if(app.settings.continuePlaying)"Continue playing: On"else"Continue playing: Off"){toggleAutoplay()}
        if(row.key==currentRow()?.key)action("Lyrics"){showLyrics()}
        AlertDialog.Builder(this).setTitle(row.title).setItems(actions.map { it.first }.toTypedArray()) { _,which -> actions[which].second() }.show()
    }
    private fun showLyrics() {
        if(lyricsDialog?.isShowing==true)return
        lyricsDialog=LyricsDialog(this,app,{controller},{id->app.api.rows[id]?:app.library.find(id)},{row->viewArtist(row)}).also { it.show() }
    }
    private fun startRadio(seed:RadioSeed,track:Row?=null) {
        collapsePlayer()
        work("Building ${seed.label}…",{app.radio.generate(seed,includeSeed=track)}) { tracks ->
            collapsePlayer()
            val parent=Row("station",java.util.UUID.randomUUID().toString(),seed.label,seed.artist,artwork=tracks.firstOrNull()?.artwork.orEmpty())
            showPage(Page(seed.label,tracks,parent,"library",radioSeed=seed));playRows(tracks,0,radioSeed=seed)
            status.text="${tracks.size} tracks · local radio"
        }
    }
    private fun savePlaylist() {
        val tracks=(if(page.section=="queue")queueRows()else page.rows).filter { it.kind=="track" }.toList()
        if(tracks.isEmpty()){status.text="There are no tracks to save.";return}
        val name=EditText(this).apply { setSingleLine();setText(page.title+" · "+java.time.LocalDate.now().toString());setSelectAllOnFocus(true) }
        AlertDialog.Builder(this).setTitle("Save as playlist").setView(name).setPositiveButton("Save") { _,_->
            work("Saving playlist…",{app.playlists.save(name.text.toString(),tracks)}) { status.text="Saved “${it.title}” in Library → Playlists." }
        }.setNegativeButton("Cancel",null).show()
    }
    private fun playlistMenu(row:Row) {
        AlertDialog.Builder(this).setTitle(row.title).setItems(arrayOf("Rename playlist","Delete playlist")) { _,which ->
            if(which==0) {
                val input=EditText(this).apply { setSingleLine();setText(row.title) }
                AlertDialog.Builder(this).setTitle("Rename playlist").setView(input).setPositiveButton("Rename") { _,_->
                    work("Renaming…",{app.playlists.rename(row.id,input.text.toString())}) { saved ->
                        if(page.parent?.key==row.key)page=page.copy(title=saved.title,parent=saved.row)
                        else page=page.copy(rows=app.playlists.list())
                        renderPage()
                    }
                }.setNegativeButton("Cancel",null).show()
            } else AlertDialog.Builder(this).setTitle("Delete “${row.title}”?").setMessage("This removes the saved playlist from this phone.").setPositiveButton("Delete") { _,_->
                work("Removing playlist…",{app.playlists.delete(row.id)}) {
                    page=Page("Playlists",app.playlists.list(),section="library");history.clear();renderPage()
                }
            }.setNegativeButton("Cancel",null).show()
        }.show()
    }
    private fun localToggle(key:String,row:Row):Boolean? = try {app.library.toggle(key,row)}catch(_:Exception) {
        status.text="Local write could not be confirmed. Reopen the library before retrying."
        null
    }
    private fun toggleArtist(row:Row) {
        app.api.rows[row.key]=row
        val added=localToggle("artists",row)?:return
        if(page.parent?.key==row.key)renderPage()
        else if(page.collection=="artists"){page=page.copy(rows=app.library.list("artists"));renderPage()}
        status.text=if(added)"${row.title} added to favourite artists."else"${row.title} removed from favourite artists."
    }
    private fun artistMenu(row:Row) {
        val saved=app.library.list("artists").any { it.key==row.key }
        AlertDialog.Builder(this).setTitle(row.title).setItems(arrayOf("View discography",if(saved)"Remove favourite artist"else"Favourite artist","Start artist radio")) { _,which ->
            when(which){0->openRelated(row);1->toggleArtist(row);2->startRadio(RadioSeed.artist(row))}
        }.show()
    }
    private fun albumMenu(row:Row) {
        if(row.kind=="saved"){playlistMenu(row);return}
        if(row.kind!="album")return
        val added=localToggle("albums",row)?:return;status.text=if(added)"Album saved to your library."else"Album removed from your library."
    }
    private fun toggleFavourite() { currentRow()?.let { val added=localToggle("favorites",it)?:return@let;status.text=if(added)"Saved to favourites."else"Removed from favourites.";updatePlayer();if(page.home)refreshDailyMixes() } }
    private fun expandPlayer() {
        (getSystemService(INPUT_METHOD_SERVICE)as InputMethodManager).hideSoftInputFromWindow(query.windowToken,0)
        shell.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        expanded.visibility=View.VISIBLE;expanded.alpha=0f;expanded.translationY=dp(36).toFloat();updatePlayer()
        expanded.animate().alpha(1f).translationY(0f).setDuration(180).start()
    }
    private fun collapsePlayer() { expanded.animate().cancel();expanded.visibility=View.GONE;shell.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_AUTO }
    private fun showQuality() {
        val player=controller?:return
        val report=QualityExtras.decode(player.sessionExtras,player.currentMediaItem?.mediaId.orEmpty())
        val detail=if(report==null||report.summary.isEmpty())"Stream details will appear once audio is prepared." else report.details.joinToString("\n") { "${it.first}   ${it.second}" }
        AlertDialog.Builder(this).setTitle("Current stream quality").setMessage("$detail\n\nThese are the source stream properties. Android’s audio output can use a different format.")
            .setPositiveButton("Done",null).setNeutralButton("Change quality") { _,_->selectQuality() }.show()
    }
    private fun selectQuality() {
        work("Loading quality options…",{app.api.qualities()}) { options ->
            if(options.isEmpty()){status.text="No quality options are available. Connect your account first.";return@work}
            AlertDialog.Builder(this).setTitle("Quality for upcoming tracks").setItems(options.map { it.second }.toTypedArray()) { _,i ->
                work("Saving quality…",{app.account.quality(options[i].first)}) { status.text="${options[i].second} selected. Buffered tracks keep their current quality." }
            }.show()
        }
    }
    private val syncUiDelegate=lazy { ServerSyncUi(this,app.synchronization,app.executor) }
    private val syncUi by syncUiDelegate
    private fun account() {
        AlertDialog.Builder(this).setTitle("GrooveDL settings").setItems(arrayOf("Import Eclipse account","Audio quality","Open Eclipse website","Sign out",if(app.settings.continuePlaying)"Continue playing: On"else"Continue playing: Off","App updates","Synchronization")) { _,which ->
            when(which) {
                0->importFile.launch(arrayOf("application/json","text/plain","application/octet-stream"))
                1->selectQuality()
                2->try { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://eclipsemusic.app/sign-in"))) }catch(_:Exception){status.text="No browser is available."}
                4->toggleAutoplay()
                5->updateUi.settings()
                6->syncUi.show()
                3->AlertDialog.Builder(this).setMessage("Sign out of Eclipse on this phone?").setPositiveButton("Sign out") { _,_->
                    controller?.stop();controller?.clearMediaItems();generation++;app.account.clear();status.text="Signed out."
                }.setNegativeButton("Cancel",null).show()
            }
        }.show()
    }

    private fun connect() {
        val future=MediaController.Builder(this,SessionToken(this,ComponentName(this,PlaybackService::class.java)))
            .setListener(object:MediaController.Listener { override fun onExtrasChanged(controller:MediaController,extras:Bundle) { updatePlayer() } }).buildAsync()
        controllerFuture=future
        future.addListener({
            try {
                val player=future.get();if(isDestroyed){player.release();return@addListener};controller=player
                player.addListener(object:Player.Listener {
                    override fun onEvents(player:Player,events:Player.Events) {
                        updatePlayer()
                        if(page.section=="queue"&&page.parent==null) { val queue=queueRows();if(page.rows!=queue){page=page.copy(rows=queue);renderPage()} }
                    }
                    override fun onPlayerError(error:PlaybackException) { status.text=playbackError() }
                })
                updatePlayer();handleVoiceIntent(intent)
            }catch(_:Exception){if(!isDestroyed)status.text="Could not connect to the audio player."}
        },ContextCompat.getMainExecutor(this))
    }
    private fun updatePlayer() {
        val player=controller?:return
        val metadata=player.mediaMetadata
        val title=metadata.title?.toString()?.ifBlank { null }?:"Your next favourite"
        val artist=metadata.artist?.toString().orEmpty()
        val id=player.currentMediaItem?.mediaId.orEmpty()
        val report=QualityExtras.decode(player.sessionExtras,id)
        val favouriteTrack=currentRow()
        favouriteButton.isEnabled=favouriteTrack!=null
        if(favouriteTrack!=null)bindFavourite(favouriteButton,"favorites",favouriteTrack,"favourite")
        else { favouriteButton.isSelected=false;updateIcon(favouriteButton,"heart",muted,"Add favourite") }
        miniTitle.updateText(title);miniSubtitle.updateText(artist.ifBlank { "Find something to play" })
        miniQuality.updateText(if(report!=null&&report.summary.isNotEmpty())listOf(report.badge.uppercase(Locale.ROOT),report.rateLabel).filter { it.isNotEmpty() }.joinToString(" · ") else "")
        miniQuality.visibility=if(miniQuality.text.isEmpty())View.GONE else View.VISIBLE
        val symbol=if(player.isPlaying)"pause"else"play"
        val action=if(player.isPlaying)"Pause"else"Play"
        updateIcon(miniPlay,symbol,ink,action)
        val duration=player.duration.takeIf { it>0 }?:currentRow()?.duration?.coerceAtLeast(0)?:0L;val position=player.currentPosition.coerceAtLeast(0)
        miniProgress.progress=if(duration>0)(position*1000/duration).toInt()else 0
        val url=metadata.artworkUri?.toString().orEmpty()
        bindArt(miniArt,url)
        if(expanded.visibility==View.VISIBLE) {
            val displayArtist=artist.ifBlank { "Choose something to play" }
            if(fullTitle.text.toString()!=title||fullArtist.text.toString()!=displayArtist||fullAlbum.text.toString()!=metadata.albumTitle?.toString().orEmpty())expanded.resetTextFit()
            fullTitle.updateText(title);fullArtist.updateText(displayArtist);
            val titleDescription="$title. Tap for full track information."
            if(fullTitle.contentDescription!=titleDescription)fullTitle.contentDescription=titleDescription
            fullAlbum.updateText(metadata.albumTitle?.toString().orEmpty())
            bindArt(fullArt,url)
            updateIcon(fullPlay,symbol,ink,action)
            qualityButton.updateText(if(player.playerError!=null)"Playback failed · Tap for details" else if(report!=null&&report.summary.isNotEmpty())"${report.badge}  ·  ${report.summary}" else if(id.isEmpty())"Waiting for audio"else"Preparing audio…")
            if(!dragging){seek.progress=miniProgress.progress;elapsed.updateText(time(position));remaining.updateText("−${time((duration-position).coerceAtLeast(0))}")}
            seek.isEnabled=duration>0&&player.isCurrentMediaItemSeekable
            updateIcon(shuffleButton,"shuffle",if(player.shuffleModeEnabled)accent else muted,if(player.shuffleModeEnabled)"Shuffle on. Turn off"else"Shuffle off. Turn on")
            updateIcon(repeatButton,if(player.repeatMode==Player.REPEAT_MODE_ONE)"repeatOne"else"repeat",if(player.repeatMode!=Player.REPEAT_MODE_OFF)accent else muted,
                when(player.repeatMode){Player.REPEAT_MODE_ONE->"Repeat one. Turn off";Player.REPEAT_MODE_ALL->"Repeat all. Repeat one";else->"Repeat off. Repeat all"})
            playingState.updateText(when { player.playerError!=null->"Playback unavailable";player.playbackState==Player.STATE_BUFFERING->"Loading audio…";player.playbackState==Player.STATE_ENDED&&player.sessionExtras.getBoolean("autoplay.pending")->"Finding more music…";player.playbackState==Player.STATE_ENDED&&player.sessionExtras.getString("autoplay.message").orEmpty().isNotEmpty()->player.sessionExtras.getString("autoplay.message").orEmpty();player.playbackState==Player.STATE_ENDED->"Queue finished";player.isPlaying->"Tido · ${report?.badge?:"Streaming"}";player.mediaItemCount>0->"Paused";else->"" })
        }
    }
    private fun TextView.updateText(value:String) { if(text.toString()!=value)text=value }
    private fun bindFavourite(view:ImageButton,collection:String,row:Row,label:String) {
        val saved=app.library.list(collection).any { it.key==row.key }
        view.isSelected=saved;view.imageTintList=null
        updateIcon(view,if(saved)"heartFilled"else"heart",if(saved)accent else muted,if(saved)"Remove $label"else"Add $label")
        view.refreshDrawableState();view.invalidate()
    }
    private fun updateIcon(view:ImageButton,name:String,color:Int,description:String) {
        val state="$name:$color:$description"
        if(view.tag==state)return
        view.tag=state;view.setImageDrawable(PlayerIcon(name,color));view.contentDescription=description
    }
    private fun bindArt(view:ImageView,url:String) {
        if(view.tag==url)return
        view.setImageDrawable(PlayerIcon("music",Color.rgb(96,80,91)));artwork.load(view,url,if(view===fullArt)1000 else 256)
    }
    override fun onNewIntent(intent:Intent) { super.onNewIntent(intent);setIntent(intent);if(controller!=null)handleVoiceIntent(intent) }
    private fun handleVoiceIntent(request:Intent?) {
        if(request?.action!="android.media.action.MEDIA_PLAY_FROM_SEARCH")return
        request.action=null;val text=request.getStringExtra(android.app.SearchManager.QUERY)?.trim().orEmpty()
        if(text.isBlank()){status.text="Ask for an artist and song title.";return}
        query.setText(text)
        work("Searching Tido…",{app.api.search(text)}) { matches -> lastSearch=matches;page=Page("Search",matches,section="search");renderPage();if(matches.isNotEmpty())playRows(matches.take(1),0) }
    }
    private val ticker=object:Runnable { override fun run() {
        updatePlayer()
        if(page.home&&!mixesLoading&&app.library.tasteRevision.get()!=seenTasteRevision) {
            seenTasteRevision=app.library.tasteRevision.get()
            refreshDailyMixes()
        }
        handler.postDelayed(this,500)
    } }
    override fun onStart() { super.onStart();handler.post(ticker);if(page.home)refreshDailyMixes() }
    override fun onStop() { if(syncUiDelegate.isInitialized())syncUi.pause();handler.removeCallbacks(ticker);super.onStop() }
    override fun onResume(){super.onResume();if(::updateUi.isInitialized)updateUi.onResume()}
    override fun onPause(){if(::updateUi.isInitialized)updateUi.onPause();super.onPause()}
    override fun onDestroy() { if(syncUiDelegate.isInitialized())syncUi.close();lyricsDialog?.dismiss();updateUi.close();generation++;artwork.close();controller?.release();controllerFuture?.cancel(true);super.onDestroy() }
    private fun <T> work(message:String,action:()->T,done:(T)->Unit) {
        status.text=message;val id=++generation
        app.executor.execute { val result=runCatching(action);runOnUiThread { if(!isDestroyed&&id==generation)result.fold(onSuccess={status.text="";done(it)},onFailure={status.text=if(it is UserError)it.message else "The request failed. Please try again."}) } }
    }
    private fun horizontal()=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL }
    private fun vertical()=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    private fun label(value:String,size:Int,color:Int=ink,bold:Boolean=false)=TextView(this).apply {
        text=value;textSize=size.toFloat();setTextColor(color);typeface=Typeface.create(if(bold)"sans-serif-medium"else"sans-serif",Typeface.NORMAL)
        includeFontPadding=false;setLineSpacing(dp(3).toFloat(),1f)
    }
    private fun TextView.singleLine()=apply { maxLines=1;ellipsize=TextUtils.TruncateAt.END }
    private fun icon(name:String,description:String,size:Int=23,action:()->Unit)=object:ImageButton(this) {
        override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
            super.onSizeChanged(w,h,oldw,oldh)
            val x=((w-dp(size))/2).coerceAtLeast(0);val y=((h-dp(size))/2).coerceAtLeast(0)
            setPadding(x,y,x,y)
        }
    }.apply {
        contentDescription=description;setImageDrawable(PlayerIcon(name,ink));scaleType=ImageView.ScaleType.FIT_CENTER
        setPadding(dp((48-size)/2),dp((48-size)/2),dp((48-size)/2),dp((48-size)/2))
        background=RippleDrawable(ColorStateList.valueOf(Color.argb(32,255,255,255)),null,rounded(Color.WHITE,30));setOnClickListener { action() }
    }
    private fun pill(value:String,selected:Boolean,action:()->Unit)=TextView(this).apply {
        text=value;textSize=14f;typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL);setTextColor(if(selected)Color.WHITE else accent)
        gravity=Gravity.CENTER;setPadding(dp(18),0,dp(18),0);background=RippleDrawable(ColorStateList.valueOf(Color.argb(32,255,255,255)),rounded(if(selected)accent else surface,12),null)
        setOnClickListener { action() };isSelected=selected
    }
    private fun cover(radius:Int)=ImageView(this).apply {
        scaleType=ImageView.ScaleType.CENTER_CROP;setImageDrawable(PlayerIcon("music",Color.rgb(96,80,91)))
        background=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(Color.rgb(59,45,56),Color.rgb(35,31,40))).apply { cornerRadius=dp(radius).toFloat() }
        clipToOutline=true;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private fun rounded(color:Int,radius:Int)=GradientDrawable().apply { setColor(color);cornerRadius=dp(radius).toFloat() }
    private fun divider(parent:LinearLayout) { parent.addView(View(this).apply { setBackgroundColor(lineColor) },lp(-1,1)) }
    private fun space(parent:LinearLayout,height:Int) { parent.addView(View(this),lp(1,height)) }
    private fun time(ms:Long):String { val seconds=(ms/1000).coerceAtLeast(0);return if(seconds>=3600)String.format(Locale.ROOT,"%d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60)else String.format(Locale.ROOT,"%d:%02d",seconds/60,seconds%60) }
    private fun lp(width:Int,height:Int)=LinearLayout.LayoutParams(if(width<0)width else dp(width),if(height<0)height else dp(height))
    private fun dp(value:Int)=(value*resources.displayMetrics.density).toInt()
}
