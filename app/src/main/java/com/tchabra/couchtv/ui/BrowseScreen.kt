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
import com.tchabra.couchtv.data.Moods
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Titles
import com.tchabra.couchtv.data.Tmdb
import com.tchabra.couchtv.data.Show
import com.tchabra.couchtv.util.dp
import com.tchabra.couchtv.util.friendlyError
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.async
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
    private val moodsBox: android.widget.LinearLayout = controls.findViewById(R.id.ctl_moods)
    private val moodChips = ArrayList<Pair<String, TextView>>()
    private var mood: String? = null
    private var moodRail: Rail? = null
    private var moodJob: Job? = null
    private val adapter = RailAdapter(this, host.lifecycleScope, header = controls)

    private val isMovies = kind == Kind.MOVIE
    private val noun = if (isMovies) "movies" else "shows"
    private var loading = false
    private var loaded = false
    private var movies: Map<String, Movie> = emptyMap()
    private var shows: Map<String, Show> = emptyMap()
    private var categoryRails: List<Rail> = emptyList()
    private var smartRails: List<Rail> = emptyList()
    private var smartJob: Job? = null
    private var smartTried = false
    private var shownItem: SavedItem? = null
    private var myListSignature = ""
    private var shownKey: String? = null
    private var detailJob: Job? = null
    private var backdropUrl: String? = null

    private var builtVersion = -1
    private var builtFrom: Any? = null

    init {
        watchedButton.isVisible = kind == Kind.MOVIE
        sortButton.setOnClickListener { chooseSort() }
        watchedButton.setOnClickListener {
            Prefs.setHideWatched(kind, !Prefs.hideWatched(kind))
            renderControls()
            rebuild()
        }
        controls.findViewById<View>(R.id.ctl_edit).setOnClickListener { ArrangeActivity.categories(host, kind) }
        if (kind == Kind.MOVIE) {
            controls.findViewById<View>(R.id.ctl_surprise).apply {
                isVisible = true
                setOnClickListener { SurpriseActivity.open(host) }
            }
            controls.findViewById<View>(R.id.ctl_moods_scroll).isVisible = true
            buildMoodChips()
        }
        renderControls()
        list.adapter = adapter
        list.itemAnimator = null
        list.setItemViewCacheSize(4)
        info.isInvisible = true

    }

    // Better pictures arrive after the first draw: redraw the header only when the focused title's picture arrives.
    private var shownArt: String? = null
    private val artArrived: () -> Unit = {
        if (host.isCurrent(this)) {
            shownItem?.let { item ->
                val art = Tmdb.artFor(item)
                val key = art?.let { "${it.id}" }
                if (key != null && key != shownArt) {
                    shownArt = key
                    applyArt(item, art)
                }
            }
            if (loaded && !smartTried && Tmdb.enabled) loadSmart()
        }
    }

    /** Puts TMDB's picture, rating and description in the header, keeping what the provider sent otherwise. */
    private fun applyArt(item: SavedItem, art: Tmdb.Brief) {
        art.overview?.let { desc.text = it }
        Tmdb.img(art.backdrop, "w1280")?.let { setBackdrop(it) }
        if (art.rating != null && !meta.text.contains("★")) meta.text = listOf(meta.text.toString(), "★ ${art.rating}").filter { it.isNotBlank() }.joinToString("  ·  ")
    }

    override fun onShown() {
        Tmdb.addListener(artArrived)
        artArrived()
        // "Under 100 min" needs TMDB, which may have been switched on since.
        if (kind == Kind.MOVIE && moodChips.size != Moods.available().size) buildMoodChips()
        if (!loaded && !loading) load(false) else if (!rebuildIfArranged()) refreshMyList()
    }

    override fun onResume() {
        if (host.isCurrent(this)) {
            Tmdb.addListener(artArrived)
            artArrived()
        }
        if (loaded && host.isCurrent(this) && !rebuildIfArranged()) {
            refreshMyList()
            refreshMood()
        }
    }

    override fun onPause() = Tmdb.removeListener(artArrived)

    override fun onHidden() = Tmdb.removeListener(artArrived)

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
        if (!loaded || (builtVersion == Prefs.arrangeVersion && builtFrom === (if (isMovies) Library.movieSection else Library.seriesSection))) return false
        rebuild()
        return true
    }

    /** Re-sorts and re-filters the rows from the lists already in memory. */
    private fun rebuild() {
        host.lifecycleScope.launch {
            val rails = buildRails() ?: return@launch
            categoryRails = rails
            submit(keepFocus = true)
            loadSmart()
            refreshMood()
        }
    }

    private suspend fun buildRails(): List<Rail>? {
        builtVersion = Prefs.arrangeVersion
        builtFrom = if (isMovies) Library.movieSection else Library.seriesSection
        return if (isMovies) {
            val s = Library.movieSection ?: return null
            withContext(Dispatchers.Default) {
                movies = s.items.associateBy { it.id.toString() }
                val out = ArrayList<Rail>()
                val visible = Arrange.visible(Kind.MOVIE, s) { it.categoryId }
                val hideWatched = Prefs.hideWatched(Kind.MOVIE)
                // Watched in any copy counts as watched.
                val watchedKeys = if (hideWatched) Prefs.watchedMovieIds().let { seen -> s.items.filter { it.id in seen }.map { Titles.movieKey(it) }.toHashSet() } else emptySet()
                fun unwatched(list: List<Movie>) = if (watchedKeys.isEmpty()) list else list.filter { Titles.movieKey(it) !in watchedKeys }
                val latest = unwatched(Titles.oneEach(visible.sortedByDescending { it.added }.take(80))).take(40)
                if (latest.isNotEmpty() && latest.first().added > 0) {
                    out += Rail("new", "Recently added", latest.map { poster(SavedItem.of(it)) })
                }
                Arrange.categories(Kind.MOVIE, s).forEach { c ->
                    // One card per movie: the provider's extra copies (4K, other languages) are picked on its page.
                    val items = unwatched(Titles.oneEach(Arrange.sortMovies(s.itemsFor(c.id))))
                    if (items.isNotEmpty()) out += Rail("c:${c.id}", c.name, items.map { poster(SavedItem.of(it)) })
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
                    out += Rail("new", "Recently updated", latest.map { poster(SavedItem.of(it)) })
                }
                Arrange.categories(Kind.SERIES, s).forEach { c ->
                    val items = Arrange.sortShows(s.itemsFor(c.id))
                    if (items.isNotEmpty()) out += Rail("c:${c.id}", c.name, items.map { poster(SavedItem.of(it)) })
                }
                out
            }
        }
    }

    // ---- In the mood for… ----

    private fun buildMoodChips() {
        moodChips.forEach { moodsBox.removeView(it.second) }
        moodChips.clear()
        Moods.available().forEach { m ->
            val chip = TextView(host, null, 0, R.style.Chip).apply {
                text = m.label
                layoutParams = android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, host.dp(32)).apply { marginEnd = host.dp(8) }
                isSelected = m.id == mood
                setOnClickListener { pickMood(if (mood == m.id) null else m.id) }
            }
            moodChips += m.id to chip
            moodsBox.addView(chip)
        }
    }

    private fun pickMood(id: String?) {
        mood = id
        moodChips.forEach { (mid, chip) -> chip.isSelected = mid == id }
        moodJob?.cancel()
        if (id == null) {
            moodRail = null
            submit(keepFocus = true)
            return
        }
        val m = Moods.ALL.firstOrNull { it.id == id } ?: return
        val began = android.os.SystemClock.elapsedRealtime()
        moodJob = host.lifecycleScope.launch {
            val rail = moodRailFor(m)
            android.util.Log.i("CouchTV", "mood $id in ${android.os.SystemClock.elapsedRealtime() - began} ms")
            if (mood != id) return@launch
            // Only move the remote if it's still on the moods: they may have gone on to something else meanwhile.
            val follow = host.isCurrent(this@BrowseScreen) && moodsBox.hasFocus()
            moodRail = rail
            if (rail == null) {
                mood = null
                moodChips.forEach { (_, chip) -> chip.isSelected = false }
                submit(keepFocus = true)
                if (host.isCurrent(this@BrowseScreen)) host.toast("Nothing in your library for ${m.label} yet")
            } else if (follow) {
                submitRows(keepFocus = false)
                // Straight to the picks; Up goes back to the moods.
                list.post { list.focusRail(0, 0) }
            } else {
                submit(keepFocus = true)
            }
        }
    }

    /** The mood row follows hidden categories and finished movies too; the rows only change if it did. */
    private fun refreshMood() {
        val id = mood ?: return
        if (moodRail == null) return // Still being picked.
        val m = Moods.ALL.firstOrNull { it.id == id } ?: return
        moodJob?.cancel()
        moodJob = host.lifecycleScope.launch {
            val rail = moodRailFor(m)
            if (mood != id) return@launch
            if (rail?.cards?.map { it.item.key } == moodRail?.cards?.map { it.item.key }) return@launch
            moodRail = rail
            if (rail == null) {
                mood = null
                moodChips.forEach { (_, chip) -> chip.isSelected = false }
            }
            submit(keepFocus = true)
        }
    }

    private suspend fun moodRailFor(m: Moods.Mood): Rail? {
        val s = Library.movieSection ?: return null
        val picks = Moods.pick(m, s)
        return if (picks.isEmpty()) null else Rail("mood", "${m.label} · from your library", picks.map { poster(SavedItem.of(it)) })
    }

    private fun poster(item: SavedItem, rank: Int = 0) = Card(item, CardStyle.POSTER, title = Titles.title(item.title), badge = Titles.badge(item.title), rank = rank)

    /** Popular this week (top 10), Because you watched and Top rated: TMDB's lists, limited to what's in the library. */
    private fun loadSmart() {
        smartJob?.cancel()
        if (!Tmdb.enabled) {
            if (smartRails.isNotEmpty()) {
                smartRails = emptyList()
                submit(keepFocus = true)
            }
            return
        }
        smartTried = true
        smartJob = host.lifecycleScope.launch {
            val tk = if (isMovies) "movie" else "tv"
            val trendingLater = async { Tmdb.list(tk, "trending") }
            val topLater = async { Tmdb.list(tk, "top_rated") }
            val seedItem = Prefs.continueWatching().map { it.item }.firstOrNull { if (isMovies) it.kind == Kind.MOVIE else it.kind == Kind.EPISODE || it.kind == Kind.SERIES }
                ?.let { if (it.kind == Kind.EPISODE) SavedItem(Kind.SERIES, it.parentId ?: "", it.subtitle ?: it.title, it.image) else it }
            val seed = seedItem?.let { Tmdb.artFor(it) }
            val like = seed?.let { Tmdb.similar(tk, it.id) }.orEmpty()
            val trending = trendingLater.await()
            val top = topLater.await()
            val rails = withContext(Dispatchers.Default) {
                val out = ArrayList<Rail>()
                if (isMovies) {
                    val s = Library.movieSection ?: return@withContext out
                    val visible = Titles.oneEach(Arrange.visible(Kind.MOVIE, s) { it.categoryId })
                    val find = Tmdb.libraryIndex(visible, { it.name }, { it.tmdb }, { it.year })
                    fun pick(list: List<Tmdb.Brief>, n: Int) = list.mapNotNull { find(it) }.distinctBy { it.id }.take(n).map { SavedItem.of(it) }
                    pick(trending, 10).takeIf { it.size >= 3 }?.let { l -> out += Rail("popular", "Popular this week · in your library", l.mapIndexed { i, it -> poster(it, i + 1) }) }
                    pick(like, 20).filter { it.id != seedItem?.id }.takeIf { it.size >= 3 }?.let { l -> out += Rail("like", "Because you watched ${Titles.title(seedItem!!.title)}", l.map { poster(it) }) }
                    pick(top, 30).takeIf { it.size >= 3 }?.let { l -> out += Rail("top", "Top rated", l.map { poster(it) }) }
                } else {
                    val s = Library.seriesSection ?: return@withContext out
                    val visible = Arrange.visible(Kind.SERIES, s) { it.categoryId }
                    val find = Tmdb.libraryIndex(visible, { it.name }, { it.tmdb }, { it.year?.toIntOrNull() ?: 0 })
                    fun pick(list: List<Tmdb.Brief>, n: Int) = list.mapNotNull { find(it) }.distinctBy { it.id }.take(n).map { SavedItem.of(it) }
                    pick(trending, 10).takeIf { it.size >= 3 }?.let { l -> out += Rail("popular", "Popular this week · in your library", l.mapIndexed { i, it -> poster(it, i + 1) }) }
                    pick(like, 20).filter { it.id != seedItem?.id }.takeIf { it.size >= 3 }?.let { l -> out += Rail("like", "Because you watched ${Titles.title(seedItem!!.title)}", l.map { poster(it) }) }
                    pick(top, 30).takeIf { it.size >= 3 }?.let { l -> out += Rail("top", "Top rated", l.map { poster(it) }) }
                }
                out
            }
            val changed = rails.joinToString { it.id + it.cards.size } != smartRails.joinToString { it.id + it.cards.size }
            smartRails = rails
            if (changed) submit(keepFocus = true)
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
                loadSmart()
                if (isMovies) Library.movieSection?.let { Moods.warm(it) }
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
        return Rail("mine", "My List", mine.map { poster(it) })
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
        val all = listOfNotNull(moodRail, mine) + smartRails + categoryRails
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
        shownItem = item
        shownArt = Tmdb.artFor(item)?.id?.toString()
        info.isVisible = true
        title.text = Titles.title(item.title)
        val art = Tmdb.artFor(item)
        detailJob?.cancel()
        if (isMovies) {
            val m = movies[item.id]
            val cached = Details.cachedMovie(item.id)
            if (cached != null) {
                showMovieDetails(item, cached)
                return
            }
            meta.text = listOfNotNull((art?.year ?: m?.year)?.takeIf { it > 0 }?.toString(), (art?.rating?.toString() ?: m?.rating)?.let { "★ $it" }, Titles.badge(item.title)).joinToString("  ·  ")
            desc.text = art?.overview.orEmpty()
            setBackdrop(Tmdb.img(art?.backdrop, "w1280"))
            detailJob = host.lifecycleScope.launch {
                if (!immediate) delay(450)
                val d = Details.movieOrNull(item.id) ?: return@launch
                if (shownKey == item.key) showMovieDetails(item, d)
            }
        } else {
            val s = shows[item.id]
            meta.text = listOfNotNull(s?.year, s?.genre, (art?.rating?.toString() ?: s?.rating)?.let { "★ $it" }).joinToString("  ·  ")
            desc.text = art?.overview ?: s?.plot.orEmpty()
            setBackdrop(Tmdb.img(art?.backdrop, "w1280") ?: s?.backdrop ?: s?.cover ?: item.image)
        }
    }

    private fun showMovieDetails(item: SavedItem, d: com.tchabra.couchtv.data.Xtream.MovieDetails) {
        val art = Tmdb.artFor(item)
        meta.text = listOfNotNull(art?.year?.takeIf { it > 0 }?.toString() ?: d.year, d.genre, (art?.rating?.toString() ?: d.rating)?.let { "★ $it" }, Titles.badge(item.title)).joinToString("  ·  ")
        desc.text = art?.overview ?: d.plot.orEmpty()
        setBackdrop(Tmdb.img(art?.backdrop, "w1280") ?: d.backdrop ?: d.image ?: item.image)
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
