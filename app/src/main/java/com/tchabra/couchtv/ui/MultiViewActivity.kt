package com.tchabra.couchtv.ui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Arrange
import com.tchabra.couchtv.data.Guide
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.LiveChannel
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Section
import com.tchabra.couchtv.data.Xtream
import com.tchabra.couchtv.util.dp
import com.tchabra.couchtv.util.formatClock
import com.tchabra.couchtv.util.friendlyError
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray

/**
 * Up to four live channels at once. The remote moves a white ring between screens and the
 * sound follows it; OK fills the TV with one screen, Menu (☰) changes, swaps or removes it.
 */
class MultiViewActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_CHANNELS = "channels"
        private const val EXTRA_PICK = "pick"
        const val MAX_SCREENS = 4
        private const val ADD = -1
        private const val CLOSED = -2

        /** Starts Multiview with these channels; [pickNext] opens the channel picker for the next screen. */
        fun open(ctx: Context, channels: List<SavedItem>, pickNext: Boolean) {
            val arr = JSONArray()
            channels.filter { it.kind == Kind.LIVE }.take(MAX_SCREENS).forEach { arr.put(it.toJson()) }
            ctx.startActivity(
                Intent(ctx, MultiViewActivity::class.java)
                    .putExtra(EXTRA_CHANNELS, arr.toString())
                    .putExtra(EXTRA_PICK, pickNext)
            )
        }
    }

    private enum class Mode { GRID, MAIN }

    private data class Box(val x: Int, val y: Int, val w: Int, val h: Int) {
        val cx: Int get() = x + w / 2
        val cy: Int get() = y + h / 2
    }

    private inner class Tile(var channel: SavedItem) {
        val view: View = layoutInflater.inflate(R.layout.item_mv_tile, tilesBox, false)
        val playerView: PlayerView = view.findViewById(R.id.tile_player)
        val labelBg: View = view.findViewById(R.id.tile_label_bg)
        val label: View = view.findViewById(R.id.tile_label)
        val channelText: TextView = view.findViewById(R.id.tile_channel)
        val titleText: TextView = view.findViewById(R.id.tile_title)
        val message: TextView = view.findViewById(R.id.tile_message)
        val sound: ImageView = view.findViewById(R.id.tile_sound)
        val ring: View = view.findViewById(R.id.tile_ring)
        val player: ExoPlayer = Streams.tilePlayer(this@MultiViewActivity)
        var item: PlayItem? = null
        var triedFallback = false
        var failed = false
        var guideJob: Job? = null

        init {
            playerView.player = player
            player.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    onTileError(this@Tile, error)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) {
                        failed = false
                        message.isVisible = false
                    }
                }
            })
        }
    }

    private data class Group(val id: String, val name: String)

    private lateinit var tilesBox: FrameLayout
    private lateinit var info: View
    private lateinit var infoChannel: TextView
    private lateinit var infoTitle: TextView
    private lateinit var infoTime: View
    private lateinit var infoStart: TextView
    private lateinit var infoEnd: TextView
    private lateinit var infoProgress: ProgressBar
    private lateinit var hint: TextView
    private lateinit var menu: View
    private lateinit var menuTitle: TextView
    private lateinit var menuItems: LinearLayout
    private lateinit var picker: View
    private lateinit var pickTitle: TextView
    private lateinit var pickSub: TextView
    private lateinit var pickStatus: TextView
    private lateinit var pickGroups: RecyclerView
    private lateinit var pickChannels: RecyclerView

    private val tiles = ArrayList<Tile>()
    private var addView: View? = null
    private var mode = Mode.GRID
    private var mainIndex = 0
    private var selTile = 0
    private var audioTile = 0
    private var fullTile = -1
    private var pickTarget = CLOSED

    private var section: Section<LiveChannel>? = null
    private var groups: List<Group> = emptyList()
    private var groupIndex = 0
    private var rows: List<Pair<SavedItem, String?>> = emptyList()
    private var groupJob: Job? = null
    private val groupAdapter = PillAdapter()
    private val rowAdapter = PickAdapter()

    private val handler = Handler(Looper.getMainLooper())
    private val hideChrome = Runnable { setChrome(false) }
    private val tick = object : Runnable {
        override fun run() {
            tiles.forEach { refreshGuide(it) }
            handler.postDelayed(this, 60_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        if (Prefs.account == null) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_multiview)
        tilesBox = findViewById(R.id.mv_tiles)
        info = findViewById(R.id.mv_info)
        infoChannel = findViewById(R.id.mv_info_channel)
        infoTitle = findViewById(R.id.mv_info_title)
        infoTime = findViewById(R.id.mv_info_time)
        infoStart = findViewById(R.id.mv_info_start)
        infoEnd = findViewById(R.id.mv_info_end)
        infoProgress = findViewById(R.id.mv_info_progress)
        hint = findViewById(R.id.mv_hint)
        menu = findViewById(R.id.mv_menu)
        menuTitle = findViewById(R.id.mv_menu_title)
        menuItems = findViewById(R.id.mv_menu_items)
        picker = findViewById(R.id.mv_picker)
        pickTitle = findViewById(R.id.pick_title)
        pickSub = findViewById(R.id.pick_sub)
        pickStatus = findViewById(R.id.pick_status)
        pickGroups = findViewById(R.id.pick_groups)
        pickChannels = findViewById(R.id.pick_channels)

        pickGroups.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        pickGroups.adapter = groupAdapter
        pickGroups.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            if (new == null || new.parent !== pickGroups || old?.parent === pickGroups) return@addOnGlobalFocusChangeListener
            groupJob?.cancel()
            if (pickGroups.getChildAdapterPosition(new) != groupIndex) {
                pickGroups.findViewHolderForAdapterPosition(groupIndex)?.itemView?.requestFocus()
            }
        }
        pickGroups.itemAnimator = null
        pickChannels.layoutManager = LinearLayoutManager(this)
        pickChannels.adapter = rowAdapter
        pickChannels.itemAnimator = null

        val start = intent.getStringExtra(EXTRA_CHANNELS)?.let { raw ->
            try {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { o -> SavedItem.fromJson(o) } }
            } catch (e: Exception) {
                emptyList()
            }
        }.orEmpty()
        start.take(MAX_SCREENS).forEach { addTile(it) }
        selTile = if (tiles.isEmpty()) ADD else 0
        audioTile = 0

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = onBackKey()
        })

        tilesBox.doOnLayout {
            applyLayout()
            if (intent.getBooleanExtra(EXTRA_PICK, false) || tiles.isEmpty()) openPicker(ADD)
        }
        tilesBox.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) tilesBox.post { applyLayout() }
        }
        setChrome(true)
        refreshLimits()
    }

    override fun onStart() {
        super.onStart()
        tiles.forEach { t ->
            if (t.player.playbackState == Player.STATE_IDLE && t.item != null) {
                t.player.seekToDefaultPosition()
                t.player.prepare()
            }
            t.player.playWhenReady = true
        }
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 60_000)
    }

    override fun onStop() {
        super.onStop()
        // Give the streams back so the provider's connection limit isn't held while the app is away.
        tiles.forEach {
            it.player.playWhenReady = false
            it.player.stop()
        }
        handler.removeCallbacks(tick)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        tiles.forEach { it.player.release() }
        tiles.clear()
        super.onDestroy()
    }

    /** Asks the provider how many streams this plan allows, for the picker's note. */
    private fun refreshLimits() {
        val acc = Prefs.account ?: return
        lifecycleScope.launch {
            try {
                Prefs.rememberLimits(Xtream.login(acc))
                if (pickTarget != CLOSED) pickSub.text = connectionNote(pickTarget)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Not knowing the limit is fine; the note just says less.
            }
        }
    }

    // ---- screens ----

    private fun addTile(channel: SavedItem): Tile {
        val t = Tile(channel)
        tiles.add(t)
        tilesBox.addView(t.view)
        startTile(t)
        return t
    }

    private fun startTile(t: Tile) {
        val p = Playback.liveItems(listOf(t.channel)).firstOrNull() ?: return
        t.item = p
        t.triedFallback = false
        t.failed = false
        t.message.isVisible = false
        t.player.setMediaItem(Streams.mediaItem(p, fallback = false))
        t.player.prepare()
        t.player.playWhenReady = true
        Prefs.addRecentChannel(t.channel)
        renderLabel(t)
        refreshGuide(t)
    }

    private fun onTileError(t: Tile, error: PlaybackException) {
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            t.player.seekToDefaultPosition()
            t.player.prepare()
            return
        }
        val p = t.item
        if (p?.altUrl != null && !t.triedFallback) {
            // HLS didn't work for this channel; try MPEG-TS (or the other way round).
            t.triedFallback = true
            t.player.setMediaItem(Streams.mediaItem(p, fallback = true))
            t.player.prepare()
            t.player.playWhenReady = true
            return
        }
        t.failed = true
        val screen = tiles.indexOf(t) + 1
        val limit = Prefs.maxConnections
        val status = Streams.httpStatus(error)
        val refused = status != null && (status in setOf(401, 403, 458, 509) || (limit in 1 until tiles.size))
        val text = when {
            refused && limit > 0 ->
                "The provider refused screen $screen. Your plan allows $limit stream${if (limit == 1) "" else "s"} at once."
            refused -> "The provider refused screen $screen. Your plan may not allow another stream at the same time."
            Streams.isDecoderProblem(error) -> "This TV can't play another stream at the same time. Try fewer screens."
            else -> Streams.describe(error)
        }
        t.message.text = "$text\n\nOK to try again · ☰ for options"
        t.message.isVisible = true
    }

    private fun removeTile(index: Int) {
        val t = tiles.getOrNull(index) ?: return
        t.guideJob?.cancel()
        t.player.release()
        tilesBox.removeView(t.view)
        tiles.removeAt(index)
        if (tiles.isEmpty()) {
            finish()
            return
        }
        fun shift(i: Int): Int = when {
            i == index -> 0
            i > index -> i - 1
            else -> i
        }
        mainIndex = shift(mainIndex).coerceIn(0, tiles.size - 1)
        audioTile = shift(audioTile).coerceIn(0, tiles.size - 1)
        selTile = index.coerceAtMost(tiles.size - 1)
        if (fullTile >= 0) fullTile = -1
        applyLayout()
    }

    // ---- layout ----

    private fun effectiveMode(): Mode = if (tiles.size <= 1) Mode.MAIN else mode

    private fun boxes(): List<Pair<Int, Box>> {
        val w = tilesBox.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val h = tilesBox.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val g = dp(4)
        val out = ArrayList<Pair<Int, Box>>()
        val slots = ArrayList<Int>(tiles.indices.toList())
        if (tiles.size < MAX_SCREENS) slots.add(ADD)

        if (pickTarget != CLOSED) {
            // Picker open: every screen small, in the space left of the panel.
            val left = dp(40)
            val area = w - dp(384) - dp(80)
            val tw = (area - g) / 2
            val th = tw * 9 / 16
            val top = (h - (th * 2 + g)) / 2
            slots.forEachIndexed { i, id -> out += id to Box(left + (i % 2) * (tw + g), top + (i / 2) * (th + g), tw, th) }
            return out
        }
        if (fullTile in tiles.indices) {
            out += fullTile to Box(0, 0, w, h)
            return out
        }
        if (effectiveMode() == Mode.GRID) {
            val tw = (w - g) / 2
            val th = (h - g) / 2
            slots.forEachIndexed { i, id -> out += id to Box((i % 2) * (tw + g), (i / 2) * (th + g), tw, th) }
        } else {
            val mw = w * 714 / 960
            val mh = mw * 9 / 16
            val sx = mw + g
            val sw = w - sx
            val sh = sw * 9 / 16
            val main = mainIndex.coerceIn(0, (tiles.size - 1).coerceAtLeast(0))
            if (tiles.isNotEmpty()) out += main to Box(0, 0, mw, mh)
            slots.filter { it != main || tiles.isEmpty() }.forEachIndexed { i, id -> out += id to Box(sx, i * (sh + g), sw, sh) }
        }
        return out
    }

    private fun place(view: View, b: Box) {
        val lp = (view.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(b.w, b.h)
        lp.width = b.w
        lp.height = b.h
        lp.leftMargin = b.x
        lp.topMargin = b.y
        lp.gravity = Gravity.TOP or Gravity.START
        view.layoutParams = lp
    }

    private fun applyLayout() {
        if (!::tilesBox.isInitialized) return
        val bs = boxes()
        tiles.forEachIndexed { i, t ->
            val b = bs.firstOrNull { it.first == i }?.second
            if (b == null) {
                t.view.isInvisible = true
            } else {
                t.view.isInvisible = false
                place(t.view, b)
                val small = b.w < dp(300)
                t.channelText.textSize = if (small) 11f else 12f
                t.titleText.textSize = if (small) 13f else 15f
                t.labelBg.layoutParams = t.labelBg.layoutParams.apply { height = dp(if (small) 50 else 70) }
                (t.label.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
                    it.bottomMargin = dp(if (small) 8 else 12)
                    t.label.layoutParams = it
                }
                t.message.textSize = if (small) 12f else 14f
            }
        }

        val addBox = bs.firstOrNull { it.first == ADD }?.second
        if (addBox != null) {
            val v = addView ?: layoutInflater.inflate(R.layout.item_mv_add, tilesBox, false).also {
                addView = it
                tilesBox.addView(it)
            }
            if (v.parent == null) tilesBox.addView(v)
            place(v, addBox)
            v.findViewById<TextView>(R.id.add_label).text = "Screen ${tiles.size + 1}"
        } else {
            addView?.let { tilesBox.removeView(it) }
            if (selTile == ADD) selTile = (tiles.size - 1).coerceAtLeast(0)
        }

        // The main screen's details sit under it in the "main + 3" layout.
        val showInfo = pickTarget == CLOSED && fullTile < 0 && effectiveMode() == Mode.MAIN && tiles.isNotEmpty()
        info.isVisible = showInfo
        if (showInfo) {
            val mainBox = bs.firstOrNull { it.first == mainIndex.coerceIn(0, tiles.size - 1) }?.second
            (info.layoutParams as? FrameLayout.LayoutParams)?.let {
                it.gravity = Gravity.TOP or Gravity.START
                it.topMargin = (mainBox?.let { m -> m.y + m.h } ?: 0) + dp(18)
                info.layoutParams = it
            }
        }
        renderSelection()
        renderHint()
    }

    private fun renderSelection() {
        val ink = ContextCompat.getColor(this, R.color.ink)
        val white = ContextCompat.getColor(this, R.color.white)
        tiles.forEachIndexed { i, t ->
            t.ring.isVisible = fullTile < 0 && i == selTile && (pickTarget == CLOSED || pickTarget == i)
            val on = i == audioTile && pickTarget == CLOSED || (pickTarget != CLOSED && i == audioTile)
            t.player.volume = if (on) 1f else 0f
            t.sound.setImageResource(if (on) R.drawable.ic_sound_on else R.drawable.ic_sound_off)
            t.sound.setBackgroundResource(if (on) R.drawable.bg_sound_on else R.drawable.bg_sound_off)
            t.sound.imageTintList = ColorStateList.valueOf(if (on) ink else white)
            t.sound.isVisible = fullTile < 0 && tiles.size > 1
        }
        addView?.findViewById<View>(R.id.add_ring)?.isVisible =
            fullTile < 0 && (selTile == ADD && pickTarget == CLOSED || pickTarget == ADD)
        renderInfo()
    }

    private fun renderHint() {
        val text = when {
            fullTile >= 0 -> "OK or Back to go back to Multiview · ☰ options"
            tiles.size <= 1 -> "◀ ▶ ▲ ▼ pick a screen · OK on + to add a channel · ☰ options · Back to leave"
            else -> "◀ ▶ ▲ ▼ pick a screen (sound follows) · OK full screen · ☰ options · Back to leave"
        }
        hint.text = text
        (hint.layoutParams as? FrameLayout.LayoutParams)?.let {
            it.gravity = if (effectiveMode() == Mode.MAIN && fullTile < 0) Gravity.BOTTOM or Gravity.END else Gravity.CENTER
            it.rightMargin = if (it.gravity == Gravity.CENTER) 0 else dp(24)
            it.bottomMargin = if (it.gravity == Gravity.CENTER) 0 else dp(22)
            hint.layoutParams = it
        }
    }

    /** Labels and the hint show for a few seconds after each key press, then fade. */
    private fun setChrome(visible: Boolean) {
        val show = visible && pickTarget == CLOSED && !menu.isVisible
        tiles.forEach {
            it.label.isVisible = show || it.failed
            it.labelBg.isVisible = show
        }
        hint.isVisible = show
        handler.removeCallbacks(hideChrome)
        if (show) handler.postDelayed(hideChrome, 5000)
    }

    private fun renderLabel(t: Tile) {
        val num = t.channel.subtitle?.removePrefix("Ch ")
        val now = Guide.cached(t.channel.id.toIntOrNull() ?: 0)?.let { Guide.current(it) }
        if (now != null) {
            t.channelText.text = listOfNotNull(num, t.channel.title).joinToString(" · ")
            t.titleText.text = now.title
        } else {
            t.channelText.text = num?.let { "Ch $it" } ?: "Live"
            t.titleText.text = t.channel.title
        }
    }

    private fun renderInfo() {
        if (!info.isVisible) return
        val t = tiles.getOrNull(mainIndex) ?: return
        val num = t.channel.subtitle?.removePrefix("Ch ")
        infoChannel.text = listOfNotNull("Main screen", num, t.channel.title).joinToString(" · ")
        val now = Guide.cached(t.channel.id.toIntOrNull() ?: 0)?.let { Guide.current(it) }
        if (now != null) {
            infoTitle.text = now.title
            infoStart.text = formatClock(now.start)
            infoEnd.text = formatClock(now.end)
            infoProgress.progress = Guide.progress(now)
            infoTime.isVisible = true
        } else {
            infoTitle.text = t.channel.title
            infoTime.isVisible = false
        }
    }

    private fun refreshGuide(t: Tile) {
        val id = t.channel.id.toIntOrNull() ?: return
        t.guideJob?.cancel()
        t.guideJob = lifecycleScope.launch {
            Guide.get(id)
            if (t.channel.id.toIntOrNull() == id) {
                renderLabel(t)
                renderInfo()
            }
        }
    }

    // ---- the remote ----

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (pickTarget != CLOSED || menu.isVisible) return super.dispatchKeyEvent(event)
        val down = event.action == KeyEvent.ACTION_DOWN
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (down) {
                    if (fullTile < 0) move(event.keyCode)
                    setChrome(true)
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (down && event.repeatCount == 0) onOk()
                return true
            }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> {
                if (down && event.repeatCount == 0) openMenu()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (down) tiles.getOrNull(audioTile)?.player?.let { it.playWhenReady = !it.playWhenReady }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun move(keyCode: Int) {
        val bs = boxes()
        val cur = bs.firstOrNull { it.first == selTile }?.second ?: bs.firstOrNull()?.second ?: return
        var best: Int? = null
        var bestScore = Long.MAX_VALUE
        for ((id, b) in bs) {
            if (id == selTile) continue
            val dx = b.cx - cur.cx
            val dy = b.cy - cur.cy
            val (along, across) = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> dx to dy
                KeyEvent.KEYCODE_DPAD_LEFT -> -dx to dy
                KeyEvent.KEYCODE_DPAD_DOWN -> dy to dx
                else -> -dy to dx
            }
            if (along <= dp(8)) continue
            val score = along.toLong() + 2L * kotlin.math.abs(across)
            if (score < bestScore) {
                bestScore = score
                best = id
            }
        }
        val target = best ?: return
        selTile = target
        if (target >= 0) audioTile = target
        renderSelection()
    }

    private fun onOk() {
        if (fullTile >= 0) {
            fullTile = -1
            applyLayout()
            setChrome(true)
            return
        }
        if (selTile == ADD) {
            openPicker(ADD)
            return
        }
        val t = tiles.getOrNull(selTile) ?: return
        if (t.failed) {
            startTile(t)
            return
        }
        fullTile = selTile
        audioTile = selTile
        applyLayout()
        setChrome(true)
    }

    private fun onBackKey() {
        when {
            pickTarget != CLOSED -> {
                closePicker()
                if (tiles.isEmpty()) finish()
            }
            menu.isVisible -> closeMenu()
            fullTile >= 0 -> {
                fullTile = -1
                applyLayout()
                setChrome(true)
            }
            else -> finish()
        }
    }

    // ---- options menu ----

    private fun openMenu() {
        val target = if (fullTile >= 0) fullTile else selTile
        menuItems.removeAllViews()
        val options = ArrayList<Pair<String, () -> Unit>>()
        val t = tiles.getOrNull(target)
        if (t == null) {
            menuTitle.text = "Multiview"
            options += "Add a channel" to { openPicker(ADD) }
        } else {
            menuTitle.text = "Screen ${target + 1} · ${t.channel.title}"
            if (fullTile < 0 && effectiveMode() == Mode.MAIN && target != mainIndex && tiles.size > 1) {
                options += "Make main screen" to {
                    mainIndex = target
                    applyLayout()
                }
            }
            if (t.failed) options += "Try again" to { startTile(t) }
            options += "Change channel" to { openPicker(target) }
            if (fullTile < 0) {
                options += "Watch full screen" to {
                    fullTile = target
                    audioTile = target
                    applyLayout()
                }
            } else {
                options += "Back to all screens" to {
                    fullTile = -1
                    applyLayout()
                }
            }
            if (tiles.size < MAX_SCREENS) options += "Add another channel" to { openPicker(ADD) }
            options += "Remove this screen" to { removeTile(target) }
        }
        if (tiles.size >= 2 && fullTile < 0) {
            if (mode == Mode.GRID) {
                options += "Layout: main + small screens" to {
                    mode = Mode.MAIN
                    mainIndex = if (target >= 0) target else mainIndex
                    applyLayout()
                }
            } else {
                options += "Layout: even grid" to {
                    mode = Mode.GRID
                    applyLayout()
                }
            }
        }
        options += "Leave Multiview" to { finish() }

        options.forEach { (label, action) ->
            val row = layoutInflater.inflate(R.layout.item_menu_row, menuItems, false) as TextView
            row.text = label
            row.setOnClickListener {
                closeMenu()
                action()
                setChrome(true)
            }
            menuItems.addView(row)
        }

        // Float the menu over the screen it's for.
        val box = boxes().firstOrNull { it.first == target }?.second
        val w = dp(250)
        menu.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val h = menu.measuredHeight
        val sw = tilesBox.width
        val sh = tilesBox.height
        val cx = box?.cx ?: sw / 2
        val cy = box?.cy ?: sh / 2
        (menu.layoutParams as? FrameLayout.LayoutParams)?.let {
            it.gravity = Gravity.TOP or Gravity.START
            it.leftMargin = (cx - w / 2).coerceIn(dp(16), (sw - w - dp(16)).coerceAtLeast(dp(16)))
            it.topMargin = (cy - h / 2).coerceIn(dp(16), (sh - h - dp(16)).coerceAtLeast(dp(16)))
            menu.layoutParams = it
        }
        setChrome(false)
        menu.isVisible = true
        menuItems.getChildAt(0)?.requestFocus()
    }

    private fun closeMenu() {
        menu.isVisible = false
        currentFocus?.clearFocus()
    }

    // ---- channel picker ----

    private fun connectionNote(target: Int): String {
        val limit = Prefs.maxConnections
        val inUse = tiles.size + if (target == ADD) 1 else 0
        return when {
            target != ADD -> "Replaces what's on this screen."
            limit <= 0 -> "Each screen is its own stream from your provider."
            inUse > limit -> "Your plan allows $limit stream${if (limit == 1) "" else "s"} at once, so the provider will probably refuse this one."
            else -> "Uses 1 more connection · $inUse of $limit in use"
        }
    }

    private fun openPicker(target: Int) {
        if (target == ADD && tiles.size >= MAX_SCREENS) {
            toast("Multiview shows up to $MAX_SCREENS screens")
            return
        }
        closeMenu()
        pickTarget = target
        if (target == ADD) selTile = ADD else selTile = target
        pickTitle.text = if (target == ADD) "Add to screen ${tiles.size + 1}" else "Change screen ${target + 1}"
        pickSub.text = connectionNote(target)
        picker.isVisible = true
        setChrome(false)
        applyLayout()
        val s = section
        if (s != null) {
            showPickerGroups(focus = true)
            return
        }
        pickStatus.isVisible = true
        pickStatus.text = "Loading channels…"
        lifecycleScope.launch {
            try {
                section = Library.live(this@MultiViewActivity)
                pickStatus.isVisible = false
                showPickerGroups(focus = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pickStatus.text = friendlyError(e)
            }
        }
    }

    private fun closePicker() {
        pickTarget = CLOSED
        picker.isVisible = false
        currentFocus?.clearFocus()
        if (selTile == ADD && tiles.isNotEmpty() && tiles.size >= MAX_SCREENS) selTile = 0
        applyLayout()
        setChrome(true)
    }

    private fun showPickerGroups(focus: Boolean) {
        val s = section ?: return
        val list = ArrayList<Group>()
        if (Prefs.favoritesOf(Kind.LIVE).isNotEmpty()) list += Group("fav", "Favorites")
        if (Prefs.recentChannels().isNotEmpty()) list += Group("recent", "Recent")
        list += Group(Section.ALL, "All channels")
        Arrange.categories(Kind.LIVE, s).forEach { list += Group(it.id, it.name) }
        groups = list
        groupIndex = 0
        groupAdapter.notifyDataSetChanged()
        pickGroups.scrollToPosition(0)
        showGroup(0)
        if (focus) pickChannels.post { if (rows.isNotEmpty()) pickChannels.focusRow(0) else pickGroups.focusRow(0) }
    }

    private fun showGroup(index: Int) {
        val s = section ?: return
        val g = groups.getOrNull(index) ?: return
        val previous = groupIndex
        groupIndex = index
        groupAdapter.notifyItemChanged(previous)
        groupAdapter.notifyItemChanged(index)
        rows = when (g.id) {
            "fav" -> Prefs.favoritesOf(Kind.LIVE).map { it to it.subtitle?.removePrefix("Ch ") }
            "recent" -> Prefs.recentChannels().map { it to it.subtitle?.removePrefix("Ch ") }
            else -> Arrange.channels(s, g.id).map { c -> SavedItem.of(c) to (if (c.num > 0) c.num.toString() else null) }
        }
        rowAdapter.notifyDataSetChanged()
        pickChannels.scrollToPosition(0)
    }

    private fun pick(channel: SavedItem) {
        val existing = tiles.indexOfFirst { it.channel.key == channel.key }
        val target = pickTarget
        if (existing >= 0 && existing != target) {
            toast("${channel.title} is already on screen ${existing + 1}")
            selTile = existing
            audioTile = existing
            closePicker()
            return
        }
        if (target == ADD) {
            addTile(channel)
            selTile = tiles.size - 1
            audioTile = selTile
        } else {
            val t = tiles.getOrNull(target)
            if (t != null && existing != target) {
                t.channel = channel
                startTile(t)
            }
            if (t != null) {
                selTile = target
                audioTile = target
            }
        }
        closePicker()
    }

    private inner class PillAdapter : RecyclerView.Adapter<PillAdapter.Holder>() {
        inner class Holder(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun getItemCount(): Int = groups.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_pill, parent, false) as TextView
            // Categories: the chosen one is frosted, the one the remote is on is white.
            view.setBackgroundResource(R.drawable.bg_pill_cat)
            view.setTextColor(ContextCompat.getColorStateList(parent.context, R.color.cat_pill_text))
            val h = Holder(view)
            view.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p == RecyclerView.NO_POSITION) return@setOnClickListener
                if (p != groupIndex) showGroup(p)
                if (rows.isNotEmpty()) pickChannels.focusRow(0)
            }
            view.setOnFocusChangeListener { _, hasFocus ->
                val p = h.bindingAdapterPosition
                if (!hasFocus || p == RecyclerView.NO_POSITION || p == groupIndex) return@setOnFocusChangeListener
                groupJob?.cancel()
                groupJob = lifecycleScope.launch {
                    delay(220)
                    showGroup(p)
                }
            }
            return h
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.text.text = groups[position].name
            holder.text.isSelected = position == groupIndex
        }
    }

    private inner class PickAdapter : RecyclerView.Adapter<PickAdapter.Holder>() {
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

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_channel_row, parent, false)
            val h = Holder(view)
            view.setOnClickListener {
                val p = h.bindingAdapterPosition
                rows.getOrNull(p)?.let { pick(it.first) }
            }
            view.setOnKeyListener { _, keyCode, event ->
                // Left and right stay in the list; the panel is the only thing on screen to move to.
                (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) &&
                    event.action == KeyEvent.ACTION_DOWN
            }
            return h
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val (item, num) = rows[position]
            h.num.text = num.orEmpty()
            h.name.text = item.title
            h.star.isVisible = false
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
            val onScreen = tiles.indexOfFirst { it.channel.key == item.key }
            val id = item.id.toIntOrNull() ?: 0
            val list = Guide.cached(id)
            val current = list?.let { Guide.current(it) }
            h.now.text = when {
                onScreen >= 0 -> "On screen ${onScreen + 1}"
                current != null -> current.title
                else -> ""
            }
            h.now.isVisible = h.now.text.isNotEmpty()
            h.progress.isInvisible = current == null
            if (current != null) h.progress.progress = Guide.progress(current)
            h.guideJob?.cancel()
            if (list == null && id > 0) {
                h.guideJob = lifecycleScope.launch {
                    delay(300)
                    Guide.get(id)
                    val p = h.bindingAdapterPosition
                    if (p != RecyclerView.NO_POSITION && rows.getOrNull(p)?.first?.key == item.key) notifyItemChanged(p)
                }
            }
        }

        override fun onViewRecycled(holder: Holder) {
            holder.guideJob?.cancel()
        }
    }
}
