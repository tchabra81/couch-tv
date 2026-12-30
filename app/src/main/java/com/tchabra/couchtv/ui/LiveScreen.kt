package com.tchabra.couchtv.ui

import com.tchabra.couchtv.util.clipTop
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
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
import com.tchabra.couchtv.data.EpgEntry
import com.tchabra.couchtv.data.Guide
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.LiveChannel
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Section
import com.tchabra.couchtv.util.dp
import com.tchabra.couchtv.util.formatClock
import com.tchabra.couchtv.util.friendlyError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Focus a row of a vertical list once it's laid out. */
fun RecyclerView.focusRow(position: Int) {
    val count = adapter?.itemCount ?: 0
    if (count == 0) {
        requestFocus()
        return
    }
    val p = position.coerceIn(0, count - 1)
    val holder = findViewHolderForAdapterPosition(p)
    if (holder != null) {
        holder.itemView.requestFocus()
    } else {
        scrollToPosition(p)
        post { findViewHolderForAdapterPosition(p)?.itemView?.requestFocus() ?: requestFocus() }
    }
}

/**
 * Live TV. Categories run across the top. Favorites opens as a TV guide under a live preview;
 * every other category is a channel list beside a big live preview.
 */
class LiveScreen(host: MainActivity) : Screen(host) {
    override val root: View = host.layoutInflater.inflate(R.layout.screen_live, host.contentFrame, false)

    private companion object {
        const val FAVORITES = "fav"
        const val RECENT = "recent"
        const val EDIT = "edit"
        const val WINDOW_SECS = 2 * 60 * 60L
        const val PREVIEW_DELAY_MS = 900L
    }

    private data class Group(val id: String, val name: String)

    private data class Row(val item: SavedItem, val num: String?) {
        val streamId: Int = item.id.toIntOrNull() ?: 0
    }

    /** One preview window: the list's big one or the guide's smaller one. */
    private class PreviewViews(
        val box: View,
        val player: PlayerView,
        val logo: ImageView,
        val logoText: TextView,
        val tag: TextView,
        val message: TextView
    ) {
        init {
            box.clipToOutline = true
        }
    }

    private val state = StateView(root)
    private val pills: RecyclerView = root.findViewById(R.id.live_pills)
    private val listMode: View = root.findViewById(R.id.live_list_mode)
    private val guideMode: View = root.findViewById(R.id.live_guide_mode)
    private val channelList: RecyclerView = root.findViewById(R.id.live_channels)
    private val listInfoChannel: TextView = root.findViewById(R.id.list_info_channel)
    private val listInfoTitle: TextView = root.findViewById(R.id.list_info_title)
    private val listInfoTime: View = root.findViewById(R.id.list_info_time)
    private val listInfoStart: TextView = root.findViewById(R.id.list_info_start)
    private val listInfoEnd: TextView = root.findViewById(R.id.list_info_end)
    private val listInfoProgress: ProgressBar = root.findViewById(R.id.list_info_progress)
    private val listInfoNext: TextView = root.findViewById(R.id.list_info_next)
    private val guideInfoChannel: TextView = root.findViewById(R.id.guide_info_channel)
    private val guideInfoTitle: TextView = root.findViewById(R.id.guide_info_title)
    private val guideInfoTime: View = root.findViewById(R.id.guide_info_time)
    private val guideInfoStart: TextView = root.findViewById(R.id.guide_info_start)
    private val guideInfoEnd: TextView = root.findViewById(R.id.guide_info_end)
    private val guideInfoLeft: TextView = root.findViewById(R.id.guide_info_left)
    private val guideInfoProgress: ProgressBar = root.findViewById(R.id.guide_info_progress)
    private val guideInfoDesc: TextView = root.findViewById(R.id.guide_info_desc)
    private val guideRows: RecyclerView = root.findViewById(R.id.guide_rows)
    private val guideTimes: FrameLayout = root.findViewById(R.id.guide_times)
    private val guideLabel: TextView = root.findViewById(R.id.guide_label)
    private val guideNow: View = root.findViewById(R.id.guide_now)
    private val guideNowPill: TextView = root.findViewById(R.id.guide_now_pill)
    private val guideEmpty: View = root.findViewById(R.id.guide_empty)
    private val listPreview = PreviewViews(
        root.findViewById(R.id.list_preview_box), root.findViewById(R.id.list_preview),
        root.findViewById(R.id.list_preview_logo), root.findViewById(R.id.list_preview_logo_text),
        root.findViewById(R.id.list_preview_tag), root.findViewById(R.id.list_preview_msg)
    )
    private val guidePreview = PreviewViews(
        root.findViewById(R.id.guide_preview_box), root.findViewById(R.id.guide_preview),
        root.findViewById(R.id.guide_preview_logo), root.findViewById(R.id.guide_preview_logo_text),
        root.findViewById(R.id.guide_preview_tag), root.findViewById(R.id.guide_preview_msg)
    )

