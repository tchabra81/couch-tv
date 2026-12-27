package com.tchabra.couchtv.ui

import android.view.View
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
import com.tchabra.couchtv.data.Category
import com.tchabra.couchtv.data.EpgEntry
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.LiveChannel
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Section
import com.tchabra.couchtv.data.Xtream
import com.tchabra.couchtv.util.formatClock
import com.tchabra.couchtv.util.friendlyError
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class LiveScreen(host: MainActivity) : Screen(host) {
    override val root: View = host.layoutInflater.inflate(R.layout.screen_live, host.contentFrame, false)

    private val state = StateView(root)
    private val body: View = root.findViewById(R.id.live_body)
    private val categoryList: RecyclerView = root.findViewById(R.id.live_categories)
    private val channelList: RecyclerView = root.findViewById(R.id.live_channels)
    private val channelHeader: TextView = root.findViewById(R.id.live_channels_header)
    private val infoLogo: ImageView = root.findViewById(R.id.info_logo)
    private val infoName: TextView = root.findViewById(R.id.info_name)
    private val infoNow: TextView = root.findViewById(R.id.info_now)
    private val infoNowTime: TextView = root.findViewById(R.id.info_now_time)
    private val infoProgress: ProgressBar = root.findViewById(R.id.info_progress)
    private val infoDesc: TextView = root.findViewById(R.id.info_desc)
    private val infoNext: TextView = root.findViewById(R.id.info_next)
    private val infoLater: TextView = root.findViewById(R.id.info_later)

    private var section: Section<LiveChannel>? = null
    private var loading = false
    private var categoryJob: Job? = null
    private var epgJob: Job? = null
    private val epgCache = HashMap<Int, Pair<Long, List<EpgEntry>>>()

    private val categoryAdapter = RowAdapter<Category>(
        bind = { RowAdapter.Row(it.name) },
        onClick = { c, i ->
            showCategory(c, i)
            channelList.focusRow(0)
        },
        onFocus = { c, i -> scheduleCategory(c, i) },
        onLeft = { host.focusNav() }
    )

    private val channelAdapter = RowAdapter<LiveChannel>(
        bind = { c ->
            RowAdapter.Row(
                title = c.name,
                num = if (c.num > 0) c.num.toString() else null,
                icon = c.icon,
                badge = Prefs.isFavorite("LIVE:${c.id}"),
                iconSlot = true
            )
        },
        onClick = { _, i -> play(i) },
        onFocus = { c, _ -> showInfo(c) },
        onMenu = { c, i -> toggleFavorite(c, i) },
        onLeft = { categoryList.focusRow(categoryAdapter.selectedIndex.coerceAtLeast(0)); true }
    )

    init {
        categoryList.layoutManager = LinearLayoutManager(host)
        categoryList.adapter = categoryAdapter
        categoryList.itemAnimator = null
        channelList.layoutManager = LinearLayoutManager(host)
        channelList.adapter = channelAdapter
        channelList.itemAnimator = null
        renderEpg(emptyList(), placeholder = "")
    }

    override fun onShown() {
        if (section == null && !loading) {
            load(false)
        } else if (section != null) {
            // Favorite stars may have changed on another screen.
            channelAdapter.notifyDataSetChanged()
        }
    }

    override fun focusContent(): Boolean {
        if (state.isShowingRetry) return state.retry.requestFocus()
        if (section == null) return false
        categoryList.focusRow(categoryAdapter.selectedIndex.coerceAtLeast(0))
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
                categoryAdapter.submit(s.categories)
                val first = if (s.categories.size > 1) 1 else 0
                showCategory(s.categories[first], first)
                if (host.isCurrent(this@LiveScreen) && (host.navHasFocus() || host.currentFocus == null)) {
                    categoryList.focusRow(first)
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

    private fun scheduleCategory(c: Category, index: Int) {
        if (index == categoryAdapter.selectedIndex) return
        categoryJob?.cancel()
        categoryJob = host.lifecycleScope.launch {
            delay(250)
            showCategory(c, index)
        }
    }

    private fun showCategory(c: Category, index: Int) {
        categoryJob?.cancel()
        val s = section ?: return
        val channels = s.itemsFor(c.id)
        categoryAdapter.select(index)
        channelHeader.text = "${c.name} · ${channels.size} channels"
        channelAdapter.submit(channels)
        channelList.scrollToPosition(0)
        channels.firstOrNull()?.let { showInfo(it) }
    }

    private fun play(index: Int) {
        val channels = channelAdapter.items.map { SavedItem.of(it) }
        Playback.playChannels(host, channels, index)
    }

    private fun toggleFavorite(c: LiveChannel, index: Int) {
        val added = Prefs.toggleFavorite(SavedItem.of(c))
        channelAdapter.refresh(index)
        host.toast(if (added) "Added ${c.name} to Favorites" else "Removed ${c.name} from Favorites")
    }

    private fun showInfo(c: LiveChannel) {
        infoName.text = c.name
        val icon = c.icon
        if (icon != null) {
            infoLogo.load(icon) { error(R.drawable.ph_logo) }
        } else {
            infoLogo.dispose()
            infoLogo.setImageDrawable(null)
        }
        epgJob?.cancel()
        val cached = epgCache[c.id]
        if (cached != null && System.currentTimeMillis() - cached.first < 5 * 60_000) {
            renderEpg(cached.second)
            return
        }
        renderEpg(emptyList(), placeholder = "Loading guide…")
        val acc = Prefs.account ?: return
        epgJob = host.lifecycleScope.launch {
            delay(350)
            val list = try {
                Xtream.shortEpg(acc, c.id, 5)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            epgCache[c.id] = System.currentTimeMillis() to list
            renderEpg(list)
        }
    }

    private fun renderEpg(list: List<EpgEntry>, placeholder: String = "No guide information for this channel") {
        val now = System.currentTimeMillis() / 1000
        val current = list.firstOrNull { it.start <= now && it.end > now }
        val upcoming = list.filter { it !== current && it.end > now }
        if (current == null && upcoming.isEmpty()) {
            infoNow.text = placeholder
            infoNowTime.text = ""
            infoProgress.isInvisible = true
            infoDesc.text = ""
            infoNext.text = ""
            infoLater.text = ""
            return
        }
        if (current != null) {
            infoNow.text = current.title
            infoNowTime.text = "${formatClock(current.start)} – ${formatClock(current.end)}"
            val span = (current.end - current.start).coerceAtLeast(1)
            infoProgress.progress = ((now - current.start) * 1000 / span).toInt()
            infoProgress.isInvisible = false
            infoDesc.text = current.description
        } else {
            infoNow.text = "—"
            infoNowTime.text = ""
            infoProgress.isInvisible = true
            infoDesc.text = ""
        }
        val next = upcoming.firstOrNull()
        infoNext.text = next?.let { "${formatClock(it.start)}  ${it.title}" } ?: "—"
        infoLater.text = upcoming.drop(1).take(3).joinToString("\n") { "${formatClock(it.start)}  ${it.title}" }
    }
}
