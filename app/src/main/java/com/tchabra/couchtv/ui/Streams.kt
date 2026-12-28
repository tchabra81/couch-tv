package com.tchabra.couchtv.ui

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.tchabra.couchtv.data.Prefs

/** What the full-screen player and Multiview share about building and explaining streams. */
object Streams {

    fun httpFactory(): DefaultHttpDataSource.Factory = DefaultHttpDataSource.Factory()
        .setUserAgent(Prefs.userAgent)
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(15_000)
        .setReadTimeoutMs(30_000)

    /**
     * A player for one Multiview screen: smaller buffers and, where a stream offers
     * several sizes, no more than 720p, so four can run at once.
     */
    fun tilePlayer(ctx: Context): ExoPlayer {
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(4_000, 15_000, 1_500, 2_500)
            .build()
        val tracks = DefaultTrackSelector(ctx)
        tracks.setParameters(tracks.buildUponParameters().setMaxVideoSize(1280, 720))
        return ExoPlayer.Builder(ctx, DefaultRenderersFactory(ctx).setEnableDecoderFallback(true))
            .setMediaSourceFactory(DefaultMediaSourceFactory(ctx).setDataSourceFactory(httpFactory()))
            .setLoadControl(load)
            .setTrackSelector(tracks)
            .build()
            // A stream the server closes reconnects instead of freezing on its last picture.
            .apply { repeatMode = Player.REPEAT_MODE_ONE }
    }

    fun mediaItem(p: PlayItem, fallback: Boolean): MediaItem {
        val url = if (fallback && p.altUrl != null) p.altUrl else p.url
        val builder = MediaItem.Builder()
            .setUri(url)
            .setMediaId(p.saved.key)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(p.saved.title).build())
        if (url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)) {
            builder.setMimeType(MimeTypes.APPLICATION_M3U8)
        }
        return builder.build()
    }

    /** The HTTP status the provider answered with, if that's why playback failed. */
    fun httpStatus(error: PlaybackException): Int? {
        var cause: Throwable? = error.cause
        while (cause != null) {
            if (cause is HttpDataSource.InvalidResponseCodeException) return cause.responseCode
            cause = cause.cause
        }
        return null
    }

    fun isDecoderProblem(error: PlaybackException): Boolean = when (error.errorCode) {
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED -> true
        else -> false
    }

    fun describe(error: PlaybackException): String {
        val code = httpStatus(error)
        if (code != null) {
            return when (code) {
                401, 403, 458, 509 -> "The provider refused the stream ($code). Another device may be using your connection."
                404 -> "This stream isn't available right now (404)."
                in 500..599 -> "The provider's server had an error ($code)."
                else -> "Server error $code."
            }
        }
        var cause: Throwable? = error.cause
        while (cause != null) {
            if (cause is HttpDataSource.HttpDataSourceException) return "Couldn't reach the stream. Check your internet connection."
            cause = cause.cause
        }
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ->
                "This TV can't decode this stream's format. Try switching the stream format in Settings."
            else -> error.errorCodeName
        }
    }
}
