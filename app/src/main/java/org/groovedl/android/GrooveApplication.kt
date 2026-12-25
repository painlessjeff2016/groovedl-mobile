package org.groovedl.android

import android.app.Application
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Executors

class GrooveApplication : Application() {
    lateinit var playback: PlaybackStore; private set
    lateinit var updates: AppUpdates; private set
    lateinit var account: SessionStore; private set
    lateinit var library: LibraryStore; private set
    lateinit var playlists: SavedPlaylists; private set
    lateinit var radio: RadioRepository; private set
    lateinit var settings: PlaybackSettings; private set
    lateinit var dailyMixes: DailyMixRepository; private set
    val mixExecutor = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())
    val synchronization:ManualFavourites by lazy { ManualFavourites.production(this) }
    lateinit var api: TidoApi; private set
    val executor = MoreExecutors.listeningDecorator(Executors.newFixedThreadPool(4))
    override fun onCreate() {
        super.onCreate();updates=AppUpdates(this); account = SessionStore(this); library = LibraryStore(this); api = TidoApi(account,packageName!="org.groovedl.android.physicalpilot")
        playback=PlaybackStore(this){library.list("queue")}
        dailyMixes = DailyMixRepository(this,library,api); dailyMixes.warmCatalogue()
        playlists=SavedPlaylists(this);radio=RadioRepository(library,api,dailyMixes);settings=PlaybackSettings(this)
        for (key in listOf("favorites", "artists", "recent", "albums", "queue")) library.list(key).forEach { api.rows[it.key] = it }
        playback.latest.entries.forEach { api.rows[it.track.key]=it.track }
    }
}
