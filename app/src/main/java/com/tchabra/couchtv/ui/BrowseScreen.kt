package com.tchabra.couchtv.ui

import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Arrange
import com.tchabra.couchtv.data.Details
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.Movie
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Show
import com.tchabra.couchtv.util.friendlyError
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Movies or Shows: rows by category under a header that describes the focused title. */
class BrowseScreen(host: MainActivity, private val kind: Kind) : Screen(host), CardActions {
    override val root: View = host.layoutInflater.inflate(R.layout.screen_browse, host.contentFrame, false)

    private val state = StateView(root)
    private val backdrop: ImageView = root.findViewById(R.id.browse_backdrop)
    private val info: View = root.findViewById(R.id.browse_info)
    private val title: TextView = root.findViewById(R.id.browse_title)
    private val meta: TextView = root.findViewById(R.id.browse_meta)
    private val desc: TextView = root.findViewById(R.id.browse_desc)
    // The layout manager has to be set before anything is inflated against this list.
    private val list: RecyclerView = root.findViewById<RecyclerView>(R.id.browse_rails).also { it.layoutManager = TopSnapLayoutManager(host) }
    private val controls: View = host.layoutInflater.inflate(R.layout.view_browse_controls, list, false)
    private val sortButton: TextView = controls.findViewById(R.id.ctl_sort)
    private val watchedButton: TextView = controls.findViewById(R.id.ctl_watched)
    private val adapter = RailAdapter(this, host.lifecycleScope, header = controls)

    private val isMovies = kind == Kind.MOVIE
    private val noun = if (isMovies) "movies" else "shows"
    private var loading = false
    private var loaded = false
    private var movies: Map<String, Movie> = emptyMap()
    private var shows: Map<String, Show> = emptyMap()
    private var categoryRails: List<Rail> = emptyList()
    private var myListSignature = ""
    private var shownKey: String? = null
    private var detailJob: Job? = null
    private var backdropUrl: String? = null

    private var builtVersion = -1

    init {
        watchedButton.isVisible = kind == Kind.MOVIE
        sortButton.setOnClickListener { chooseSort() }
        watchedButton.setOnClickListener {
            Prefs.setHideWatched(kind, !Prefs.hideWatched(kind))
            renderControls()
            rebuild()
        }
        controls.findViewById<View>(R.id.ctl_edit).setOnClickListener { ArrangeActivity.categories(host, kind) }
        renderControls()
        list.adapter = adapter
        list.itemAnimator = null
        list.setItemViewCacheSize(4)
        info.isInvisible = true
    }

    override fun onShown() {
        if (!loaded && !loading) load(false) else if (!rebuildIfArranged()) refreshMyList()
    }

    override fun onResume() {
        if (loaded && host.isCurrent(this) && !rebuildIfArranged()) refreshMyList()
    }

    private fun renderControls() {
        sortButton.text = "Sort: ${Arrange.sortName(Prefs.sortMode(kind))}"
        watchedButton.text = if (Prefs.hideWatched(kind)) "Watched: hidden" else "Watched: shown"
    }

    private fun chooseSort() {
        val modes = Arrange.SORT_NAMES
        val current = modes.indexOfFirst { it.first == Prefs.sortMode(kind) }.coerceAtLeast(0)
        AlertDialog.Builder(host)
            .setTitle("Sort $noun")
            .setSingleChoiceItems(modes.map { it.second }.toTypedArray(), current) { d, which ->
                Prefs.setSortMode(kind, modes[which].first)
                renderControls()
                rebuild()
                d.dismiss()
            }
            .show()
    }

    private fun rebuildIfArranged(): Boolean {
        if (!loaded || builtVersion == Prefs.arrangeVersion) return false
        rebuild()
        return true
    }

    /** Re-sorts and re-filters the rows from the lists already in memory. */
    private fun rebuild() {
        host.lifecycleScope.launch {
            val rails = buildRails() ?: return@launch
            categoryRails = rails
            submit(keepFocus = true)
        }
    }

    private suspend fun buildRails(): List<Rail>? {
        builtVersion = Prefs.arrangeVersion
        return if (isMovies) {
            val s = Library.movieSection ?: return null
            withContext(Dispatchers.Default) {
                movies = s.items.associateBy { it.id.toString() }
                val out = ArrayList<Rail>()
                val visible = Arrange.visible(Kind.MOVIE, s) { it.categoryId }
                val hideWatched = Prefs.hideWatched(Kind.MOVIE)
                val latest = visible.asSequence()
                    .filter { !hideWatched || !Prefs.isWatched("MOVIE:${it.id}") }
                    .sortedByDescending { it.added }.take(40).toList()
                if (latest.isNotEmpty() && latest.first().added > 0) {
                    out += Rail("new", "Recently added", latest.map { Card(SavedItem.of(it), CardStyle.POSTER) })
                }
                Arrange.categories(Kind.MOVIE, s).forEach { c ->
                    val items = Arrange.sortMovies(s.itemsFor(c.id))
                    if (items.isNotEmpty()) out += Rail("c:${c.id}", c.name, items.map { Card(SavedItem.of(it), CardStyle.POSTER) })
                }
                out
            }
        } else {
            val s = Library.seriesSection ?: return null
            withContext(Dispatchers.Default) {
                shows = s.items.associateBy { it.id.toString() }
                val out = ArrayList<Rail>()
                val latest = Arrange.visible(Kind.SERIES, s) { it.categoryId }.sortedByDescending { it.added }.take(40)
                if (latest.isNotEmpty() && latest.first().added > 0) {
                    out += Rail("new", "Recently updated", latest.map { Card(SavedItem.of(it), CardStyle.POSTER) })
                }
                Arrange.categories(Kind.SERIES, s).forEach { c ->
                    val items = Arrange.sortShows(s.itemsFor(c.id))
                    if (items.isNotEmpty()) out += Rail("c:${c.id}", c.name, items.map { Card(SavedItem.of(it), CardStyle.POSTER) })
                }
                out
            }
        }
    }

