package com.tchabra.couchtv.ui

import android.view.View
import android.widget.TextView
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Category
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.util.autoSpan
import com.tchabra.couchtv.util.friendlyError
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Movies or Shows: categories on the left, a poster grid on the right. */
class BrowseScreen(host: MainActivity, private val kind: Kind) : Screen(host) {
    override val root: View = host.layoutInflater.inflate(R.layout.screen_browse, host.contentFrame, false)

    private val state = StateView(root)
    private val body: View = root.findViewById(R.id.browse_body)
    private val categoryList: RecyclerView = root.findViewById(R.id.browse_categories)
    private val grid: RecyclerView = root.findViewById(R.id.browse_grid)
    private val header: TextView = root.findViewById(R.id.browse_header)

    private var categories: List<Category> = emptyList()
    private var total = 0
    private var itemsFor: ((String) -> List<GridEntry.Tile>)? = null
    private var loading = false
    private var categoryJob: Job? = null
    private val noun = if (kind == Kind.MOVIE) "movies" else "shows"

    private val categoryAdapter = RowAdapter<Category>(
        bind = { RowAdapter.Row(it.name) },
        onClick = { c, i ->
            showCategory(c, i)
            grid.focusRow(0)
        },
        onFocus = { c, i -> scheduleCategory(c, i) },
        onLeft = { host.focusNav() }
    )

    private val tileAdapter = TileAdapter(
        onClick = { e, _ -> open(e.item) },
        onMenu = { e, p -> toggleFavorite(e.item, p) },
        onLeft = { p -> leftFromGrid(p) }
    )

    init {
        categoryList.layoutManager = LinearLayoutManager(host)
        categoryList.adapter = categoryAdapter
        categoryList.itemAnimator = null
        val lm = GridLayoutManager(host, 4)
        lm.spanSizeLookup = tileAdapter.spanLookup(lm)
        grid.layoutManager = lm
        grid.adapter = tileAdapter
        grid.itemAnimator = null
        grid.autoSpan(138)
    }

    override fun onShown() {
        if (itemsFor == null && !loading) load(false)
        grid.autoSpan(138)
    }

    override fun onResume() {
        if (itemsFor != null) tileAdapter.notifyDataSetChanged()
    }

    override fun focusContent(): Boolean {
        if (state.isShowingRetry) return state.retry.requestFocus()
        if (itemsFor == null) return false
        categoryList.focusRow(categoryAdapter.selectedIndex.coerceAtLeast(0))
        return true
    }

    private fun load(force: Boolean) {
        loading = true
        body.isInvisible = true
        state.loading("Loading $noun… (the first time can take a minute)")
        host.lifecycleScope.launch {
            try {
                if (kind == Kind.MOVIE) {
                    val s = Library.movies(host, force)
                    categories = s.categories
                    total = s.items.size
                    itemsFor = { id ->
                        s.itemsFor(id).map { m -> GridEntry.Tile(SavedItem.of(m), sub = m.rating?.let { "★ $it" }) }
                    }
                } else {
                    val s = Library.series(host, force)
                    categories = s.categories
                    total = s.items.size
                    itemsFor = { id ->
                        s.itemsFor(id).map { show -> GridEntry.Tile(SavedItem.of(show), sub = show.rating?.let { "★ $it" }) }
                    }
                }
                state.hide()
                body.isVisible = true
                if (total == 0 || categories.isEmpty()) {
                    state.message("There are no $noun on this account.")
                    return@launch
                }
                categoryAdapter.submit(categories)
                val first = if (categories.size > 1) 1 else 0
                showCategory(categories[first], first)
                if (host.isCurrent(this@BrowseScreen) && (host.navHasFocus() || host.currentFocus == null)) {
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
        val build = itemsFor ?: return
        val tiles = build(c.id)
        categoryAdapter.select(index)
        header.text = "${c.name} · ${tiles.size} $noun"
        tileAdapter.submit(tiles)
        grid.scrollToPosition(0)
    }

    private fun leftFromGrid(position: Int): Boolean {
        val lm = grid.layoutManager as? GridLayoutManager ?: return false
        val column = lm.spanSizeLookup.getSpanIndex(position, lm.spanCount)
        if (column != 0) return false
        categoryList.focusRow(categoryAdapter.selectedIndex.coerceAtLeast(0))
        return true
    }

    private fun open(item: SavedItem) {
        if (item.kind == Kind.MOVIE) MovieActivity.start(host, item) else SeriesActivity.start(host, item)
    }

    private fun toggleFavorite(item: SavedItem, position: Int) {
        val added = Prefs.toggleFavorite(item)
        tileAdapter.refresh(position)
        host.toast(if (added) "Added to Favorites" else "Removed from Favorites")
    }
}
