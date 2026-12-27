package com.tchabra.couchtv.ui

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.EpgEntry
import com.tchabra.couchtv.data.Guide
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.LiveChannel
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Section
import com.tchabra.couchtv.util.formatClock
import com.tchabra.couchtv.util.friendlyError
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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

class LiveScreen(host: MainActivity) : Screen(host) {
    override val root: View = host.layoutInflater.inflate(R.layout.screen_live, host.contentFrame, false)

    private companion object {
        const val FAVORITES = "fav"
        const val RECENT = "recent"
    }

    private data class Group(val id: String, val name: String)

    private data class Row(val item: SavedItem, val num: String?) {
        val streamId: Int = item.id.toIntOrNull() ?: 0
    }

    private val state = StateView(root)
    private val body: View = root.findViewById(R.id.live_body)
    private val categoryList: RecyclerView = root.findViewById(R.id.live_categories)
    private val channelList: RecyclerView = root.findViewById(R.id.live_channels)
    private val header: TextView = root.findViewById(R.id.live_header)
    private val infoLogo: ImageView = root.findViewById(R.id.info_logo)
    private val infoLogoText: TextView = root.findViewById(R.id.info_logo_text)
    private val infoChannel: TextView = root.findViewById(R.id.info_channel)
    private val infoTitle: TextView = root.findViewById(R.id.info_title)
    private val infoTimeRow: View = root.findViewById(R.id.info_time_row)
    private val infoStart: TextView = root.findViewById(R.id.info_start)
    private val infoEnd: TextView = root.findViewById(R.id.info_end)
    private val infoProgress: ProgressBar = root.findViewById(R.id.info_progress)
    private val infoDesc: TextView = root.findViewById(R.id.info_desc)
    private val infoLaterLabel: View = root.findViewById(R.id.info_later_label)
    private val infoLater: TextView = root.findViewById(R.id.info_later)

    private var section: Section<LiveChannel>? = null
    private var loading = false
    private var groups: List<Group> = emptyList()
    private var selectedGroup = -1
    private var rows: List<Row> = emptyList()
    private var lastRow = 0
    private var infoRow: Row? = null
    private var groupJob: Job? = null
    private var infoJob: Job? = null

    private val groupAdapter = GroupAdapter()
    private val channelAdapter = ChannelAdapter()

    init {
        categoryList.layoutManager = LinearLayoutManager(host)
        categoryList.adapter = groupAdapter
        categoryList.itemAnimator = null
        channelList.layoutManager = LinearLayoutManager(host)
        channelList.adapter = channelAdapter
        channelList.itemAnimator = null
        clearInfo()
    }

    override fun onShown() {
        if (section == null && !loading) {
            load(false)
        } else if (section != null) {
            refreshGroups()
        }
    }

    override fun onResume() {
        if (section != null && host.isCurrent(this)) refreshGroups()
    }

    override fun focusContent(): Boolean {
        if (state.isShowingRetry) return state.retry.requestFocus()
        if (section == null || groups.isEmpty()) return false
        if (rows.isNotEmpty()) channelList.focusRow(lastRow) else categoryList.focusRow(selectedGroup.coerceAtLeast(0))
        return true
    }