    override fun focusContent(): Boolean {
        if (state.isShowingRetry) return state.retry.requestFocus()
        if (adapter.rails.isEmpty()) return false
        list.focusRail(0, 0)
        return true
    }

    private fun load(force: Boolean) {
        loading = true
        list.isInvisible = true
        state.loading("Loading $noun…")
        host.lifecycleScope.launch {
            try {
                if (isMovies) Library.movies(host, force) else Library.series(host, force)
                val rails = buildRails().orEmpty()
                categoryRails = rails
                loaded = true
                if (rails.isEmpty()) {
                    state.error("No $noun came back from your provider. It may be busy; try again in a minute.") { load(true) }
                    return@launch
                }
                state.hide()
                list.isVisible = true
                submit(keepFocus = false)
                rails.firstOrNull()?.cards?.firstOrNull()?.let { describe(it.item, immediate = true) }
                if (host.isCurrent(this@BrowseScreen) && !host.tabsHaveFocus() && root.findFocus() == null) focusContent()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.error(friendlyError(e)) { load(true) }
            } finally {
                loading = false
            }
        }
    }

    private fun myListRail(): Rail? {
        val mine = Prefs.favoritesOf(kind)
        if (mine.isEmpty()) return null
        return Rail("mine", "My List", mine.map { Card(it, CardStyle.POSTER) })
    }

    private fun submit(keepFocus: Boolean) {
        val chip = if (keepFocus) controls.findFocus() else null
        if (chip != null) {
            submitRows(keepFocus = false)
            list.post { chip.requestFocus() }
            return
        }
        submitRows(keepFocus)
    }

    private fun submitRows(keepFocus: Boolean) {
        val mine = myListRail()
        myListSignature = mine?.cards?.joinToString(",") { it.item.key }.orEmpty()
        val spot = if (keepFocus) adapter.focusedSpot(list) else null
        val all = listOfNotNull(mine) + categoryRails
        adapter.submit(all)
        if (spot != null) list.post { adapter.restoreFocus(list, spot, fallbackRow = 0) }
    }

    private fun refreshMyList() {
        val now = Prefs.favoritesOf(kind).joinToString(",") { it.key }
        if (now != myListSignature) submit(keepFocus = true)
    }

    // ---- the header ----

    private fun describe(item: SavedItem, immediate: Boolean = false) {
        if (item.key == shownKey) return
        shownKey = item.key
        info.isVisible = true
        title.text = item.title
        detailJob?.cancel()
        if (isMovies) {
            val m = movies[item.id]
            val cached = Details.cachedMovie(item.id)
            if (cached != null) {
                showMovieDetails(item, cached)
                return
            }
            meta.text = m?.rating?.let { "★ $it" } ?: ""
            desc.text = ""
            setBackdrop(null)
            detailJob = host.lifecycleScope.launch {
                if (!immediate) delay(450)
                val d = Details.movieOrNull(item.id) ?: return@launch
                if (shownKey == item.key) showMovieDetails(item, d)
            }
        } else {
            val s = shows[item.id]
            meta.text = listOfNotNull(s?.year, s?.genre, s?.rating?.let { "★ $it" }).joinToString("  ·  ")
            desc.text = s?.plot.orEmpty()
            setBackdrop(s?.backdrop ?: s?.cover ?: item.image)
        }
    }

    private fun showMovieDetails(item: SavedItem, d: com.tchabra.couchtv.data.Xtream.MovieDetails) {
        meta.text = listOfNotNull(d.year, d.genre, d.rating?.let { "★ $it" }).joinToString("  ·  ")
        desc.text = d.plot.orEmpty()
        setBackdrop(d.backdrop ?: d.image ?: item.image)
    }

    private fun setBackdrop(url: String?) {
        if (url == backdropUrl) return
        backdropUrl = url
        if (url == null) {
            backdrop.animate().alpha(0f).setDuration(150).start()
        } else {
            backdrop.load(url) {
                crossfade(true)
                listener(onSuccess = { _, _ -> backdrop.animate().alpha(0.9f).setDuration(200).start() })
            }
        }
    }

    // ---- cards ----

    override fun onCardFocus(card: Card, rail: Rail?, index: Int) {
        describe(card.item)
    }

    override fun onCardClick(card: Card, rail: Rail?, index: Int) {
        if (isMovies) MovieActivity.open(host, card.item) else SeriesActivity.open(host, card.item)
    }

    override fun onCardMenu(card: Card, rail: Rail?, index: Int) {
        val added = Prefs.toggleFavorite(card.item)
        host.toast(if (added) "Added ${card.item.title} to My List" else "Removed ${card.item.title} from My List")
        submit(keepFocus = true)
    }
}
