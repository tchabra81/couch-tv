package com.tchabra.couchtv.ui

import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.util.autoSpan
import com.tchabra.couchtv.util.minutesLeft
import com.tchabra.couchtv.util.toast

/** Shared layout for Favorites and Recent: a titled grid with section headers. */
abstract class TileGridScreen(host: MainActivity, title: String) : Screen(host) {
    override val root: View = host.layoutInflater.inflate(R.layout.screen_grid, host.contentFrame, false)
    protected val state = StateView(root)
    protected val grid: RecyclerView = root.findViewById(R.id.grid)

    protected val adapter = TileAdapter(
        onClick = { e, _ -> onTileClick(e) },
        onMenu = { e, _ -> onTileMenu(e) },
        onLeft = { p -> leftFromGrid(p) }
    )

    init {
        root.findViewById<TextView>(R.id.grid_title).text = title
        val lm = GridLayoutManager(host, 5)
        lm.spanSizeLookup = adapter.spanLookup(lm)
        grid.layoutManager = lm
        grid.adapter = adapter
        grid.itemAnimator = null
    }

    abstract fun buildEntries(): List<GridEntry>
    abstract val emptyMessage: String
    abstract fun onTileClick(entry: GridEntry.Tile)
    abstract fun onTileMenu(entry: GridEntry.Tile)

    fun refresh() {
        val entries = buildEntries()
        adapter.submit(entries)
        if (entries.isEmpty()) state.message(emptyMessage) else state.hide()
    }

    override fun onShown() {
        grid.autoSpan(138)
        refresh()
    }

    override fun onResume() = refresh()

    override fun focusContent(): Boolean {
        val first = adapter.firstTilePosition()
        if (first < 0) return false
        grid.focusRow(first)
        return true
    }

    private fun leftFromGrid(position: Int): Boolean {
        val lm = grid.layoutManager as? GridLayoutManager ?: return false
        if (lm.spanSizeLookup.getSpanIndex(position, lm.spanCount) != 0) return false
        return host.focusNav()
    }

    protected fun openItem(item: SavedItem, liveList: List<SavedItem>) {
        when (item.kind) {
            Kind.LIVE -> Playback.playChannels(host, liveList, liveList.indexOfFirst { it.key == item.key }.coerceAtLeast(0))
            Kind.MOVIE -> MovieActivity.start(host, item)
            Kind.SERIES -> SeriesActivity.start(host, item)
            Kind.EPISODE -> {
                val play = Playback.vodItem(item) ?: return
                val pos = Prefs.progressOf(item.key)?.first ?: 0L
                Playback.start(host, listOf(play), 0, pos)
            }
        }
    }
}

class FavoritesScreen(host: MainActivity) : TileGridScreen(host, "Favorites") {
    override val emptyMessage =
        "Nothing here yet.\nOn any channel, movie or show, press the Menu (≡) button or hold OK to add it."

    private fun favoriteChannels() = Prefs.favorites().filter { it.kind == Kind.LIVE }

    override fun buildEntries(): List<GridEntry> {
        val all = Prefs.favorites()
        val out = ArrayList<GridEntry>()
        fun section(title: String, kind: Kind) {
            val items = all.filter { it.kind == kind }
            if (items.isEmpty()) return
            out.add(GridEntry.Header(title))
            items.forEach { out.add(GridEntry.Tile(it, sub = it.subtitle)) }
        }
        section("Channels", Kind.LIVE)
        section("Movies", Kind.MOVIE)
        section("Shows", Kind.SERIES)
        return out
    }

    override fun onTileClick(entry: GridEntry.Tile) = openItem(entry.item, favoriteChannels())

    override fun onTileMenu(entry: GridEntry.Tile) {
        Prefs.toggleFavorite(entry.item)
        host.toast("Removed ${entry.item.title} from Favorites")
        refresh()
        if (!focusContent()) host.focusNav()
    }
}

class RecentScreen(host: MainActivity) : TileGridScreen(host, "Recent") {
    override val emptyMessage = "Channels you watch and movies or episodes you start will show up here."

    override fun buildEntries(): List<GridEntry> {
        val out = ArrayList<GridEntry>()
        val resume = Prefs.continueWatching()
        if (resume.isNotEmpty()) {
            out.add(GridEntry.Header("Continue watching"))
            resume.forEach { r ->
                val pct = if (r.durMs > 0) (r.posMs * 100 / r.durMs).toInt() else 0
                out.add(GridEntry.Tile(r.item, sub = minutesLeft(r.posMs, r.durMs), progress = pct))
            }
        }
        val channels = Prefs.recentChannels()
        if (channels.isNotEmpty()) {
            out.add(GridEntry.Header("Recent channels"))
            channels.forEach { out.add(GridEntry.Tile(it, sub = it.subtitle)) }
        }
        return out
    }

    override fun onTileClick(entry: GridEntry.Tile) {
        val item = entry.item
        if (item.kind == Kind.MOVIE) {
            // Resume straight away from Recent.
            val play = Playback.vodItem(item) ?: return
            Playback.start(host, listOf(play), 0, Prefs.progressOf(item.key)?.first ?: 0L)
        } else {
            openItem(item, Prefs.recentChannels())
        }
    }

    override fun onTileMenu(entry: GridEntry.Tile) {
        val item = entry.item
        if (item.kind == Kind.LIVE) {
            val added = Prefs.toggleFavorite(item)
            host.toast(if (added) "Added ${item.title} to Favorites" else "Removed ${item.title} from Favorites")
        } else {
            Prefs.removeProgress(item.key)
            host.toast("Removed ${item.title} from Continue watching")
        }
        refresh()
        if (!focusContent()) host.focusNav()
    }
}
