package com.tchabra.couchtv.ui

import kotlinx.coroutines.isActive
import android.os.Bundle
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import com.tchabra.couchtv.data.Sports
import com.tchabra.couchtv.data.Section
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Game
import com.tchabra.couchtv.data.LiveChannel
import com.tchabra.couchtv.data.Arrange
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.LinearLayoutManager
import android.view.LayoutInflater
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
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
    private lateinit var scoreView: TextView
    private lateinit var panel: View
    private lateinit var panelGroup: TextView
    private lateinit var panelSub: TextView
    private lateinit var panelList: RecyclerView

    private data class PanelGroup(val id: String, val name: String)

    private var panelGroups: List<PanelGroup> = emptyList()

    // Swap and Game Hop: the channel before this one, and the live games list shown with ☰.
    private var playingSaved: SavedItem? = null
    private var lastChannel: SavedItem? = null
    private var gamesMode = false
    private var liveGames: List<Pair<Game, LiveChannel?>> = emptyList()
    private var panelIndex = 0
    private var panelRows: List<SavedItem> = emptyList()
    private val panelAdapter = PanelAdapter()
    private val closePanel = Runnable { hidePanel() }
    private var scoreJob: Job? = null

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
        scoreView = findViewById(R.id.ov_score)
        panel = findViewById(R.id.ch_panel)
        panelGroup = findViewById(R.id.panel_group)
        panelSub = findViewById(R.id.panel_sub)
        panelList = findViewById(R.id.panel_list)
        panelList.layoutManager = LinearLayoutManager(this)
        panelList.adapter = panelAdapter
        panelList.itemAnimator = null

        val start = PlayQueue.startIndex.coerceIn(0, items.size - 1)
        isLive = items[start].isLive

        val http = Streams.httpFactory()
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
        // A live stream that "ends" (the server closed it) reconnects the same channel instead of moving to the next one.
        if (isLive) player.repeatMode = Player.REPEAT_MODE_ONE
        player.setMediaItems(items.map { mediaItem(it, fallback = false) }, start, startPosition)
        player.prepare()
        player.playWhenReady = true
        if (!isLive && PlayQueue.startPositionMs > 0) toast("Resuming at ${formatDuration(PlayQueue.startPositionMs)}")
        if (isLive) {
            warmScores()
            val tips = Prefs.store.getInt("tip.gamehop", 0)
            if (tips < 3) {
                Prefs.store.edit().putInt("tip.gamehop", tips + 1).apply()
                handler.postDelayed({ toast("Tip: ◀◀ last channel  ·  ▶▶ next live game  ·  ☰ all live games") }, 2500)
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (panel.isVisible) {
                    hidePanel()
                } else if (!isLive && playerView.isControllerFullyVisible) {
                    playerView.hideController()
                } else {
                    finish()
                }
            }
        })
    }

    private fun mediaItem(p: PlayItem, fallback: Boolean): MediaItem = Streams.mediaItem(p, fallback)

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                onReconnect()
                return
            }
            onItemChanged(reason)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) errorView.isVisible = false
            // A movie or the last episode is over: back to where it was opened, rather than a frozen last frame.
            if (playbackState == Player.STATE_ENDED && !isLive) {
                saveProgress()
                val length = player.duration
                if (length > 0 && player.currentPosition < length * 9 / 10) {
                    errorView.text = "Your provider cut this off partway.\n\nOK to try again · Back to exit"
                    errorView.isVisible = true
                } else {
                    finish()
                }
            }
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
        val hint = if (isLive) (if (items.size > 1) "\n\nOK to try again · ▲ ▼ for another channel · Back to exit" else "\n\nOK to try again · Back to exit") else "\n\nOK to try again · Back to exit"
        errorView.text = "Couldn't play $what.\n${describe(error)}$hint"
        errorView.isVisible = true
        if (isLive) showOverlay()
    }

    private fun describe(error: PlaybackException): String = Streams.describe(error)

    private val reconnects = ArrayDeque<Long>()

    /** The server closed a live stream and it's reconnecting. If that keeps happening, say so instead of looping. */
    private fun onReconnect() {
        val now = SystemClock.elapsedRealtime()
        reconnects.addLast(now)
        while (reconnects.isNotEmpty() && now - reconnects.first() > 20_000) reconnects.removeFirst()
        if (reconnects.size >= 4) {
            reconnects.clear()
            // Stopped rather than paused: that lets go of the connection, and the message stays up.
            player.stop()
            errorView.text = "This channel keeps dropping. Your provider may be busy, or another device may be using your connection." +
                "\n\nOK to try again · ▲ ▼ for another channel · Back to exit"
            errorView.isVisible = true
            showOverlay()
        }
    }

    /** OK on "Couldn't play this": the same channel (or the same spot in a movie) once more, in its usual format. */
    private fun retry() {
        val index = player.currentMediaItemIndex
        reconnects.clear()
        errorView.isVisible = false
        if (isLive) {
            val item = items.getOrNull(index) ?: return
            if (triedFallback.remove(index)) player.replaceMediaItem(index, mediaItem(item, fallback = false))
            player.seekTo(index, C.TIME_UNSET)
        } else {
            player.seekTo(player.currentPosition)
        }
        player.prepare()
        player.playWhenReady = true
    }

    private var recentJob: Job? = null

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
            if (playingSaved != null && playingSaved?.key != item.saved.key) lastChannel = playingSaved
            playingSaved = item.saved
            // Channels only passed over on the way to another don't fill up Recent.
            recentJob?.cancel()
            recentJob = lifecycleScope.launch {
                delay(6000)
                Prefs.addRecentChannel(item.saved)
            }
            showOverlay()
            loadGuide(item)
        } else if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            toast("Up next: ${item.saved.title}")
        }
    }

    private fun showOverlay() {
        val index = if (pending >= 0) pending else player.currentMediaItemIndex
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
        if (pending >= 0) showScore(Sports.gameOnChannel(item.streamId)) else renderScore(item)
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
            if (overlay.isVisible && pending < 0) renderGuide(item, list)
            // Neighbours for the strip, a few at a time.
            val center = player.currentMediaItemIndex
            val count = items.size
            for (d in listOf(1, -1, 2, -2)) {
                if (count < 2) break
                val idx = ((center + d) % count + count) % count
                Guide.get(items[idx].streamId)
            }
            if (overlay.isVisible && pending < 0 && items.getOrNull(player.currentMediaItemIndex) === item) renderStrip(center)
        }
    }

    /** The channel ▲ ▼ has moved to but not opened yet, or -1. */
    private var pending = -1

    private val openPending = Runnable {
        val target = pending
        pending = -1
        if (target !in items.indices) return@Runnable
        if (target == player.currentMediaItemIndex && !errorView.isVisible && player.playbackState != Player.STATE_IDLE) return@Runnable
        errorView.isVisible = false
        player.seekTo(target, C.TIME_UNSET)
        player.prepare()
        player.playWhenReady = true
    }

    /** Opens the channel ▲ ▼ stopped on without waiting. */
    private fun openNow() {
        if (pending < 0) return
        handler.removeCallbacks(openPending)
        openPending.run()
    }

    private fun dropPending() {
        handler.removeCallbacks(openPending)
        pending = -1
    }

    /** Moves the info bar at once, and opens the channel when the remote pauses: holding ▲ ▼ doesn't open every one it passes. */
    private fun zap(delta: Int) {
        val count = player.mediaItemCount
        if (count <= 1) {
            if (errorView.isVisible) retry() else showOverlay()
            return
        }
        val from = if (pending >= 0) pending else player.currentMediaItemIndex
        pending = ((from + delta) % count + count) % count
        scoreJob?.cancel()
        showOverlay()
        handler.removeCallbacks(openPending)
        handler.postDelayed(openPending, 260)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::player.isInitialized && ::errorView.isInitialized && errorView.isVisible && !panel.isVisible &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                dropPending()
                retry()
            }
            return true
        }
        // ⏪ and ⏩ work everywhere while watching live, the live games list included.
        if (isLive && ::player.isInitialized && (event.keyCode == KeyEvent.KEYCODE_MEDIA_REWIND || event.keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS ||
                event.keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || event.keyCode == KeyEvent.KEYCODE_MEDIA_NEXT)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (panel.isVisible) hidePanel()
                if (event.keyCode == KeyEvent.KEYCODE_MEDIA_REWIND || event.keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) swapBack() else nextGame()
            }
            return true
        }
        if (isLive && ::panel.isInitialized && panel.isVisible) {
            // The channel list has the remote; keep it open while it's being used.
            handler.removeCallbacks(closePanel)
            handler.postDelayed(closePanel, 20_000)
            // An empty list has no row to take ◀ ▶.
            if (!gamesMode && panelRows.isEmpty() && (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                if (event.action == KeyEvent.ACTION_DOWN) showPanelGroup(panelIndex + if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1)
                return true
            }
            return super.dispatchKeyEvent(event)
        }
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
                KeyEvent.KEYCODE_MENU -> {
                    if (event.action == KeyEvent.ACTION_UP) showGames()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    if (down && event.repeatCount == 0) swapBack()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    if (down && event.repeatCount == 0) nextGame()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (down && event.repeatCount == 0) showPanel()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_INFO -> {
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

    // ---- the live score ----

    /** Gets today's scores in the background so the info bar can show one for a game channel. */
    private fun warmScores() {
        val leagues = Prefs.leagues() + Prefs.myTeams().map { it.first.substringBefore(':') }
        if (leagues.isEmpty()) return
        lifecycleScope.launch {
            try {
                Sports.games(leagues)
                items.getOrNull(player.currentMediaItemIndex)?.let { if (overlay.isVisible) renderScore(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // No scores; the info bar just won't show one.
            }
        }
    }

    /** One look for the game at a time, so flipping channels doesn't pile them up behind the picture. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val matching = Dispatchers.Default.limitedParallelism(1)

    private fun renderScore(item: PlayItem) {
        scoreJob?.cancel()
        val known = Sports.gameOnChannel(item.streamId)
        showScore(known)
        val s = Library.liveSection ?: return
        scoreJob = lifecycleScope.launch {
            val c = withContext(Dispatchers.Default) { s.items.firstOrNull { it.id == item.streamId } } ?: return@launch
            val g = withContext(matching) { Sports.findGameFor(c, s) { isActive } } ?: run {
                showScore(null)
                return@launch
            }
            showScore(g)
            // Freshen the score if it's a while since the last update.
            val fresh = try {
                Sports.scoreboard(g.league).firstOrNull { it.id == g.id }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (items.getOrNull(player.currentMediaItemIndex) === item) showScore(fresh ?: g)
        }
    }

    private fun showScore(g: Game?) {
        if (g == null || !g.isLive) {
            scoreView.isVisible = false
            return
        }
        scoreView.text = "${Sports.scoreLine(g)}  ·  ${g.detail}"
        scoreView.isVisible = true
    }

    // ---- Swap and Game Hop ----

    /** Tunes a channel, adding it to the up/down list next to the current one if it isn't there. */
    private fun tuneTo(s: SavedItem) {
        dropPending()
        val at = items.indexOfFirst { it.saved.key == s.key }
        val index = if (at >= 0) at else {
            val p = Playback.liveItems(listOf(s)).firstOrNull() ?: return
            val insertAt = (player.currentMediaItemIndex + 1).coerceIn(0, items.size)
            items = items.toMutableList().apply { add(insertAt, p) }
            triedFallback.clear()
            player.addMediaItem(insertAt, mediaItem(p, fallback = false))
            insertAt
        }
        if (index == player.currentMediaItemIndex) {
            showOverlay()
            return
        }
        errorView.isVisible = false
        player.seekTo(index, C.TIME_UNSET)
        player.prepare()
        player.playWhenReady = true
    }

    private fun swapBack() {
        val back = lastChannel
        if (back == null) {
            toast("No last channel yet")
            return
        }
        toast("⇄ ${back.title}")
        tuneTo(back)
    }

    private var liveGamesAt = 0L
    private var liveGamesCache: List<Pair<Game, LiveChannel?>> = emptyList()

    /** Live games right now, best first, each with the channel most likely showing it. Matching every channel is slow on the TV, so it runs off the main thread and is kept for 30 seconds. */
    private suspend fun computeLiveGames(fresh: Boolean = false): List<Pair<Game, LiveChannel?>> {
        val now = SystemClock.elapsedRealtime()
        if (!fresh && now - liveGamesAt < 30_000 && liveGamesCache.isNotEmpty()) return liveGamesCache
        val s = Library.liveSection
        val list = withContext(Dispatchers.Default) {
            Sports.order(Sports.cachedGames().filter { it.isLive })
                .map { g -> g to s?.let { sec -> Sports.channelsFor(g, sec).firstOrNull { Arrange.isChannelShown(it.channel) }?.channel } }
                .sortedWith(compareBy<Pair<Game, LiveChannel?>> { if (it.second != null) 0 else 1 }.thenBy { if (Sports.isClose(it.first)) 0 else 1 })
        }
        liveGamesCache = list
        liveGamesAt = now
        return list
    }

    private fun currentGameKey(): String? = items.getOrNull(player.currentMediaItemIndex)?.let { Sports.gameOnChannel(it.streamId)?.key }

    /** The one games lookup in flight (☰ or ⏩); a newer press, the channel list or leaving replaces it. */
    private var gamesJob: Job? = null

    private val started get() = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)

    private fun nextGame() {
        gamesJob?.cancel()
        gamesJob = lifecycleScope.launch { nextGameNow() }
    }

    private suspend fun nextGameNow() {
        val list = computeLiveGames().filter { it.second != null }
        if (!started) return
        if (list.isEmpty()) {
            toast("No live games on your channels right now")
            return
        }
        val playing = items.getOrNull(player.currentMediaItemIndex)?.streamId
        val at = list.indexOfFirst { it.first.key == currentGameKey() }
        // The next game, in order, that's on a different channel from this one.
        val pick = (1..list.size).map { list[(at + it + list.size) % list.size] }.firstOrNull { it.second?.id != playing }
        val ch = pick?.second
        if (pick == null || ch == null) {
            toast("This is the only live game on your channels")
            return
        }
        toast("Next game: ${pick.first.away.abbr.ifBlank { pick.first.away.short }} at ${pick.first.home.abbr.ifBlank { pick.first.home.short }}")
        tuneTo(SavedItem.of(ch))
    }

    /** ☰: every live game, with OK to switch. Multiview is offered here on plans with more than one stream. */
    private fun showGames() {
        openNow()
        gamesJob?.cancel()
        gamesJob = lifecycleScope.launch { showGamesNow() }
    }

    private suspend fun showGamesNow() {
        val list = computeLiveGames()
        if (!started) return
        overlay.isVisible = false
        errorView.alpha = 0f
        gamesMode = true
        findViewById<View>(R.id.panel_left).visibility = View.INVISIBLE
        findViewById<View>(R.id.panel_right).visibility = View.INVISIBLE
        panel.isVisible = true
        fillGames(list, currentGameKey())
        if (list.isEmpty()) panelSub.text = "Checking the scores…"
        handler.removeCallbacks(closePanel)
        handler.postDelayed(closePanel, 30_000)
        // Scores may be a little old: freshen them, then redraw.
        try {
            Sports.games(Prefs.leagues() + Prefs.myTeams().map { it.first.substringBefore(':') }, force = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (liveGames.isEmpty()) panelSub.text = "Couldn't get the scores right now"
            return
        }
        if (gamesMode && panel.isVisible) {
            val fresh = computeLiveGames(fresh = true)
            if (!gamesMode || !panel.isVisible) return
            if (fresh.isNotEmpty() && fresh.map { it.first.key } == liveGames.map { it.first.key }) {
                liveGames = fresh
                panelAdapter.notifyItemRangeChanged(0, fresh.size)
            } else {
                // Games started or ended: a new list, with the remote on the game it was on.
                val on = panelList.findFocus()?.let { panelList.findContainingViewHolder(it)?.bindingAdapterPosition }
                fillGames(fresh, on?.let { liveGames.getOrNull(it)?.first?.key } ?: currentGameKey())
            }
        }
    }

    private fun fillGames(list: List<Pair<Game, LiveChannel?>>, focusKey: String?) {
        liveGames = list
        panelGroup.text = if (list.isEmpty()) "Live games" else "Live games · ${list.size}"
        panelSub.text = if (list.isEmpty()) "No games in progress right now" else "OK switch  ·  ◀◀ last channel  ·  ▶▶ next game"
        panelRows = list.mapIndexed { i, (g, _) -> SavedItem(Kind.LIVE, "game:$i", g.key, null) } +
            (if (!Prefs.oneStream) listOf(SavedItem(Kind.LIVE, "multiview", "Open Multiview", null)) else emptyList())
        panelAdapter.notifyDataSetChanged()
        val at = list.indexOfFirst { it.first.key == focusKey }.coerceAtLeast(0)
        panelList.scrollToPosition(at)
        panelList.post { if (panelRows.isNotEmpty()) panelList.focusRow(at) else panelList.requestFocus() }
    }

    private fun pickGame(index: Int) {
        val row = panelRows.getOrNull(index) ?: return
        if (row.id == "multiview") {
            hidePanel()
            openMultiview()
            return
        }
        val ch = liveGames.getOrNull(index)?.second
        if (ch == null) {
            toast("Couldn't find this game in your channels. Try Search.")
            return
        }
        hidePanel()
        tuneTo(SavedItem.of(ch))
    }

    // ---- channel list without leaving the picture ----

    private fun showPanel() {
        openNow()
        gamesJob?.cancel()
        overlay.isVisible = false
        errorView.alpha = 0f
        gamesMode = false
        findViewById<View>(R.id.panel_left).visibility = View.VISIBLE
        findViewById<View>(R.id.panel_right).visibility = View.VISIBLE
        val groups = ArrayList<PanelGroup>()
        groups += PanelGroup("queue", "Now playing list")
        if (Prefs.favoritesOf(Kind.LIVE).isNotEmpty()) groups += PanelGroup("fav", "Favorites")
        if (Prefs.recentChannels().isNotEmpty()) groups += PanelGroup("recent", "Recent")
        val s = Library.liveSection
        if (s != null) {
            groups += PanelGroup(Section.ALL, "All channels")
            Arrange.categories(Kind.LIVE, s).forEach { groups += PanelGroup(it.id, it.name) }
        }
        panelGroups = groups
        panel.isVisible = true
        showPanelGroup(0, focusPlaying = true)
        handler.removeCallbacks(closePanel)
        handler.postDelayed(closePanel, 20_000)
        if (s == null) {
            // Categories arrive once the channel list is loaded.
            lifecycleScope.launch {
                try {
                    val loaded = Library.live(this@PlayerActivity)
                    if (!panel.isVisible) return@launch
                    val more = ArrayList(panelGroups)
                    more += PanelGroup(Section.ALL, "All channels")
                    Arrange.categories(Kind.LIVE, loaded).forEach { more += PanelGroup(it.id, it.name) }
                    panelGroups = more
                    panelSub.text = subText()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Keep the groups we have.
                }
            }
        }
    }

    private fun hidePanel() {
        handler.removeCallbacks(closePanel)
        gamesJob?.cancel()
        gamesMode = false
        panel.isVisible = false
        errorView.alpha = 1f
        playerView.requestFocus()
    }

    private fun subText(): String {
        val n = panelRows.size
        val count = if (n == 1) "1 channel" else "$n channels"
        return if (panelGroups.size > 1) "$count  ·  ◀ ▶ other lists" else count
    }

    private fun showPanelGroup(index: Int, focusPlaying: Boolean = false) {
        if (gamesMode) return
        val count = panelGroups.size
        if (count == 0) return
        panelIndex = ((index % count) + count) % count
        val g = panelGroups[panelIndex]
        panelRows = when (g.id) {
            "queue" -> items.map { it.saved }
            "fav" -> Prefs.favoritesOf(Kind.LIVE)
            "recent" -> Prefs.recentChannels().filter { it.id !in Prefs.hiddenChannelIds() }
            else -> Library.liveSection?.let { s -> Arrange.channels(s, g.id).map { SavedItem.of(it) } }.orEmpty()
        }
        panelGroup.text = g.name
        panelSub.text = subText()
        panelAdapter.notifyDataSetChanged()
        val playingKey = items.getOrNull(player.currentMediaItemIndex)?.saved?.key
        val at = if (focusPlaying) panelRows.indexOfFirst { it.key == playingKey }.coerceAtLeast(0) else 0
        panelList.scrollToPosition(at)
        panelList.post { if (panelRows.isNotEmpty()) panelList.focusRow(at) else panelList.requestFocus() }
    }

    private fun playFromPanel(index: Int) {
        if (gamesMode) return pickGame(index)
        val g = panelGroups.getOrNull(panelIndex) ?: return
        dropPending()
        hidePanel()
        if (g.id == "queue") {
            if (index != player.currentMediaItemIndex) {
                errorView.isVisible = false
                player.seekTo(index, C.TIME_UNSET)
                player.prepare()
                player.playWhenReady = true
            }
            return
        }
        // Switch the player to this list, so Up and Down move through it.
        var list = panelRows
        var start = index
        if (list.size > 300) {
            val from = (index - 150).coerceAtLeast(0)
            list = list.subList(from, (from + 300).coerceAtMost(list.size))
            start = index - from
        }
        val newItems = Playback.liveItems(list)
        if (newItems.isEmpty()) return
        items = newItems
        triedFallback.clear()
        errorView.isVisible = false
        player.setMediaItems(newItems.map { mediaItem(it, fallback = false) }, start.coerceIn(0, newItems.size - 1), C.TIME_UNSET)
        player.prepare()
        player.playWhenReady = true
    }

    private inner class PanelAdapter : RecyclerView.Adapter<PanelAdapter.Holder>() {
        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val num: TextView = view.findViewById(R.id.ch_num)
            val logo: ImageView = view.findViewById(R.id.ch_logo)
            val logoText: TextView = view.findViewById(R.id.ch_logo_text)
            val name: TextView = view.findViewById(R.id.ch_name)
            val now: TextView = view.findViewById(R.id.ch_now)
            val progress: ProgressBar = view.findViewById(R.id.ch_progress)
            val star: View = view.findViewById(R.id.ch_star)
            var guideJob: Job? = null
        }

        override fun getItemCount(): Int = panelRows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_channel_row, parent, false)
            val h = Holder(view)
            view.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) playFromPanel(p)
            }
            view.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) {
                    keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                } else when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> if (gamesMode) {
                        hidePanel()
                        true
                    } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        showPanelGroup(panelIndex - 1)
                        true
                    } else {
                        showPanelGroup(panelIndex + 1)
                        true
                    }
                    else -> false
                }
            }
            return h
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val item = panelRows[position]
            if (gamesMode) return bindGame(h, position, item)
            h.itemView.alpha = 1f
            val playing = items.getOrNull(player.currentMediaItemIndex)?.saved?.key == item.key
            h.num.isVisible = true
            h.num.text = item.subtitle?.removePrefix("Ch ").orEmpty()
            h.name.text = if (playing) "▶  ${item.title}" else item.title
            h.star.isVisible = Prefs.isFavorite(item.key)
            val logo = item.image
            if (logo != null) {
                h.logoText.isVisible = false
                h.logo.load(logo) {
                    listener(onError = { _, _ ->
                        h.logoText.text = initials(item.title)
                        h.logoText.isVisible = true
                    })
                }
            } else {
                h.logo.dispose()
                h.logo.setImageDrawable(null)
                h.logoText.text = initials(item.title)
                h.logoText.isVisible = true
            }
            val id = item.id.toIntOrNull() ?: 0
            val list = Guide.cached(id)
            val current = list?.let { Guide.current(it) }
            h.now.text = current?.title.orEmpty()
            h.now.isVisible = current != null
            h.progress.visibility = if (current != null) View.VISIBLE else View.INVISIBLE
            if (current != null) h.progress.progress = Guide.progress(current)
            h.guideJob?.cancel()
            if (list == null && id > 0) {
                h.guideJob = lifecycleScope.launch {
                    delay(300)
                    Guide.get(id)
                    val p = h.bindingAdapterPosition
                    if (p != RecyclerView.NO_POSITION && panelRows.getOrNull(p)?.key == item.key) notifyItemChanged(p)
                }
            }
        }

        private fun bindGame(h: Holder, position: Int, row: SavedItem) {
            h.guideJob?.cancel()
            // No channel number or guide bar here, so the score gets the whole row.
            h.progress.visibility = View.GONE
            h.num.isVisible = false
            h.star.isVisible = false
            h.logo.dispose()
            h.logo.setImageDrawable(null)
            val pair = liveGames.getOrNull(position)
            if (pair == null) {
                h.logoText.text = "⊞"
                h.logoText.isVisible = true
                h.name.text = row.title
                h.now.text = "Up to four channels at once"
                h.now.isVisible = true
                return
            }
            val (g, ch) = pair
            val watching = g.key == currentGameKey()
            h.logoText.text = g.away.abbr.ifBlank { initials(g.away.short) }
            h.logoText.isVisible = true
            g.away.logo?.let { url ->
                h.logoText.isVisible = false
                h.logo.load(url) { listener(onError = { _, _ -> h.logoText.isVisible = true }) }
            }
            val tag = when { watching -> "  ·  WATCHING"; Sports.isClose(g) -> "  ·  CLOSE"; else -> "" }
            h.name.text = "${g.away.abbr.ifBlank { g.away.short }} ${g.away.score}  –  ${g.home.score} ${g.home.abbr.ifBlank { g.home.short }}$tag"
            h.now.text = "${g.league.short}  ·  ${g.detail}  ·  " + (ch?.let { c -> "▶ ${if (c.num > 0) "${c.num} " else ""}${c.name}" } ?: "Not on your channels")
            h.now.isVisible = true
            h.itemView.alpha = if (ch == null) 0.55f else 1f
        }

        override fun onViewRecycled(holder: Holder) {
            holder.itemView.alpha = 1f
            holder.guideJob?.cancel()
        }
    }

    /** Hands the channel that's playing to Multiview, freeing this stream first. */
    private fun openMultiview() {
        val item = items.getOrNull(player.currentMediaItemIndex) ?: return
        player.stop()
        MultiViewActivity.open(this, listOf(item.saved), pickNext = true)
        finish()
    }

    private fun saveProgress(final: Boolean = false) {
        if (isLive || !::player.isInitialized) return
        val index = player.currentMediaItemIndex
        val item = items.getOrNull(index) ?: return
        val duration = player.duration
        if (duration == C.TIME_UNSET || duration <= 0) return
        // The episode after this one waits in Continue watching on every device once this one is done.
        val next = items.getOrNull(index + 1)?.saved?.takeIf { item.saved.kind == Kind.EPISODE && it.kind == Kind.EPISODE && it.parentId == item.saved.parentId }
        Prefs.saveProgress(item.saved, player.currentPosition, duration, final, next)
    }

    override fun onStart() {
        super.onStart()
        if (!::player.isInitialized) return
        if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
            if (isLive) player.seekToDefaultPosition()
            player.prepare()
        }
        player.playWhenReady = true
        if (!isLive) {
            handler.removeCallbacks(progressSaver)
            handler.postDelayed(progressSaver, 10_000)
        }
    }

    override fun onStop() {
        super.onStop()
        if (!::player.isInitialized) return
        handler.removeCallbacks(progressSaver)
        gamesJob?.cancel()
        // A channel still waiting to open would start playing behind the next screen.
        dropPending()
        saveProgress(final = true)
        player.playWhenReady = false
        // Free the stream (live or not) so the plan's one connection isn't held while the app is in the background.
        // stop() keeps the position, so coming back picks up where it was.
        player.stop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (::player.isInitialized) {
            saveProgress(final = true)
            player.release()
        }
        super.onDestroy()
    }
}