    private fun load(force: Boolean) {
        loading = true
        body.isInvisible = true
        state.loading("Loading channels…")
        host.lifecycleScope.launch {
            try {
                val s = Library.live(host, force)
                section = s
                state.hide()
                body.isVisible = true
                if (s.items.isEmpty()) {
                    state.message("There are no live channels on this account.")
                    return@launch
                }
                buildGroups(s)
                val start = if (Prefs.favoritesOf(com.tchabra.couchtv.data.Kind.LIVE).isNotEmpty()) 1
                else groups.indexOfFirst { it.id != Section.ALL && it.id != FAVORITES && it.id != RECENT }
                    .takeIf { it >= 0 } ?: 0
                showGroup(start)
                if (host.isCurrent(this@LiveScreen) && !host.tabsHaveFocus() && root.findFocus() == null) {
                    focusContent()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.error(friendlyError(e)) { load(true) }
            } finally {
                loading = false
            }
        }
    }

    private fun buildGroups(s: Section<LiveChannel>) {
        val list = ArrayList<Group>()
        list += Group(Section.ALL, "All channels")
        list += Group(FAVORITES, "Favorites")
        list += Group(RECENT, "Recently watched")
        s.categories.filter { s.itemsFor(it.id).isNotEmpty() }.forEach { list += Group(it.id, it.name) }
        groups = list
        groupAdapter.notifyDataSetChanged()
    }

    /** Favorites and recents change from other screens; keep those lists current. */
    private fun refreshGroups() {
        val g = groups.getOrNull(selectedGroup)
        if (g != null && (g.id == FAVORITES || g.id == RECENT)) {
            val focusedRow = channelList.findFocus()?.let { channelList.findContainingViewHolder(it)?.bindingAdapterPosition }
            showGroup(selectedGroup, keepPosition = true)
            if (focusedRow != null && focusedRow >= 0) channelList.focusRow(focusedRow)
        } else {
            channelAdapter.notifyDataSetChanged()
        }
    }

    private fun rowsFor(g: Group): List<Row> {
        val s = section ?: return emptyList()
        return when (g.id) {
            FAVORITES -> Prefs.favoritesOf(com.tchabra.couchtv.data.Kind.LIVE).map { Row(it, it.subtitle?.removePrefix("Ch ")) }
            RECENT -> Prefs.recentChannels().map { Row(it, it.subtitle?.removePrefix("Ch ")) }
            else -> s.itemsFor(g.id).map { c -> Row(SavedItem.of(c), if (c.num > 0) c.num.toString() else null) }
        }
    }

    private fun scheduleGroup(index: Int) {
        if (index == selectedGroup) return
        groupJob?.cancel()
        groupJob = host.lifecycleScope.launch {
            delay(250)
            showGroup(index)
        }
    }

    private fun showGroup(index: Int, keepPosition: Boolean = false) {
        groupJob?.cancel()
        val g = groups.getOrNull(index) ?: return
        val previous = selectedGroup
        selectedGroup = index
        if (previous != index) {
            if (previous >= 0) groupAdapter.notifyItemChanged(previous)
            groupAdapter.notifyItemChanged(index)
        }
        rows = rowsFor(g)
        header.text = when {
            rows.isEmpty() -> g.name
            rows.size == 1 -> "${g.name} · 1 channel"
            else -> "${g.name} · ${rows.size} channels"
        }
        channelAdapter.notifyDataSetChanged()
        if (!keepPosition) {
            lastRow = 0
            channelList.scrollToPosition(0)
        }
        when {
            rows.isNotEmpty() -> showInfo(rows[lastRow.coerceIn(0, rows.size - 1)])
            g.id == FAVORITES -> emptyInfo("No favorites yet", "Press Menu (☰) on any channel to add it here.")
            g.id == RECENT -> emptyInfo("Nothing watched yet", "Channels you watch show up here.")
            else -> emptyInfo("No channels", "")
        }
    }

    private fun play(index: Int) {
        Playback.playChannels(host, rows.map { it.item }, index)
    }

    private fun toggleFavorite(index: Int) {
        val row = rows.getOrNull(index) ?: return
        val added = Prefs.toggleFavorite(row.item)
        channelAdapter.notifyItemChanged(index)
        host.toast(if (added) "Added ${row.item.title} to Favorites" else "Removed ${row.item.title} from Favorites")
    }

    // ---- info panel ----

    private fun clearInfo() {
        infoLogo.setImageDrawable(null)
        infoLogoText.isVisible = false
        infoChannel.text = ""
        infoTitle.text = ""
        infoTimeRow.isInvisible = true
        infoDesc.text = ""
        infoLaterLabel.isVisible = false
        infoLater.text = ""
    }

    private fun emptyInfo(title: String, desc: String) {
        infoRow = null
        infoJob?.cancel()
        clearInfo()
        infoTitle.text = title
        infoDesc.text = desc
    }

    private fun showInfo(row: Row) {
        infoRow = row
        val item = row.item
        infoChannel.text = listOfNotNull(row.num?.let { "Ch $it" }, item.title).joinToString(" · ")
        val logo = item.image
        if (logo != null) {
            infoLogoText.isVisible = false
            infoLogo.load(logo) {
                listener(onError = { _, _ ->
                    infoLogoText.text = initials(item.title)
                    infoLogoText.isVisible = true
                })
            }
        } else {
            infoLogo.dispose()
            infoLogo.setImageDrawable(null)
            infoLogoText.text = initials(item.title)
            infoLogoText.isVisible = true
        }
        infoJob?.cancel()
        val cached = Guide.cached(row.streamId)
        if (cached != null) {
            renderGuide(cached)
            return
        }
        renderGuide(null)
        infoJob = host.lifecycleScope.launch {
            delay(250)
            val list = Guide.get(row.streamId)
            if (infoRow === row) renderGuide(list)
            channelAdapter.refreshChannel(row.streamId)
        }
    }

    private fun renderGuide(list: List<EpgEntry>?) {
        val now = Guide.nowSeconds()
        val current = list?.let { Guide.current(it, now) }
        val upcoming = list?.let { Guide.upcoming(it, now) }.orEmpty()
        if (current != null) {
            infoTitle.text = current.title
            infoStart.text = formatClock(current.start)
            infoEnd.text = formatClock(current.end)
            infoProgress.progress = Guide.progress(current, now)
            infoTimeRow.isInvisible = false
            infoDesc.text = current.description
        } else {
            infoTitle.text = when {
                list == null -> "Loading guide…"
                upcoming.isNotEmpty() -> "Off air"
                else -> "No guide information"
            }
            infoTimeRow.isInvisible = true
            infoDesc.text = ""
        }
        val later = upcoming.take(4)
        infoLaterLabel.isVisible = later.isNotEmpty()
        infoLater.text = later.joinToString("\n") { "${formatClock(it.start)}   ${it.title}" }
    }

    // ---- lists ----

    private inner class GroupAdapter : RecyclerView.Adapter<GroupAdapter.Holder>() {
        inner class Holder(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun getItemCount(): Int = groups.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_category, parent, false) as TextView
            val h = Holder(view)
            view.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p == RecyclerView.NO_POSITION) return@setOnClickListener
                if (p != selectedGroup) showGroup(p)
                if (rows.isNotEmpty()) channelList.focusRow(0)
            }
            view.setOnFocusChangeListener { _, hasFocus ->
                val p = h.bindingAdapterPosition
                if (hasFocus && p != RecyclerView.NO_POSITION) scheduleGroup(p)
            }
            view.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && event.action == KeyEvent.ACTION_DOWN) {
                    val p = h.bindingAdapterPosition
                    if (p != RecyclerView.NO_POSITION && p != selectedGroup) showGroup(p)
                    if (rows.isNotEmpty()) channelList.focusRow(lastRow)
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
                if (p != RecyclerView.NO_POSITION) play(p)
            }
            view.setOnLongClickListener {
                val p = h.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) toggleFavorite(p)
                true
            }
            view.setOnFocusChangeListener { _, hasFocus ->
                val p = h.bindingAdapterPosition
                if (hasFocus && p != RecyclerView.NO_POSITION) {
                    lastRow = p
                    rows.getOrNull(p)?.let { if (it !== infoRow) showInfo(it) }
                }
            }
            view.setOnKeyListener { _, keyCode, event ->
                when {
                    keyCode == KeyEvent.KEYCODE_DPAD_LEFT && event.action == KeyEvent.ACTION_DOWN -> {
                        categoryList.focusRow(selectedGroup.coerceAtLeast(0))
                        true
                    }
                    keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> true
                    keyCode == KeyEvent.KEYCODE_MENU -> {
                        if (event.action == KeyEvent.ACTION_UP) {
                            val p = h.bindingAdapterPosition
                            if (p != RecyclerView.NO_POSITION) toggleFavorite(p)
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
}
