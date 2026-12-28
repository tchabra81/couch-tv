package com.tchabra.couchtv.ui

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
        if (isLive) warmScores()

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

    private fun describe(error: PlaybackException): String = Streams.describe(error)

    private val reconnects = ArrayDeque<Long>()

    /** The server closed a live stream and it's reconnecting. If that keeps happening, say so instead of looping. */
    private fun onReconnect() {
        val now = SystemClock.elapsedRealtime()
        reconnects.addLast(now)
        while (reconnects.isNotEmpty() && now - reconnects.first() > 20_000) reconnects.removeFirst()
        if (reconnects.size >= 4) {
            reconnects.clear()
            player.pause()
            errorView.text = "This channel keeps dropping. Your provider may be busy, or another device may be using your connection." +
                "\n\n▲ ▼ to try another channel · Back to exit"
            errorView.isVisible = true
            showOverlay()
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
        renderScore(item)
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
        if (isLive && ::panel.isInitialized && panel.isVisible) {
            // The channel list has the remote; keep it open while it's being used.
            handler.removeCallbacks(closePanel)
            handler.postDelayed(closePanel, 20_000)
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
                    if (event.action == KeyEvent.ACTION_UP) openMultiview()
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

    private fun renderScore(item: PlayItem) {
        scoreJob?.cancel()
        val known = Sports.gameOnChannel(item.streamId)
        showScore(known)
        val s = Library.liveSection ?: return
        scoreJob = lifecycleScope.launch {
            val c = withContext(Dispatchers.Default) { s.items.firstOrNull { it.id == item.streamId } } ?: return@launch
            val g = withContext(Dispatchers.Default) { Sports.findGameFor(c, s) } ?: run {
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

    // ---- channel list without leaving the picture ----

    private fun showPanel() {
        overlay.isVisible = false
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
        panel.isVisible = false
        playerView.requestFocus()
    }

    private fun subText(): String {
        val n = panelRows.size
        val count = if (n == 1) "1 channel" else "$n channels"
        return if (panelGroups.size > 1) "$count  ·  ◀ ▶ other lists" else count
    }

    private fun showPanelGroup(index: Int, focusPlaying: Boolean = false) {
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
        val g = panelGroups.getOrNull(panelIndex) ?: return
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
        if (list.size > 1500) {
            val from = (index - 750).coerceAtLeast(0)
            list = list.subList(from, (from + 1500).coerceAtMost(list.size))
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
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        showPanelGroup(panelIndex - 1)
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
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
            val playing = items.getOrNull(player.currentMediaItemIndex)?.saved?.key == item.key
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

        override fun onViewRecycled(holder: Holder) {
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
        val item = items.getOrNull(player.currentMediaItemIndex) ?: return
        val duration = player.duration
        if (duration == C.TIME_UNSET || duration <= 0) return
        Prefs.saveProgress(item.saved, player.currentPosition, duration, final)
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
