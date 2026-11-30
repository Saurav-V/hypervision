package dev.iptvplayer.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import dev.iptvplayer.data.Channel
import dev.iptvplayer.data.Repo

/**
 * Wraps ExoPlayer for live IPTV: per-channel headers, HLS fallback for
 * extension-less URLs, live-window recovery and automatic reconnects.
 */
class PlayerController(
    private val ctx: Context,
    private val view: PlayerView,
    private val onStatus: (String?) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var retries = 0
    private var forceHls = false
    private val retryRunnable = Runnable { start() }

    var current: Channel? = null
        private set

    private val player: ExoPlayer = ExoPlayer.Builder(
        ctx,
        DefaultRenderersFactory(ctx).setEnableDecoderFallback(true),
    )
        // Small start buffer: channels start fast; a larger max buffer absorbs jitter.
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(8_000, 40_000, 1_000, 2_000).build())
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            true,
        )
        .build()

    init {
        view.player = player
        view.useController = false
        view.keepScreenOn = true
        player.playWhenReady = true
        // Live TV: only show subtitles the stream marks as forced, not merely "default".
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setIgnoredTextSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    retries = 0
                    onStatus(null)
                }
                if (state == Player.STATE_ENDED) scheduleRetry() // live stream dropped
            }

            override fun onPlayerError(error: PlaybackException) = handleError(error)
        })
    }

    fun play(ch: Channel) {
        current = ch
        retries = 0
        forceHls = false
        // Release the decoder so the new channel gets one configured for its own
        // resolution. Reusing it across channels of different sizes leaves stale
        // frames around a smaller picture on some decoders (e.g. the emulator's).
        main.removeCallbacks(retryRunnable)
        player.stop()
        player.clearMediaItems()
        start()
    }

    /** Swap in refreshed metadata for the same stream without re-tuning. */
    fun adopt(ch: Channel) {
        if (current?.url == ch.url) current = ch
    }

    fun stop() {
        main.removeCallbacks(retryRunnable)
        player.stop()
    }

    fun resume() {
        if (current != null) start()
    }

    fun release() {
        main.removeCallbacks(retryRunnable)
        player.release()
    }

    private fun start() {
        main.removeCallbacks(retryRunnable)
        val ch = current ?: return
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(ch.userAgent ?: Repo.prefs.effectiveUserAgent)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(20_000)
        ch.referrer?.let { http.setDefaultRequestProperties(mapOf("Referer" to it)) }
        val item = MediaItem.Builder().setUri(ch.url)
        val mime = if (forceHls) MimeTypes.APPLICATION_M3U8 else guessMime(ch.url)
        if (mime != null) item.setMimeType(mime)
        val source = DefaultMediaSourceFactory(DefaultDataSource.Factory(ctx, http)).createMediaSource(item.build())
        player.setMediaSource(source)
        player.prepare()
        player.play()
    }

    private fun handleError(e: PlaybackException) {
        when (e.errorCode) {
            PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                player.seekToDefaultPosition()
                player.prepare()
                return
            }
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> if (!forceHls) {
                // Extension-less URLs are often HLS; try again as HLS before giving up.
                forceHls = true
                start()
                return
            }
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> if (retries >= 2) {
                onStatus("Stream unavailable (${e.cause?.message ?: "HTTP error"})")
                return
            }
        }
        scheduleRetry(e)
    }

    private fun scheduleRetry(e: PlaybackException? = null) {
        if (retries >= MAX_RETRIES) {
            onStatus("Can't play this channel" + (e?.let { " — ${it.errorCodeName}" } ?: ""))
            return
        }
        retries++
        onStatus("Reconnecting… ($retries/$MAX_RETRIES)")
        main.postDelayed(retryRunnable, 1_000L * retries)
    }

    private fun guessMime(url: String): String? {
        val path = url.substringBefore('?').lowercase()
        return when {
            path.endsWith(".m3u8") || path.contains(".m3u8") -> MimeTypes.APPLICATION_M3U8
            path.endsWith(".mpd") -> MimeTypes.APPLICATION_MPD
            else -> null
        }
    }

    companion object {
        private const val MAX_RETRIES = 6
    }
}
