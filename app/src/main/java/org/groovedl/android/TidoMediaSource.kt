package org.groovedl.android

import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.IOException
import java.util.concurrent.Future

@UnstableApi
class TidoMediaSource(private val item: MediaItem, private val app: GrooveApplication, private val factory: DefaultMediaSourceFactory) : CompositeMediaSource<String>() {
    private var child: MediaSource? = null
    private var publicItem = item
    private var task: Future<*>? = null
    @Volatile private var failure: IOException? = null
    @Volatile private var epoch = 0
    override fun getMediaItem(): MediaItem = publicItem
    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        super.prepareSourceInternal(mediaTransferListener); failure = null; val generation = ++epoch
        val handler = Handler(Looper.myLooper()!!)
        task = app.executor.submit {
            try {
                val id = item.mediaId.removePrefix("track:"); val info = app.api.stream(id)
                handler.post {
                    if (generation == epoch) {
                        // Bind properties to this queue occurrence, including repeated recordings.
                        publicItem = item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon()
                            .setExtras(QualityExtras.encode(item.mediaId, info.quality)).build()).build()
                        val resolved = publicItem.buildUpon().setUri(info.url).setMimeType(info.mime).build()
                        child = factory.createMediaSource(resolved); prepareChildSource("stream", child!!)
                    }
                }
            } catch (error: Exception) { if(generation == epoch) failure = StreamPreparationException(PlaybackErrors.preparation(error)) }
        }
    }
    override fun onChildSourceInfoRefreshed(childSourceId: String, mediaSource: MediaSource, newTimeline: Timeline) {
        // Browsers/controllers receive stable IDs, never expiring signed stream URLs.
        refreshSourceInfo(object : ForwardingTimeline(newTimeline) {
            override fun getWindow(windowIndex: Int, window: Timeline.Window, defaultPositionProjectionUs: Long): Timeline.Window {
                super.getWindow(windowIndex, window, defaultPositionProjectionUs); window.mediaItem = publicItem; return window
            }
        })
    }
    override fun maybeThrowSourceInfoRefreshError() { failure?.let { throw it }; super.maybeThrowSourceInfoRefreshError() }
    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod = child!!.createPeriod(id, allocator, startPositionUs)
    override fun releasePeriod(mediaPeriod: MediaPeriod) { child?.releasePeriod(mediaPeriod) }
    override fun releaseSourceInternal() { epoch++; task?.cancel(true); super.releaseSourceInternal(); child = null }
    class Factory(private val app: GrooveApplication, private val delegate: DefaultMediaSourceFactory) : MediaSource.Factory {
        override fun createMediaSource(mediaItem: MediaItem): MediaSource = if (mediaItem.mediaId.startsWith("track:")) TidoMediaSource(mediaItem, app, delegate) else delegate.createMediaSource(mediaItem)
        override fun getSupportedTypes(): IntArray = delegate.supportedTypes
        override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider): MediaSource.Factory { delegate.setDrmSessionManagerProvider(provider); return this }
        override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy): MediaSource.Factory { delegate.setLoadErrorHandlingPolicy(policy); return this }
    }
}