    private var section: Section<LiveChannel>? = null
    private var loading = false
    private var groups: List<Group> = emptyList()
    private var selectedGroup = -1
    private var rows: List<Row> = emptyList()
    private var lastRow = 0
    private var infoRow: Row? = null
    private var groupJob: Job? = null
    private var infoJob: Job? = null

    private var guideList: List<Row> = emptyList()
    private var guideLast = 0
    private var guideProgram = -1
    private var guideFocused: Row? = null
    private var windowStart = 0L
    private var areaPx = 0
    private var tickJob: Job? = null

    private var preview: ExoPlayer? = null
    private var previewRow: Row? = null
    private var previewItem: PlayItem? = null
    private var previewTriedFallback = false
    private var previewJob: Job? = null
    private var shown = false

    private val pillAdapter = PillAdapter()
    private val channelAdapter = ChannelAdapter()
    private val guideAdapter = GuideAdapter()

    private val isGuide: Boolean get() = groups.getOrNull(selectedGroup)?.id == FAVORITES

    init {
        pills.layoutManager = PillLayoutManager(host)
        pills.adapter = pillAdapter
        pills.itemAnimator = null
        channelList.layoutManager = LinearLayoutManager(host)
        channelList.adapter = channelAdapter
        channelList.itemAnimator = null
        channelList.clipTop()
        guideRows.clipTop()
        guideRows.layoutManager = LinearLayoutManager(host)
        guideRows.adapter = guideAdapter
        guideRows.itemAnimator = null
        guideRows.doOnLayout { measureGuide() }
        guideRows.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol) measureGuide() }
        listMode.isInvisible = true
        guideMode.isVisible = false
        clearListInfo()
    }

    // ---- lifecycle ----

    override fun onShown() {
        shown = true
        if (section == null && !loading) {
            load(false)
        } else if (section != null) {
            refreshGroups()
            schedulePreview(currentRow())
        }
        startTicking()
    }

    override fun onResume() {
        if (!host.isCurrent(this)) return
        shown = true
        if (section != null) refreshGroups()
        startTicking()
        // Coming back from the player: give its stream a moment to close before the preview opens one.
        schedulePreview(currentRow(), PREVIEW_DELAY_MS * 2)
    }

    override fun onPause() {
        stopPreview(release = true)
        tickJob?.cancel()
    }

    override fun onHidden() {
        shown = false
        stopPreview(release = true)
        tickJob?.cancel()
    }

    override fun focusContent(): Boolean {
        if (state.isShowingRetry) return state.retry.requestFocus()
        if (section == null || groups.isEmpty()) return false
        return focusBody() || focusPill()
    }

    private fun focusBody(): Boolean {
        if (isGuide) {
            if (guideList.isEmpty()) return false
            guideRows.focusRow(guideLast)
        } else {
            if (rows.isEmpty()) return false
            channelList.focusRow(lastRow)
        }
        return true
    }

    private fun focusPill(): Boolean {
        if (groups.isEmpty()) return false
        pills.focusRow(selectedGroup.coerceAtLeast(0))
        return true
    }

    private fun load(force: Boolean) {
        loading = true
        listMode.isInvisible = true
        guideMode.isVisible = false
        state.loading("Loading channels…")
        host.lifecycleScope.launch {
            try {
                val s = Library.live(host, force)
                section = s
                state.hide()
                if (s.items.isEmpty()) {
                    state.error("No live channels came back from your provider. It may be busy; try again in a minute.") { load(true) }
                    return@launch
                }
                buildGroups(s)
                val start = if (Prefs.favoritesOf(Kind.LIVE).isNotEmpty()) {
                    0
                } else {
                    groups.indexOfFirst { it.id != Section.ALL && it.id != FAVORITES && it.id != RECENT }
                        .takeIf { it >= 0 } ?: 2
                }
                showGroup(start)
                if (host.isCurrent(this@LiveScreen) && !host.tabsHaveFocus() && root.findFocus() == null) focusContent()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.error(friendlyError(e)) { load(true) }
            } finally {
                loading = false
            }
        }
    }

    private var builtVersion = -1

    private fun buildGroups(s: Section<LiveChannel>) {
        val list = ArrayList<Group>()
        list += Group(FAVORITES, "Favorites")
        list += Group(RECENT, "Recent")
        list += Group(Section.ALL, "All channels")
        Arrange.categories(Kind.LIVE, s).forEach { list += Group(it.id, it.name) }
        list += Group(EDIT, "✎  Edit categories")
        groups = list
        builtVersion = Prefs.arrangeVersion
        pillAdapter.notifyDataSetChanged()
    }

    /** After categories or channels were hidden or reordered, rebuild and stay on the same category if it's still shown. */
    private fun rebuildIfArranged(): Boolean {
        val s = section ?: return false
        if (builtVersion == Prefs.arrangeVersion) return false
        val keepId = groups.getOrNull(selectedGroup)?.id
        buildGroups(s)
        val index = groups.indexOfFirst { it.id == keepId }.takeIf { it >= 0 } ?: 0
        selectedGroup = -1
        showGroup(index, keepPosition = true)
        return true
    }

    /** Favorites and recents change from other screens; keep those lists current. */
    private fun refreshGroups() {
        if (rebuildIfArranged()) return
        val g = groups.getOrNull(selectedGroup) ?: return
        if (g.id == FAVORITES || g.id == RECENT) {
            val focusedPos = if (isGuide) {
                guideRows.findFocus()?.let { guideRows.findContainingViewHolder(it)?.bindingAdapterPosition }
            } else {
                channelList.findFocus()?.let { channelList.findContainingViewHolder(it)?.bindingAdapterPosition }
            }
            showGroup(selectedGroup, keepPosition = true)
            if (focusedPos != null && focusedPos >= 0) {
                if (isGuide) guideRows.focusRow(focusedPos) else channelList.focusRow(focusedPos)
            }
        } else {
            channelAdapter.refreshInPlace()
        }
    }

    private fun rowsFor(g: Group): List<Row> {
        val s = section ?: return emptyList()
        return when (g.id) {
            FAVORITES -> Prefs.favoritesOf(Kind.LIVE).map { Row(it, it.subtitle?.removePrefix("Ch ")) }
            RECENT -> Prefs.recentChannels().filter { it.id !in Prefs.hiddenChannelIds() }
                .map { Row(it, it.subtitle?.removePrefix("Ch ")) }
            EDIT -> emptyList()
            else -> Arrange.channels(s, g.id).map { c -> Row(SavedItem.of(c), if (c.num > 0) c.num.toString() else null) }
        }
    }

    private fun scheduleGroup(index: Int) {
        if (index == selectedGroup || groups.getOrNull(index)?.id == EDIT) return
        groupJob?.cancel()
        groupJob = host.lifecycleScope.launch {
            delay(300)
            // Only if the remote is still on the pills, not just passing through after a refresh.
            if (pills.hasFocus()) showGroup(index)
        }
    }

    private fun showGroup(index: Int, keepPosition: Boolean = false) {
        groupJob?.cancel()
        val g = groups.getOrNull(index) ?: return
        if (g.id == EDIT) {
            ArrangeActivity.categories(host, Kind.LIVE)
            return
        }
        val previous = selectedGroup
        selectedGroup = index
        if (previous != index) {
            if (previous >= 0) pillAdapter.notifyItemChanged(previous)
            pillAdapter.notifyItemChanged(index)
        }
        if (g.id == FAVORITES) {
            listMode.isVisible = false
            guideMode.isVisible = true
            guideList = rowsFor(g)
            if (!keepPosition) {
                guideLast = 0
                guideRows.scrollToPosition(0)
            }
            guideLast = guideLast.coerceIn(0, (guideList.size - 1).coerceAtLeast(0))
            guideEmpty.isVisible = guideList.isEmpty()
            guideLabel.text = if (guideList.isEmpty()) "Favorites" else "Favorites · ${guideList.size}"
            windowStart = windowFor(Guide.nowSeconds())
            renderTimes()
            guideAdapter.notifyDataSetChanged()
            val row = guideList.getOrNull(guideLast)
            if (row != null) showGuideInfo(row, currentEntry(row)) else emptyGuideInfo()
            schedulePreview(row)
        } else {
            guideMode.isVisible = false
            listMode.isVisible = true
            rows = rowsFor(g)
            channelAdapter.notifyDataSetChanged()
            if (!keepPosition) {
                lastRow = 0
                channelList.scrollToPosition(0)
            }
            lastRow = lastRow.coerceIn(0, (rows.size - 1).coerceAtLeast(0))
            val row = rows.getOrNull(lastRow)
            when {
                row != null -> showListInfo(row)
                g.id == RECENT -> emptyListInfo("Nothing watched yet", "Channels you watch show up here.")
                else -> emptyListInfo("No channels", "")
            }
            schedulePreview(row)
        }
    }

    private fun currentRow(): Row? =
        if (isGuide) guideFocused ?: guideList.getOrNull(guideLast) else rows.getOrNull(lastRow)

    private fun play(list: List<Row>, index: Int) {
        stopPreview(release = false)
        Playback.playChannels(host, list.map { it.item }, index)
    }

    private fun channelMenu(row: Row, onChanged: () -> Unit) {
        ChannelMenu.show(host, row.item, onChanged)
    }

    private fun startTicking() {
        tickJob?.cancel()
        tickJob = host.lifecycleScope.launch {
            while (isActive) {
                delay(60_000)
                if (isGuide) {
                    val w = windowFor(Guide.nowSeconds())
                    if (w != windowStart) {
                        windowStart = w
                        guideAdapter.refreshInPlace()
                    }
                    renderTimes()
                } else {
                    channelAdapter.refreshInPlace()
                }
            }
        }
    }

    // ---- live preview ----

    private fun activePreview(): PreviewViews = if (isGuide) guidePreview else listPreview

    private fun showPreviewArt(v: PreviewViews, row: Row?) {
        v.logo.isVisible = true
        v.message.isVisible = false
        val item = row?.item
        val logo = item?.image
        if (item != null && logo != null) {
            v.logoText.isVisible = false
            v.logo.load(logo) {
                listener(onError = { _, _ ->
                    v.logoText.text = initials(item.title)
                    v.logoText.isVisible = true
                })
            }
        } else {
            v.logo.dispose()
            v.logo.setImageDrawable(null)
            v.logoText.text = item?.let { initials(it.title) }.orEmpty()
            v.logoText.isVisible = item != null
        }
        renderPreviewTag(v, playing = false)
    }

    private fun renderPreviewTag(v: PreviewViews, playing: Boolean) {
        val mode = Prefs.previewMode
        if (mode == "off" || !playing) {
            v.tag.isVisible = false
            return
        }
        v.tag.isVisible = true
        v.tag.text = if (mode == "muted") "Muted" else "Preview"
        val icon = ContextCompat.getDrawable(host, if (mode == "muted") R.drawable.ic_sound_off else R.drawable.ic_sound_on)
        icon?.setBounds(0, 0, host.dp(14), host.dp(14))
        v.tag.setCompoundDrawablesRelative(icon, null, null, null)
    }

    private fun previewIsRunning(): Boolean {
        val state = preview?.playbackState ?: return false
        return state == Player.STATE_READY || state == Player.STATE_BUFFERING
    }

    /** Stops the stream right away (freeing the connection) and starts the new one once the remote rests. */
    private fun schedulePreview(row: Row?, wait: Long = PREVIEW_DELAY_MS) {
        previewJob?.cancel()
        val v = activePreview()
        if (row != null && previewRow?.item?.key == row.item.key && previewIsRunning()) {
            if (v.player.player !== preview) attachPreview(v)
            return
        }
        stopPreview(release = false)
        showPreviewArt(v, row)
        if (row == null || Prefs.previewMode == "off" || !shown || !host.isCurrent(this)) return
        previewJob = host.lifecycleScope.launch {
            delay(wait)
            startPreview(row)
        }
    }

    private fun attachPreview(v: PreviewViews) {
        val p = preview ?: return
        if (listPreview !== v) listPreview.player.player = null
        if (guidePreview !== v) guidePreview.player.player = null
        v.player.player = p
    }

    private val previewListener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            val v = activePreview()
            v.logo.isVisible = false
            v.logoText.isVisible = false
            renderPreviewTag(v, playing = true)
        }

        override fun onPlayerError(error: PlaybackException) {
            val p = preview ?: return
            val item = previewItem
            if (item?.altUrl != null && !previewTriedFallback) {
                previewTriedFallback = true
                p.setMediaItem(Streams.mediaItem(item, fallback = true))
                p.prepare()
                p.playWhenReady = true
                return
            }
            val v = activePreview()
            v.logo.isVisible = true
            v.message.isVisible = true
            val status = Streams.httpStatus(error)
            v.message.text = if (status != null && status in setOf(401, 403, 458, 509)) {
                "No preview: another device may be using your connection"
            } else {
                "No preview for this channel"
            }
            renderPreviewTag(v, playing = false)
        }
    }

    private fun startPreview(row: Row) {
        if (!shown || !host.isCurrent(this)) return
        val item = Playback.liveItems(listOf(row.item)).firstOrNull() ?: return
        val p = preview ?: Streams.tilePlayer(host).also {
            it.addListener(previewListener)
            preview = it
        }
        attachPreview(activePreview())
        p.volume = if (Prefs.previewMode == "muted") 0f else 1f
        previewRow = row
        previewItem = item
        previewTriedFallback = false
        p.setMediaItem(Streams.mediaItem(item, fallback = false))
        p.prepare()
        p.playWhenReady = true
    }

    private fun stopPreview(release: Boolean) {
        previewJob?.cancel()
        previewRow = null
        previewItem = null
        preview?.let {
            it.stop()
            it.clearMediaItems()
        }
        listPreview.logo.isVisible = true
        guidePreview.logo.isVisible = true
        renderPreviewTag(listPreview, playing = false)
        renderPreviewTag(guidePreview, playing = false)
        if (release) {
            listPreview.player.player = null
            guidePreview.player.player = null
            preview?.release()
            preview = null
        }
    }

    // ---- list mode info ----

    private fun clearListInfo() {
        listInfoChannel.text = ""
        listInfoTitle.text = ""
        listInfoTime.isInvisible = true
        listInfoNext.text = ""
    }

    private fun emptyListInfo(title: String, sub: String) {
        infoRow = null
        infoJob?.cancel()
        clearListInfo()
        listInfoTitle.text = title
        listInfoNext.text = sub
    }

    private fun showListInfo(row: Row) {
        infoRow = row
        listInfoChannel.text = listOfNotNull(row.num, row.item.title).joinToString(" · ")
        infoJob?.cancel()
        val cached = Guide.cached(row.streamId)
        renderListGuide(row, cached)
        if (cached != null) return
        infoJob = host.lifecycleScope.launch {
            delay(250)
            val list = Guide.get(row.streamId)
            if (infoRow === row) renderListGuide(row, list)
            channelAdapter.refreshChannel(row.streamId)
        }
    }

    private fun renderListGuide(row: Row, list: List<EpgEntry>?) {
        val now = Guide.nowSeconds()
        val current = list?.let { Guide.current(it, now) }
        val upcoming = list?.let { Guide.upcoming(it, now) }.orEmpty()
        if (current != null) {
            listInfoTitle.text = current.title
            listInfoStart.text = formatClock(current.start)
            listInfoEnd.text = formatClock(current.end)
            listInfoProgress.progress = Guide.progress(current, now)
            listInfoTime.isInvisible = false
        } else {
            listInfoTitle.text = when {
                list == null -> row.item.title
                upcoming.isNotEmpty() -> "Off air"
                else -> "No guide information"
            }
            listInfoTime.isInvisible = true
        }
        val next = upcoming.take(2)
        listInfoNext.text = if (next.isEmpty()) "" else "NEXT   " + next.joinToString("   ·   ") { "${formatClock(it.start)}  ${it.title}" }
    }

    // ---- guide mode ----

    private fun windowFor(now: Long): Long = (now / 1800) * 1800

    private fun measureGuide() {
        val w = guideRows.width - guideRows.paddingStart - guideRows.paddingEnd - host.dp(208)
        if (w > 0 && w != areaPx) {
            areaPx = w
            renderTimes()
            guideAdapter.notifyDataSetChanged()
        }
    }

    private fun xFor(t: Long): Int {
        val offset = (t - windowStart).coerceIn(0, WINDOW_SECS)
        return (offset.toFloat() / WINDOW_SECS * areaPx).toInt()
    }

    private fun renderTimes() {
        if (areaPx <= 0) return
        val base = guideRows.paddingStart + host.dp(208)
        // Time labels every half hour after the first; the "now" marker sits at the start.
        for (i in guideTimes.childCount - 1 downTo 0) {
            if (guideTimes.getChildAt(i).id != R.id.guide_label) guideTimes.removeViewAt(i)
        }
        for (k in 1..3) {
            val t = windowStart + k * 1800
            val label = TextView(host).apply {
                text = formatClock(t)
                setTextColor(ContextCompat.getColor(host, R.color.text_dim))
                textSize = 12f
                typeface = Fonts.medium(host)
            }
            val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.leftMargin = base + xFor(t) + host.dp(6)
            guideTimes.addView(label, lp)
        }
        val now = Guide.nowSeconds()
        val x = base + xFor(now)
        (guideNow.layoutParams as? FrameLayout.LayoutParams)?.let {
            it.leftMargin = x
            guideNow.layoutParams = it
        }
        guideNowPill.text = formatClock(now).substringBefore(' ')
        guideNowPill.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        (guideNowPill.layoutParams as? FrameLayout.LayoutParams)?.let {
            it.leftMargin = (x - guideNowPill.measuredWidth / 2).coerceAtLeast(base)
            guideNowPill.layoutParams = it
            // Close to the half hour, the marker sits where the next time would be.
            val end = it.leftMargin + guideNowPill.measuredWidth + host.dp(4)
            for (i in 0 until guideTimes.childCount) {
                val label = guideTimes.getChildAt(i)
                if (label.id != R.id.guide_label && (label.layoutParams as FrameLayout.LayoutParams).leftMargin < end) label.visibility = View.INVISIBLE
            }
        }
    }

    private fun currentEntry(row: Row): EpgEntry? = Guide.cached(row.streamId)?.let { Guide.current(it) }

    private fun emptyGuideInfo() {
        guideInfoChannel.text = ""
        guideInfoTitle.text = "Your favorite channels"
        guideInfoTime.isVisible = false
        guideInfoDesc.text = "Add channels to Favorites and they show up here with what's on now and later."
    }

    private fun showGuideInfo(row: Row, e: EpgEntry?) {
        val now = Guide.nowSeconds()
        val channel = listOfNotNull(row.num, row.item.title).joinToString(" · ")
        if (e == null) {
            guideInfoChannel.text = channel
            guideInfoTitle.text = row.item.title
            guideInfoTime.isVisible = false
            guideInfoDesc.text = if (Guide.cached(row.streamId) == null) "Loading the guide…" else ""
            return
        }
        val isNow = e.start <= now && e.end > now
        guideInfoChannel.text = if (e.start > now) "Later · $channel" else channel
        guideInfoTitle.text = e.title
        guideInfoTime.isVisible = true
        if (isNow) {
            guideInfoStart.text = formatClock(e.start)
            guideInfoEnd.text = formatClock(e.end)
            guideInfoProgress.isVisible = true
            guideInfoProgress.progress = Guide.progress(e, now)
            guideInfoLeft.text = "· ${((e.end - now) / 60).coerceAtLeast(1)} min left"
        } else {
            guideInfoStart.text = "${formatClock(e.start)} – ${formatClock(e.end)}"
            guideInfoEnd.text = ""
            guideInfoProgress.isVisible = false
            guideInfoLeft.text = ""
        }
        guideInfoDesc.text = e.description
    }

    private fun bindLogo(logoView: ImageView, logoText: TextView, item: SavedItem) {
        val logo = item.image
        if (logo != null) {
            logoText.isVisible = false
            logoView.load(logo) {
                listener(onError = { _, _ ->
                    logoText.text = initials(item.title)
                    logoText.isVisible = true
                })
            }
        } else {
            logoView.dispose()
            logoView.setImageDrawable(null)
            logoText.text = initials(item.title)
            logoText.isVisible = true
        }
    }

    // ---- lists ----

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
                if (groups.getOrNull(p)?.id == EDIT) {
                    ArrangeActivity.categories(host, Kind.LIVE)
                    return@setOnClickListener
                }
                if (p != selectedGroup) showGroup(p)
                focusBody()
            }
            view.setOnFocusChangeListener { _, hasFocus ->
                val p = h.bindingAdapterPosition
                if (hasFocus && p != RecyclerView.NO_POSITION) scheduleGroup(p)
            }
            view.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && event.action == KeyEvent.ACTION_DOWN) {
                    val p = h.bindingAdapterPosition
                    if (p != RecyclerView.NO_POSITION && p != selectedGroup && groups.getOrNull(p)?.id != EDIT) showGroup(p)
                    focusBody()
                    true
                } else {
                    false
                }
            }
            return h
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.text.text = groups[position].name
            holder.text.isSelected = position == selectedGroup
        }
    }

    private inner class ChannelAdapter : RecyclerView.Adapter<ChannelAdapter.Holder>() {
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

        fun refreshChannel(streamId: Int) {
            val i = rows.indexOfFirst { it.streamId == streamId }
            if (i >= 0) notifyItemChanged(i)
        }

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_channel_row, parent, false)
            val h = Holder(view)
            view.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) play(rows, p)
            }
            view.setOnLongClickListener {
                val p = h.bindingAdapterPosition
                rows.getOrNull(p)?.let { row -> channelMenu(row) { refreshGroups() } }
                true
            }
            view.setOnFocusChangeListener { _, hasFocus ->
                val p = h.bindingAdapterPosition
                if (hasFocus && p != RecyclerView.NO_POSITION) {
                    lastRow = p
                    rows.getOrNull(p)?.let {
                        if (it !== infoRow) showListInfo(it)
                        schedulePreview(it)
                    }
                }
            }
            view.setOnKeyListener { _, keyCode, event ->
                val p = h.bindingAdapterPosition
                when {
                    keyCode == KeyEvent.KEYCODE_DPAD_UP && event.action == KeyEvent.ACTION_DOWN && p == 0 -> focusPill()
                    keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> true
                    keyCode == KeyEvent.KEYCODE_MENU -> {
                        if (event.action == KeyEvent.ACTION_UP) {
                            rows.getOrNull(p)?.let { row -> channelMenu(row) { refreshGroups() } }
                        }
                        true
                    }
                    else -> false
                }
            }
            return h
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val row = rows[position]
            val item = row.item
            h.num.text = row.num.orEmpty()
            h.name.text = item.title
            h.star.isVisible = Prefs.isFavorite(item.key)
            bindLogo(h.logo, h.logoText, item)
            h.itemView.contentDescription = item.title

            h.guideJob?.cancel()
            val list = Guide.cached(row.streamId)
            val current = list?.let { Guide.current(it) }
            h.now.text = current?.title ?: ""
            h.now.isVisible = current != null
            h.progress.isInvisible = current == null
            if (current != null) h.progress.progress = Guide.progress(current)
            if (list == null && row.streamId > 0) {
                h.guideJob = host.lifecycleScope.launch {
                    delay(300)
                    Guide.get(row.streamId)
                    val p = h.bindingAdapterPosition
                    if (p != RecyclerView.NO_POSITION && rows.getOrNull(p) === row) notifyItemChanged(p)
                }
            }
        }

        override fun onViewRecycled(holder: Holder) {
            holder.guideJob?.cancel()
        }
    }

    private class Cell(val view: TextView, val entry: EpgEntry?)

    private fun currentCell(cells: List<Cell>): Int {
        val now = Guide.nowSeconds()
        return cells.indexOfFirst { c -> c.entry?.let { it.start <= now && it.end > now } == true }.takeIf { it >= 0 } ?: 0
    }

    private inner class GuideAdapter : RecyclerView.Adapter<GuideAdapter.Holder>() {
        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val num: TextView = view.findViewById(R.id.g_num)
            val logo: ImageView = view.findViewById(R.id.g_logo)
            val logoText: TextView = view.findViewById(R.id.g_logo_text)
            val name: TextView = view.findViewById(R.id.g_name)
            val programs: FrameLayout = view.findViewById(R.id.g_programs)
            val cells = ArrayList<Cell>()
            var row: Row? = null
            var guideJob: Job? = null
        }

        override fun getItemCount(): Int = guideList.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_guide_row, parent, false)
            val h = Holder(view)
            view.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) play(guideList, p)
            }
            view.setOnLongClickListener {
                h.row?.let { row -> channelMenu(row) { refreshGroups() } }
                true
            }
            view.setOnFocusChangeListener { _, hasFocus ->
                val p = h.bindingAdapterPosition
                if (hasFocus && p != RecyclerView.NO_POSITION) {
                    guideLast = p
                    val row = guideList.getOrNull(p)
                    guideFocused = row
                    guideProgram = currentCell(h.cells)
                    style(h, true)
                    if (row != null) {
                        showGuideInfo(row, h.cells.getOrNull(guideProgram)?.entry)
                        schedulePreview(row)
                    }
                } else if (!hasFocus) {
                    style(h, false)
                }
            }
            view.setOnKeyListener { _, keyCode, event ->
                val p = h.bindingAdapterPosition
                val down = event.action == KeyEvent.ACTION_DOWN
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> if (down && p == 0) focusPill() else false
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (down && h.cells.isNotEmpty()) {
                            val step = if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                            val next = (guideProgram + step).coerceIn(0, h.cells.size - 1)
                            if (next != guideProgram) {
                                guideProgram = next
                                style(h, true)
                                h.row?.let { showGuideInfo(it, h.cells[next].entry) }
                            }
                        }
                        true
                    }
                    KeyEvent.KEYCODE_MENU -> {
                        if (event.action == KeyEvent.ACTION_UP) h.row?.let { row -> channelMenu(row) { refreshGroups() } }
                        true
                    }
                    else -> false
                }
            }
            return h
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val row = guideList[position]
            h.row = row
            h.num.text = row.num.orEmpty()
            h.name.text = row.item.title
            bindLogo(h.logo, h.logoText, row.item)
            h.itemView.contentDescription = row.item.title
            buildCells(h, row)
            if (h.itemView.hasFocus()) guideProgram = currentCell(h.cells)
            style(h, h.itemView.hasFocus())

            h.guideJob?.cancel()
            if (Guide.cached(row.streamId) == null && row.streamId > 0) {
                h.guideJob = host.lifecycleScope.launch {
                    delay(200)
                    Guide.get(row.streamId)
                    val p = h.bindingAdapterPosition
                    if (p != RecyclerView.NO_POSITION && guideList.getOrNull(p) === row) {
                        buildCells(h, row)
                        val focused = h.itemView.hasFocus()
                        if (focused) {
                            guideProgram = currentCell(h.cells)
                            showGuideInfo(row, h.cells.getOrNull(guideProgram)?.entry)
                        }
                        style(h, focused)
                    }
                }
            }
        }

        override fun onViewRecycled(holder: Holder) {
            holder.guideJob?.cancel()
        }

        private fun buildCells(h: Holder, row: Row) {
            h.programs.removeAllViews()
            h.cells.clear()
            if (areaPx <= 0) return
            val list = Guide.cached(row.streamId)
            val end = windowStart + WINDOW_SECS
            val entries = list?.filter { it.end > windowStart && it.start < end }.orEmpty()
            if (entries.isEmpty()) {
                addCell(h, null, if (list == null) "Loading guide…" else "No guide information", 0, areaPx)
                return
            }
            for (e in entries) {
                val left = xFor(e.start.coerceAtLeast(windowStart))
                val right = xFor(e.end.coerceAtMost(end))
                val width = right - left - host.dp(4)
                if (width < host.dp(10)) continue
                val prefix = if (e.start < windowStart) "‹ " else ""
                addCell(h, e, prefix + e.title, left + host.dp(2), width)
            }
            if (h.cells.isEmpty()) addCell(h, null, "No guide information", 0, areaPx)
        }

        private fun addCell(h: Holder, e: EpgEntry?, text: String, left: Int, width: Int) {
            val tv = TextView(host)
            tv.text = text
            tv.textSize = 13f
            tv.isSingleLine = true
            tv.ellipsize = TextUtils.TruncateAt.END
            tv.gravity = Gravity.CENTER_VERTICAL
            tv.setPadding(host.dp(10), 0, host.dp(10), 0)
            val lp = FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.MATCH_PARENT)
            lp.leftMargin = left
            h.programs.addView(tv, lp)
            h.cells += Cell(tv, e)
        }

        private fun style(h: Holder, focused: Boolean) {
            val now = Guide.nowSeconds()
            val ink = ContextCompat.getColor(host, R.color.ink)
            val text = ContextCompat.getColor(host, R.color.text)
            val text2 = ContextCompat.getColor(host, R.color.text_2)
            val dim = ContextCompat.getColor(host, R.color.text_dim)
            h.name.setTextColor(if (focused) text else text2)
            h.cells.forEachIndexed { i, c ->
                val current = c.entry?.let { it.start <= now && it.end > now } == true
                when {
                    focused && i == guideProgram -> {
                        c.view.setBackgroundResource(R.drawable.bg_cell_focus)
                        c.view.setTextColor(ink)
                        c.view.typeface = Fonts.bold(host)
                    }
                    focused -> {
                        c.view.setBackgroundResource(R.drawable.bg_cell_row)
                        c.view.setTextColor(text)
                        c.view.typeface = Fonts.medium(host)
                    }
                    else -> {
                        c.view.setBackgroundResource(R.drawable.bg_cell)
                        c.view.setTextColor(if (current) text2 else dim)
                        c.view.typeface = if (current) Fonts.medium(host) else Typeface.DEFAULT
                    }
                }
            }
        }
    }
}
