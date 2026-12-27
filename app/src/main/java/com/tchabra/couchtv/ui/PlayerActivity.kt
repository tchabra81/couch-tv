package com.tchabra.couchtv.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.dispose
import coil.load
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.EpgEntry
import com.tchabra.couchtv.data.Guide
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.util.formatClock
import com.tchabra.couchtv.util.formatDuration
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class PlayerActivity : AppCompatActivity() {

    private lateinit var player: ExoPlayer
    private lateinit var playerView: PlayerView
    private lateinit var overlay: View
    private lateinit var strip: LinearLayout
    private lateinit var overlayLogo: ImageView
    private lateinit var overlayLogoText: TextView
    private lateinit var overlayChannel: TextView
    private lateinit var overlayTitle: TextView
    private lateinit var overlayTimeRow: View
    private lateinit var overlayStart: TextView
    private lateinit var overlayEnd: TextView
    private lateinit var overlayLeft: TextView
    private lateinit var overlayProgress: ProgressBar
    private lateinit var overlayNextLabel: View
    private lateinit var overlayNext: TextView
    private lateinit var overlayClock: TextView
    private lateinit var errorView: TextView

    private var items: List<PlayItem> = emptyList()
    private var isLive = false
    private var lastIndex = -1
    private val triedFallback = HashSet<Int>()
    private val handler = Handler(Looper.getMainLooper())
    private var epgJob: Job? = null

    private val hideOverlay = Runnable { overlay.isVisible = false }
    private val progressSaver = object : Runnable {
        override fun run() {
            saveProgress()
            handler.postDelayed(this, 10_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        items = PlayQueue.items
        if (items.isEmpty()) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_player)
        playerView = findViewById(R.id.player_view)
        overlay = findViewById(R.id.live_overlay)
        strip = findViewById(R.id.ov_strip)
        overlayLogo = findViewById(R.id.ov_logo)
        overlayLogoText = findViewById(R.id.ov_logo_text)
        overlayChannel = findViewById(R.id.ov_channel)
        overlayTitle = findViewById(R.id.ov_title)
        overlayTimeRow = findViewById(R.id.ov_time_row)
        overlayStart = findViewById(R.id.ov_start)
        overlayEnd = findViewById(R.id.ov_end)
        overlayLeft = findViewById(R.id.ov_left)
        overlayProgress = findViewById(R.id.ov_progress)
        overlayNextLabel = findViewById(R.id.ov_next_label)
        overlayNext = findViewById(R.id.ov_next)
        overlayClock = findViewById(R.id.ov_clock)
        errorView = findViewById(R.id.player_error)

        val start = PlayQueue.startIndex.coerceIn(0, items.size - 1)
        isLive = items[start].isLive

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(Prefs.userAgent)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
        val renderers = DefaultRenderersFactory(this).setEnableDecoderFallback(true)
        player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(http))
            .build()
        playerView.player = player
        playerView.useController = !isLive
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
        playerView.keepScreenOn = true
        playerView.requestFocus()
        player.addListener(listener)

        val startPosition = if (isLive) C.TIME_UNSET else PlayQueue.startPositionMs
        player.setMediaItems(items.map { mediaItem(it, fallback = false) }, start, startPosition)
        player.prepare()
        player.playWhenReady = true
        if (!isLive && PlayQueue.startPositionMs > 0) toast("Resuming at ${formatDuration(PlayQueue.startPositionMs)}")
        if (!isLive) handler.postDelayed(progressSaver, 10_000)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!isLive && playerView.isControllerFullyVisible) {
                    playerView.hideController()
                } else {
                    finish()
                }
            }
        })
    }

    private fun mediaItem(p: PlayItem, fallback: Boolean): MediaItem {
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

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            onItemChanged(reason)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) errorView.isVisible = false
        }

        override fun onPlayerError(error: PlaybackException) {
            handleError(error)
        }
    }

    private fun handleError(error: PlaybackException) {
        val index = player.currentMediaItemIndex
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            player.seekToDefaultPosition()
            player.prepare()
            return
        }
        val item = items.getOrNull(index)
        if (item?.altUrl != null && triedFallback.add(index)) {
            // HLS didn't work for this channel; try MPEG-TS (or the other way round).
            player.replaceMediaItem(index, mediaItem(item, fallback = true))
            player.seekTo(index, C.TIME_UNSET)
            player.prepare()
            player.playWhenReady = true
            return
        }
        val what = if (isLive) "this channel" else "this video"
        val hint = if (isLive) "\n\n▲ ▼ to try another channel · Back to exit" else "\n\nBack to exit"
        errorView.text = "Couldn't play $what.\n${describe(error)}$hint"
        errorView.isVisible = true
        if (isLive) showOverlay()
    }

    private fun describe(error: PlaybackException): String {
        var cause: Throwable? = error.cause
        while (cause != null) {
            if (cause is HttpDataSource.InvalidResponseCodeException) {
                return when (cause.responseCode) {
                    401, 403 -> "The provider refused the stream (${cause.responseCode}). Another device may be using your connection."
                    404 -> "This stream isn't available right now (404)."
                    in 500..599 -> "The provider's server had an error (${cause.responseCode})."
                    else -> "Server error ${cause.responseCode}."
                }
            }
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

    private fun onItemChanged(reason: Int) {
        val index = player.currentMediaItemIndex
        if (!isLive && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && lastIndex in items.indices && lastIndex != index) {
            // Finished the previous episode.
            Prefs.removeProgress(items[lastIndex].saved.key)
        }
        lastIndex = index
        errorView.isVisible = false
        val item = items.getOrNull(index) ?: return
        if (isLive) {
            Prefs.addRecentChannel(item.saved)
            showOverlay()
            loadGuide(item)
        } else if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            toast("Up next: ${item.saved.title}")
        }
    }

    private fun showOverlay() {
        val index = player.currentMediaItemIndex
        val item = items.getOrNull(index) ?: return
        val saved = item.saved
        val number = saved.subtitle?.removePrefix("Ch ")
        overlayChannel.text = listOfNotNull(number?.let { "Ch $it" }, saved.title).joinToString(" · ")
        val image = saved.image
        if (image != null) {
            overlayLogoText.isVisible = false
            overlayLogo.load(image) {
                listener(onError = { _, _ ->
                    overlayLogoText.text = initials(saved.title)
                    overlayLogoText.isVisible = true
                })
            }
        } else {
            overlayLogo.dispose()
            overlayLogo.setImageDrawable(null)
            overlayLogoText.text = initials(saved.title)
            overlayLogoText.isVisible = true
        }
        overlayClock.text = formatClock(System.currentTimeMillis() / 1000)
        renderGuide(item, Guide.cached(item.streamId))
        renderStrip(index)
        overlay.isVisible = true
        handler.removeCallbacks(hideOverlay)
        handler.postDelayed(hideOverlay, 6000)
    }

    private fun toggleOverlay() {
        if (overlay.isVisible) {
            handler.removeCallbacks(hideOverlay)
            overlay.isVisible = false
        } else {
            showOverlay()
        }
    }

    private fun renderGuide(item: PlayItem, list: List<EpgEntry>?) {
        val now = Guide.nowSeconds()
        val current = list?.let { Guide.current(it, now) }
        val next = list?.let { Guide.upcoming(it, now) }?.firstOrNull()
        if (current != null) {
            overlayTitle.text = current.title
            overlayStart.text = formatClock(current.start)
            overlayEnd.text = formatClock(current.end)
            overlayProgress.progress = Guide.progress(current, now)
            val left = ((current.end - now) / 60).coerceAtLeast(1)
            overlayLeft.text = "$left min left"
            overlayTimeRow.isVisible = true
        } else {
            overlayTitle.text = if (list == null) item.saved.title else "No guide information"
            overlayTimeRow.isVisible = false
        }
        overlayNextLabel.isVisible = next != null
        overlayNext.isVisible = next != null
        overlayNext.text = next?.let { "${formatClock(it.start)}  ${it.title}" }.orEmpty()
    }

    /** Five channels around the one playing, so you can see what's on either side. */
    private fun renderStrip(center: Int) {
        strip.removeAllViews()
        val count = items.size
        if (count < 2) {
            strip.isVisible = false
            return
        }
        strip.isVisible = true
        val span = minOf(5, count)
        val before = (span - 1) / 2
        val inflater = layoutInflater
        for (k in 0 until span) {
            val idx = ((center - before + k) % count + count) % count
            val p = items[idx]
            val view = inflater.inflate(R.layout.item_strip_card, strip, false)
            val num = view.findViewById<TextView>(R.id.strip_num)
            val name = view.findViewById<TextView>(R.id.strip_name)
            val nowText = view.findViewById<TextView>(R.id.strip_now)
            num.text = p.saved.subtitle?.removePrefix("Ch ").orEmpty()
            name.text = p.saved.title
            nowText.text = Guide.cached(p.streamId)?.let { Guide.current(it) }?.title.orEmpty()
            if (idx == center) {
                view.setBackgroundResource(R.drawable.bg_strip_current)
                val ink = ContextCompat.getColor(this, R.color.ink)
                val inkDim = ContextCompat.getColor(this, R.color.ink_dim)
                name.setTextColor(ink)
                num.setTextColor(inkDim)
                nowText.setTextColor(inkDim)
            }
            if (k == span - 1) {
                (view.layoutParams as? ViewGroup.MarginLayoutParams)?.marginEnd = 0
            }
            strip.addView(view)
        }
    }

    private fun loadGuide(item: PlayItem) {
        epgJob?.cancel()
        epgJob = lifecycleScope.launch {
            delay(300)
            val list = Guide.get(item.streamId)
            if (items.getOrNull(player.currentMediaItemIndex) !== item) return@launch
            if (overlay.isVisible) renderGuide(item, list)
            // Neighbours for the strip, a few at a time.
            val center = player.currentMediaItemIndex
            val count = items.size
            for (d in listOf(1, -1, 2, -2)) {
                if (count < 2) break
                val idx = ((center + d) % count + count) % count
                Guide.get(items[idx].streamId)
            }
            if (overlay.isVisible && items.getOrNull(player.currentMediaItemIndex) === item) renderStrip(center)
        }
    }

    private fun zap(delta: Int) {
        val count = player.mediaItemCount
        if (count <= 1) {
            showOverlay()
            return
        }
        val target = ((player.currentMediaItemIndex + delta) % count + count) % count
        errorView.isVisible = false
        player.seekTo(target, C.TIME_UNSET)
        player.prepare()
        player.playWhenReady = true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isLive && ::player.isInitialized) {
            val down = event.action == KeyEvent.ACTION_DOWN
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                    if (down) zap(1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    if (down) zap(-1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_MENU -> {
                    if (down && event.repeatCount == 0) toggleOverlay()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (down) player.playWhenReady = !player.playWhenReady
                    return true
                }
            }
        }
        // For movies and episodes, let the player controls handle the D-pad and media keys.
        if (!isLive && ::playerView.isInitialized && event.keyCode != KeyEvent.KEYCODE_BACK &&
            playerView.dispatchKeyEvent(event)
        ) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun saveProgress() {
        if (isLive || !::player.isInitialized) return
        val item = items.getOrNull(player.currentMediaItemIndex) ?: return
        val duration = player.duration
        if (duration == C.TIME_UNSET || duration <= 0) return
        Prefs.saveProgress(item.saved, player.currentPosition, duration)
    }

    override fun onStart() {
        super.onStart()
        if (!::player.isInitialized) return
        if (player.playbackState == Player.STATE_IDLE) {
            if (isLive) player.seekToDefaultPosition()
            player.prepare()
        }
        player.playWhenReady = true
    }

    override fun onStop() {
        super.onStop()
        if (!::player.isInitialized) return
        saveProgress()
        player.playWhenReady = false
        // Free the stream so the provider's connection limit isn't held while the app is in the background.
        if (isLive) player.stop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (::player.isInitialized) {
            saveProgress()
            player.release()
        }
        super.onDestroy()
    }
}
