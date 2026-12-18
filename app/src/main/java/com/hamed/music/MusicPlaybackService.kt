package com.hamed.music

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.schabi.newpipe.extractor.Page

@OptIn(UnstableApi::class)
class MusicPlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private var player: ExoPlayer? = null
    private val refillScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var refillPage: Page? = null
    private var refilling = false
    private var observedGeneration = -1
    private val queuedUrls = mutableSetOf<String>()

    override fun onCreate() {
        super.onCreate()
        val upstream = DefaultHttpDataSource.Factory()
            .setUserAgent("Mozilla/5.0 (Linux; Android 15; Android) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
            .setConnectTimeoutMs(20000)
            .setReadTimeoutMs(30000)
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(mapOf(
                "Referer" to "https://www.youtube.com/",
                "Origin" to "https://www.youtube.com"
            ))
        val resolving = ResolvingDataSource.Factory(upstream) { dataSpec ->
            val watchUrl = dataSpec.uri.toString()
            val streamUrl = YoutubePlaybackResolver.resolve(watchUrl)
            dataSpec.withUri(Uri.parse(streamUrl))
        }
        val mediaSourceFactory = DefaultMediaSourceFactory(resolving)
        val exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()
        exoPlayer.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            true
        )
        exoPlayer.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                maybeRefillQueue(exoPlayer)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) maybeRefillQueue(exoPlayer)
            }
        })
        player = exoPlayer
        mediaSession = MediaSession.Builder(this, exoPlayer).build()
    }

    private fun maybeRefillQueue(exoPlayer: ExoPlayer) {
        val remaining = exoPlayer.mediaItemCount - exoPlayer.currentMediaItemIndex
        if (remaining > 4 || refilling) return
        val generation = queueGeneration
        if (generation != observedGeneration) {
            observedGeneration = generation
            refillPage = null
            queuedUrls.clear()
        }
        (0 until exoPlayer.mediaItemCount).forEach { index ->
            exoPlayer.getMediaItemAt(index).localConfiguration?.uri?.toString()?.let { queuedUrls.add(it) }
        }
        refilling = true
        refillScope.launch {
            try {
                val query = queueSearchQuery.ifBlank { "popular Arabic music songs" }
                var attempts = 0
                while (attempts < 4 && exoPlayer.mediaItemCount - exoPlayer.currentMediaItemIndex <= 4) {
                    val batch = YoutubeCatalog.searchBatch(query, queueMusicSearch, refillPage)
                    refillPage = batch.nextPage
                    val fresh = batch.tracks.filter { queuedUrls.add(it.preview) }
                    if (fresh.isNotEmpty()) {
                        val additions = fresh.map { track ->
                            MediaItem.Builder()
                                .setUri(track.preview)
                                .setMimeType("application/dash+xml")
                                .setMediaMetadata(
                                    MediaMetadata.Builder()
                                        .setTitle(track.title)
                                        .setArtist(track.artist)
                                        .setArtworkUri(Uri.parse(track.artwork))
                                        .build()
                                )
                                .build()
                        }
                        exoPlayer.addMediaItems(additions)
                    }
                    if (refillPage == null) break
                    attempts++
                }
            } catch (_: Exception) {
                // Keep the current queue playing if YouTube temporarily refuses a request.
            } finally {
                refilling = false
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onDestroy() {
        refillScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        mediaSession?.release()
        mediaSession = null
        player?.release()
        player = null
        super.onDestroy()
    }

    companion object {
        @Volatile var queueSearchQuery: String = "popular Arabic music songs"
        @Volatile var queueGeneration: Int = 0
        @Volatile var queueMusicSearch: Boolean = true

        fun prepareQueue(query: String, musicSearch: Boolean) {
            queueSearchQuery = query.ifBlank { "popular Arabic music songs" }
            queueMusicSearch = musicSearch
            queueGeneration += 1
        }
    }
}
