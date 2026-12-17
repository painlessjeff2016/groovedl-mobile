package org.groovedl.android

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import androidx.media3.session.SessionError
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.Callable

fun Row.mediaItem(): MediaItem {
    val metadata = MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album)
        .setIsBrowsable(kind != "track").setIsPlayable(kind == "track" || kind == "mix" || kind == "saved")
        .setMediaType(when (kind) { "track" -> MediaMetadata.MEDIA_TYPE_MUSIC; "album" -> MediaMetadata.MEDIA_TYPE_ALBUM; "artist" -> MediaMetadata.MEDIA_TYPE_ARTIST; else -> MediaMetadata.MEDIA_TYPE_PLAYLIST })
    if (artwork.isNotBlank()) metadata.setArtworkUri(Uri.parse(artwork))
    return MediaItem.Builder().setMediaId(key).setUri("tido://track/" + Uri.encode(id)).setMediaMetadata(metadata.build()).build()
}
fun folder(id: String, title: String): MediaItem = MediaItem.Builder().setMediaId(id).setMediaMetadata(MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false).setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).build()).build()

@UnstableApi
class PlaybackService : MediaLibraryService() {
    private lateinit var app: GrooveApplication
    private lateinit var player: ExoPlayer
    private var librarySession: MediaLibrarySession? = null
    private val mixRefreshPending=java.util.concurrent.atomic.AtomicBoolean(false)
    private val searches = java.util.concurrent.ConcurrentHashMap<String, List<Row>>()
    private val historyHandler=Handler(Looper.getMainLooper())
    private lateinit var historyTracker: ListeningTracker
    private val continuation=ContinuationGate()
    private var queueRevision=0L
    private var continuationPending=false
    private var continuationMessage=""
    private var lastCheckpointAt=0L
    private var recorded = false
    private var publishedQuality: String? = null
    override fun onCreate() {
        super.onCreate(); app = application as GrooveApplication
        val data = OkHttpDataSource.Factory(app.api.mediaClient)
        player = ExoPlayer.Builder(this).setMediaSourceFactory(TidoMediaSource.Factory(app, DefaultMediaSourceFactory(data))).build()
        player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        restorePlayback()
        val initialContext=listeningContext()
        historyTracker=ListeningTracker.durable(initial=app.library.database.listening(app.library.scope,initialContext),
            pending=app.library.database.pendingListening(app.library.scope),checkpoint={ checkpoint->
                try{app.library.database.saveListening(app.library.scope,checkpoint)}catch(_:Exception){
                    android.util.Log.e("GrooveDL","Listening checkpoint could not be confirmed; playback continues.")
                    continuationMessage="Listening checkpoint could not be saved; retrying."
                }
            }) { event ->
            try { app.library.record(event);true }
            catch (_: Exception) {
                android.util.Log.e("GrooveDL", "Local listening history write failed; frozen event will be retried.")
                continuationMessage="Listening history could not be saved; retrying."
                false
            }
        }
        historyHandler.postDelayed(historyTick,1000)
        player.setHandleAudioBecomingNoisy(true); player.setWakeMode(C.WAKE_MODE_LOCAL)
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                updateHistory();checkContinuation();publishQuality()
                if(events.containsAny(Player.EVENT_TIMELINE_CHANGED,Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_POSITION_DISCONTINUITY,Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_PLAYBACK_STATE_CHANGED,Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED,Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED))savePlayback()
            }
            override fun onTimelineChanged(timeline:androidx.media3.common.Timeline,reason:Int) {
                if(reason==Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED){queueRevision++;continuationMessage=""}
            }
            override fun onPlayWhenReadyChanged(playWhenReady:Boolean,reason:Int) { if(!playWhenReady)queueRevision++ }
            override fun onPositionDiscontinuity(oldPosition:Player.PositionInfo,newPosition:Player.PositionInfo,reason:Int) {
                if(reason==Player.DISCONTINUITY_REASON_SEEK)queueRevision++
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { updateHistory(true);recorded = false; recordRecent() }
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) recordRecent() }

        })
        val activity = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        librarySession = MediaLibrarySession.Builder(this, player, Callback()).setSessionActivity(activity).build()
    }
    private fun recordRecent() {
        if(recorded||!player.isPlaying)return
        try {
            val row=player.currentMediaItem?.mediaId?.let{app.api.rows[it]?:app.library.find(it)}?:return
            app.library.recent(row);recorded=true
        }catch(_:Exception){
            android.util.Log.e("GrooveDL","Recent music write could not be confirmed; playback continues.")
            continuationMessage="Recent music could not be saved; retrying."
        }
    }
    private val historyTick=object:Runnable {
        override fun run() { recordRecent();historyTracker.tick(SystemClock.elapsedRealtime(),System.currentTimeMillis());checkContinuation();publishQuality();if(player.isPlaying&&SystemClock.elapsedRealtime()-lastCheckpointAt>=5000)savePlayback();historyHandler.postDelayed(this,1000) }
    }
    private fun updateHistory(transition:Boolean=false) {
        val row=player.currentMediaItem?.mediaId?.let { app.api.rows[it]?:app.library.find(it) }
        historyTracker.state(row,player.duration,player.isPlaying,SystemClock.elapsedRealtime(),System.currentTimeMillis(),transition,listeningContext())
    }
    private fun listeningContext():String {
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        digest.update(player.currentMediaItemIndex.toString().toByteArray(Charsets.UTF_8))
        for(i in 0 until player.mediaItemCount) {
            val bytes=player.getMediaItemAt(i).mediaId.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array());digest.update(bytes)
        }
        // A queue-context fence only; the listening identity itself is a random durable UUID.
        return digest.digest().joinToString(""){"%02x".format(it)}
    }
    private fun publishQuality() {
        val id = player.currentMediaItem?.mediaId.orEmpty()
        var quality = player.currentMediaItem?.mediaMetadata?.extras?.let { QualityExtras.decode(it,id) } ?: QualityReport()
        for (group in player.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) if (group.isTrackSelected(i)) {
                val format = group.getTrackFormat(i)
                val bits = when (format.pcmEncoding) {
                    C.ENCODING_PCM_8BIT -> 8
                    C.ENCODING_PCM_16BIT -> 16
                    C.ENCODING_PCM_24BIT -> 24
                    C.ENCODING_PCM_32BIT -> 32
                    else -> 0
                }
                quality = quality.withSelectedFormat(format.sampleMimeType, format.sampleRate, bits,
                    format.averageBitrate, format.channelCount)
                break
            }
        }
        val error=player.playerError?.let { PlaybackErrors.explain(it) }.orEmpty()
        val update = "$id|$quality|$error|${app.settings.continuePlaying}|$continuationPending|$continuationMessage"
        if (publishedQuality != update) {
            publishedQuality = update
            librarySession?.setSessionExtras(QualityExtras.encode(id, quality).apply {
                putString("playback.error",error);putString("playback.error.id",id)
                putBoolean("autoplay.pending",continuationPending);putString("autoplay.message",continuationMessage)
            })
        }
    }
    private fun continuationState():ContinuationState {
        val ended=player.playbackState==Player.STATE_ENDED
        val remaining=if(player.duration>0)player.duration-player.currentPosition else Long.MAX_VALUE
        return ContinuationState(app.settings.continuePlaying,player.playWhenReady,player.repeatMode==Player.REPEAT_MODE_OFF,
            player.playerError==null&&(ended||player.isPlaying&&remaining in 0..20000L),queueRevision,app.settings.revision.get(),
            player.currentMediaItem?.mediaId.orEmpty(),player.currentMediaItemIndex,player.mediaItemCount,ended)
    }
    private fun checkContinuation() {
        val ticket=continuation.begin(continuationState())?:return
        val item=player.currentMediaItem
        val row=item?.mediaId?.let { app.api.rows[it]?:app.library.find(it) }
        if(row==null) { continuation.complete(ticket,continuationState());return }
        val seed=RadioExtras.seed(item)?:RadioSeed.song(row)
        val queued=(maxOf(0,player.mediaItemCount-200) until player.mediaItemCount).mapNotNull { i->app.api.rows[player.getMediaItemAt(i).mediaId] }
        continuationPending=true;continuationMessage=""
        app.executor.execute {
            val result=runCatching { app.radio.generate(seed,queued+app.library.history().take(100).map { it.track }) }
            historyHandler.post {
                if(librarySession==null)return@post
                val accepted=continuation.complete(ticket,continuationState())
                continuationPending=false
                if(accepted) result.fold(onSuccess={ tracks ->
                    val ended=player.playbackState==Player.STATE_ENDED
                    val next=player.mediaItemCount
                    player.addMediaItems(tracks.map { RadioExtras.attach(it.mediaItem(),seed) })
                    if(ended){player.seekToDefaultPosition(next);player.prepare();player.play()}
                },onFailure={continuationMessage=if(it is UserError)it.message.orEmpty()else"Could not continue playback. Try another radio."})
                publishQuality()
            }
        }
    }
    private fun restorePlayback() {
        val saved=app.playback.latest
        player.shuffleModeEnabled=saved.shuffle;player.repeatMode=saved.repeat
        if(saved.entries.isEmpty())return
        val items=saved.entries.map { entry -> app.api.rows[entry.track.key]=entry.track;RadioExtras.attach(entry.track.mediaItem(),entry.radio) }
        player.setMediaItems(items,saved.index,saved.positionMs)
        player.setShuffleOrder(DefaultShuffleOrder(saved.order.toIntArray(),System.currentTimeMillis()))
        // Do not prepare or play here: browsing a restored session needs no account/network.
    }
    private fun savePlayback() {
        val entries=(0 until player.mediaItemCount).map { i ->
            val item=player.getMediaItemAt(i)
            val row=app.api.rows[item.mediaId]?:app.library.find(item.mediaId)
                ?:if(item.mediaId.startsWith("track:"))Row("track",item.mediaId.removePrefix("track:"),item.mediaMetadata.title?.toString().orEmpty(),item.mediaMetadata.artist?.toString().orEmpty(),item.mediaMetadata.albumTitle?.toString().orEmpty(),item.mediaMetadata.artworkUri?.toString().orEmpty())else return
            PlaybackEntry(row,RadioExtras.seed(item))
        }
        val timeline=player.currentTimeline
        val order=ArrayList<Int>();var next=timeline.getFirstWindowIndex(true)
        while(next!=C.INDEX_UNSET&&order.size<entries.size){order.add(next);next=timeline.getNextWindowIndex(next,Player.REPEAT_MODE_OFF,true)}
        app.playback.save(PlaybackSnapshot(entries,if(entries.isEmpty())0 else player.currentMediaItemIndex.coerceIn(entries.indices),
            if(entries.isEmpty())0 else player.currentPosition.coerceAtLeast(0),player.shuffleModeEnabled,player.repeatMode,
            order.takeIf { it.size==entries.size }?:entries.indices.toList()))
        lastCheckpointAt=SystemClock.elapsedRealtime()
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = librarySession
    override fun onTaskRemoved(rootIntent:Intent?){savePlayback();super.onTaskRemoved(rootIntent)}
    override fun onDestroy() { historyHandler.removeCallbacksAndMessages(null);updateHistory();savePlayback(); librarySession?.release();librarySession=null; player.release(); super.onDestroy() }
    private fun <T> io(block: () -> T): ListenableFuture<T> = Futures.submit(Callable { block() }, app.executor)
    private inner class Callback : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(LibraryResult.ofItem(folder("root", "GrooveDL"), LibraryParams.Builder().setExtras(Bundle().apply { putBoolean("android.media.browse.SEARCH_SUPPORTED", true) }).build()))
        override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = io {
            try {
                val items = when (parentId) {
                    "root" -> listOf(folder("mixes", "Daily Mixes"), folder("playlists", "Playlists"), folder("favorites", "Favourites"), folder("artists", "Favourite artists"), folder("recent", "Recently played"), folder("albums", "Saved albums"), folder("queue", "Last queue"))
                    "mixes" -> {
                        val cached=app.dailyMixes.cached()
                        if(mixRefreshPending.compareAndSet(false,true))app.mixExecutor.execute {
                            try {
                                val updated=app.dailyMixes.getOrGenerate()
                                if(updated!=cached)Handler(Looper.getMainLooper()).post { librarySession?.notifyChildrenChanged("mixes",updated.size,params) }
                            } catch(_:UserError) { /* Cached mixes stay available; the phone offers refresh diagnostics. */ }
                            finally { mixRefreshPending.set(false) }
                        }
                        cached.map { it.row.mediaItem() }
                    }
                    "playlists" -> app.playlists.list().map { it.mediaItem() }
                    "queue" -> app.playback.latest.entries.map { it.track.mediaItem() }
                    "favorites", "artists", "recent", "albums" -> app.library.list(parentId).map { it.mediaItem() }
                    else -> app.playlists.getIfSaved(parentId)?.tracks?.also { rows -> rows.forEach { app.api.rows[it.key]=it } }?.map { it.mediaItem() } ?: app.dailyMixes.find(parentId)?.tracks?.map { it.mediaItem() } ?: app.api.rows[parentId]?.let { app.api.children(it).map { row -> row.mediaItem() } } ?: emptyList()
                }
                val start = (page.toLong() * pageSize).coerceIn(0, items.size.toLong()).toInt()
                LibraryResult.ofItemList(items.drop(start).take(pageSize.coerceAtLeast(0)), params)
            } catch (_: Exception) { LibraryResult.ofError(SessionError.ERROR_IO) }
        }
        override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String): ListenableFuture<LibraryResult<MediaItem>> {
            return io {
                try {
                    val row = app.playlists.getIfSaved(mediaId)?.row ?: app.dailyMixes.find(mediaId)?.row ?: app.api.rows[mediaId] ?: app.library.find(mediaId)
                    if(row==null)LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)else LibraryResult.ofItem(row.mediaItem(),null)
                } catch(_:Exception){LibraryResult.ofError(SessionError.ERROR_IO)}
            }
        }
        override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?): ListenableFuture<LibraryResult<Void>> = io {
            try {
                val rows = app.api.search(query); if (searches.size > 20) searches.clear(); searches[query] = rows
                Handler(Looper.getMainLooper()).post { session.notifySearchResultChanged(browser, query, rows.size, params) }
                LibraryResult.ofVoid(params)
            } catch (_: Exception) { LibraryResult.ofError(SessionError.ERROR_IO) }
        }
        override fun onGetSearchResult(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = io {
            try {
                val rows = searches[query] ?: app.api.search(query)
                val start = (page.toLong() * pageSize).coerceIn(0, rows.size.toLong()).toInt()
                LibraryResult.ofItemList(rows.drop(start).take(pageSize.coerceAtLeast(0)).map { it.mediaItem() }, params)
            } catch (_: Exception) { LibraryResult.ofError(SessionError.ERROR_IO) }
        }
        override fun onAddMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>): ListenableFuture<List<MediaItem>> = io {
            mediaItems.flatMap { item ->
                val query = item.requestMetadata.searchQuery
                if (!query.isNullOrBlank()) app.api.search(query).take(1).map { it.mediaItem() }
                else {
                    val mix=app.dailyMixes.find(item.mediaId)
                    val saved=app.playlists.getIfSaved(item.mediaId)
                    if(saved!=null)saved.tracks.map { app.api.rows[it.key]=it;it.mediaItem() }
                    else if(mix!=null)mix.tracks.map { it.mediaItem() }
                    else {
                        val row = app.api.rows[item.mediaId] ?: app.library.find(item.mediaId)
                        if (row == null || row.kind != "track") emptyList() else listOf(RadioExtras.attach(row.mediaItem(),RadioExtras.seed(item)))
                    }
                }
            }
        }
    }
}
