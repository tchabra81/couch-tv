package com.tchabra.couchtv.ui

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Arrange
import com.tchabra.couchtv.data.Details
import com.tchabra.couchtv.data.Sports
import com.tchabra.couchtv.data.GameChannel
import com.tchabra.couchtv.data.Game
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.Movie
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Show
import com.tchabra.couchtv.util.dp
import com.tchabra.couchtv.util.minutesLeft
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HomeScreen(host: MainActivity) : Screen(host), CardActions, GameAdapter.Listener {
    override val root: View = host.layoutInflater.inflate(R.layout.screen_home, host.contentFrame, false)

    private val scroll: HomeScrollView = root.findViewById(R.id.home_scroll)
    private val hero: View = root.findViewById(R.id.hero)
    private val heroImage: ImageView = root.findViewById(R.id.hero_image)
    private val eyebrow: TextView = root.findViewById(R.id.hero_eyebrow)
    private val title: TextView = root.findViewById(R.id.hero_title)
    private val meta: TextView = root.findViewById(R.id.hero_meta)
    private val desc: TextView = root.findViewById(R.id.hero_desc)
    private val primary: TextView = root.findViewById(R.id.hero_primary)
    private val secondary: TextView = root.findViewById(R.id.hero_secondary)
    private val heroProgress: ProgressBar = root.findViewById(R.id.hero_progress)
    private val heroProgressText: TextView = root.findViewById(R.id.hero_progress_text)
    private val railsBox: LinearLayout = root.findViewById(R.id.home_rails)
    private val state = StateView(root)

    private var latestMovies: List<Movie>? = null
    private var latestShows: List<Show>? = null
    private var libraryLoaded = false
    private var libraryFailed = false
    private var loadJob: Job? = null
    private var heroJob: Job? = null
    private var heroKey: String? = null
    private var railSignature: String? = null
    private var rails: List<Rail> = emptyList()
    private var wantsFocus = false

    // "Games on now": its own row at the top, updated in place as scores change.
    private val gamesRow: View = host.layoutInflater.inflate(R.layout.item_rail, railsBox, false).also {
        it.tag = "games"
        it.findViewById<TextView>(R.id.rail_title).text = "Games on now"
    }
    private val gamesList: RecyclerView = gamesRow.findViewById(R.id.rail_list)
    private val gameAdapter = GameAdapter(this)
    private var gameMatches: Map<String, List<GameChannel>> = emptyMap()
    private var gamesJob: Job? = null
    private var gamesTick: Job? = null

    init {
        gamesList.layoutManager = LinearLayoutManager(host, LinearLayoutManager.HORIZONTAL, false)
        gamesList.itemAnimator = null
        gamesList.adapter = gameAdapter
        scroll.setOnScrollChangeListener { _, _, y, _, _ ->
            if (host.isCurrent(this)) host.showTopbar(y < host.dp(40))
        }
        val toTop = View.OnFocusChangeListener { _, hasFocus -> if (hasFocus) scroll.smoothScrollTo(0, 0) }
        primary.onFocusChangeListener = toTop
        secondary.onFocusChangeListener = toTop
        hero.isVisible = false
    }

    override fun onShown() {
        refresh()
        if (!libraryLoaded && loadJob?.isActive != true) load()
        startGames()
    }

    override fun onResume() {
        if (host.isCurrent(this)) {
            refresh()
            startGames()
        }
    }

    override fun onPause() {
        gamesTick?.cancel()
    }

    override fun onHidden() {
        gamesTick?.cancel()
    }

    // ---- games on now ----

    private fun startGames() {
        gamesTick?.cancel()
        if (Prefs.leagues().isEmpty() && Prefs.myTeams().isEmpty()) {
            showGames(emptyList())
            return
        }
        gamesTick = host.lifecycleScope.launch {
            while (isActive) {
                loadGames()
                delay(60_000)
            }
        }
    }

    private suspend fun loadGames() {
        val leagues = Prefs.leagues() + Prefs.myTeams().map { it.first.substringBefore(':') }
        val games = try {
            Sports.onNow(Sports.games(leagues))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return
        }
        if (games.isEmpty()) {
            showGames(emptyList())
            return
        }
        showGames(games)
        val live = try {
            Library.live(host)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return
        gameMatches = GameActions.matchAll(games, live)
        showGames(games)
    }

    private fun showGames(games: List<Game>) {
        val list = games.take(16)
        gameAdapter.submit(list, gameMatches)
        val attached = gamesRow.parent === railsBox
        if (list.isEmpty() && attached) {
            val hadFocus = gamesRow.hasFocus()
            railsBox.removeView(gamesRow)
            if (hadFocus) focusContent()
        } else if (list.isNotEmpty() && !attached) {
            (gamesRow.parent as? ViewGroup)?.removeView(gamesRow)
            railsBox.addView(gamesRow, 0)
            state.hide()
        }
    }

    override fun onGameClick(game: Game, index: Int) {
        GameActions.watch(host, game, gameMatches, gameAdapter.games)
    }

    override fun onGameMenu(game: Game, index: Int) {
        GameActions.menu(host, game, gameMatches) { gameAdapter.notifyDataSetChanged() }
    }

    override fun onGameFocus(game: Game, index: Int) {
        scrollToRow(gamesRow)
    }

    override fun focusContent(): Boolean {
        if (primary.isVisible && hero.isVisible) {
            scroll.scrollTo(0, 0)
            return primary.requestFocus()
        }
        val first = railsBox.getChildAt(0)?.findViewById<RecyclerView>(R.id.rail_list)
        if (first != null) {
            first.focusCard(0)
            return true
        }
        wantsFocus = true
        return false
    }

    // ---- loading ----

    private fun load() {
        libraryFailed = false
        loadJob = host.lifecycleScope.launch {
            val movies = async { quietly { Library.movies(host) } }
            val shows = async { quietly { Library.series(host) } }
            val m = movies.await()
            val s = shows.await()
            withContext(Dispatchers.Default) {
                latestMovies = m?.let { Arrange.visible(Kind.MOVIE, it) { x -> x.categoryId } }?.sortedByDescending { it.added }?.take(30)
                latestShows = s?.let { Arrange.visible(Kind.SERIES, it) { x -> x.categoryId } }?.sortedByDescending { it.added }?.take(30)
            }
            libraryLoaded = m != null || s != null
            libraryFailed = !libraryLoaded
            refresh()
        }
    }

    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun refresh() {
        val cont = Prefs.continueWatching()
        renderHero(cont)
        renderRails(buildRails(cont))
        val empty = !hero.isVisible && rails.isEmpty() && gameAdapter.itemCount == 0
        when {
            !empty -> state.hide()
            loadJob?.isActive == true -> state.loading("Loading your library…")
            libraryFailed -> state.error("Couldn't load movies and shows.") {
                load()
                refresh()
            }
            else -> state.message("Nothing here yet. Open Live TV to start watching.")
        }
        if (wantsFocus && !empty && host.isCurrent(this) && (host.tabsHaveFocus() || root.findFocus() == null)) {
            wantsFocus = false
            focusContent()
        }
    }

    // ---- hero ----

    private fun renderHero(cont: List<Prefs.Resume>) {
        val resume = cont.firstOrNull { it.item.kind == Kind.MOVIE || it.item.kind == Kind.EPISODE }
        when {
            resume != null -> resumeHero(resume)
            latestMovies?.firstOrNull { it.icon != null } != null ->
                movieHero(latestMovies!!.first { it.icon != null })
            latestShows?.firstOrNull { it.cover != null } != null ->
                showHero(latestShows!!.first { it.cover != null })
            else -> {
                heroKey = null
                hero.isVisible = false
            }
        }
    }

    private fun setHero(
        key: String,
        eyebrowText: String,
        titleText: String,
        metaText: String,
        descText: String?,
        image: String?,
        primaryText: String,
        secondaryText: String?
    ): Boolean {
        val changed = key != heroKey
        heroKey = key
        hero.isVisible = true
        eyebrow.text = eyebrowText
        title.text = titleText
        if (changed || meta.text.isNullOrBlank()) meta.text = metaText
        if (changed || !descText.isNullOrBlank()) desc.text = descText.orEmpty()
        primary.text = primaryText
        secondary.isVisible = secondaryText != null
        secondary.text = secondaryText
        if (changed) {
            heroImage.setImageDrawable(null)
            image?.let { heroImage.load(it) { crossfade(true) } }
        }
        return changed
    }

    private fun resumeHero(r: Prefs.Resume) {
        val item = r.item
        val left = minutesLeft(r.posMs, r.durMs)
        val pct = if (r.durMs > 0) (r.posMs * 100 / r.durMs).toInt() else 0
        heroProgress.isVisible = true
        heroProgress.progress = pct
        heroProgressText.text = left
        heroProgressText.isVisible = true
        if (item.kind == Kind.EPISODE) {
            val showId = item.parentId
            val showName = item.subtitle ?: item.title
            val label = item.label?.let { " · $it" } ?: ""
            val changed = setHero(
                item.key, "CONTINUE WATCHING$label", showName, item.title, null,
                Details.cachedSeries(showId ?: "")?.backdrop ?: item.image, "Resume", "More info"
            )
            primary.setOnClickListener { Playback.resume(host, item) }
            secondary.setOnClickListener {
                if (showId != null) {
                    SeriesActivity.open(host, SavedItem(Kind.SERIES, showId, showName, item.image))
                }
            }
            if (changed && showId != null) {
                heroJob?.cancel()
                heroJob = host.lifecycleScope.launch {
                    val d = Details.seriesOrNull(showId) ?: return@launch
                    if (heroKey != item.key) return@launch
                    val seasons = d.seasons.size.takeIf { it > 0 }?.let { if (it == 1) "1 Season" else "$it Seasons" }
                    meta.text = listOfNotNull(d.year, d.genre, seasons).joinToString("  ·  ").ifBlank { item.title }
                    desc.text = d.plot.orEmpty()
                    d.backdrop?.let { heroImage.load(it) { crossfade(true) } }
                }
            }
        } else {
            val changed = setHero(
                item.key, "CONTINUE WATCHING", item.title, "Movie", null,
                Details.cachedMovie(item.id)?.backdrop, "Resume", "More info"
            )
            primary.setOnClickListener { Playback.resume(host, item) }
            secondary.setOnClickListener { MovieActivity.open(host, item) }
            if (changed) loadMovieExtras(item)
        }
    }

    private fun movieHero(m: Movie) {
        val item = SavedItem.of(m)
        heroProgress.isVisible = false
        heroProgressText.isVisible = false
        val changed = setHero(
            item.key, "NEW TO WATCH", m.name, m.rating?.let { "★ $it" } ?: "Movie", null,
            Details.cachedMovie(item.id)?.backdrop, "Play", "More info"
        )
        primary.setOnClickListener { Playback.resume(host, item) }
        secondary.setOnClickListener { MovieActivity.open(host, item) }
        if (changed) loadMovieExtras(item)
    }

    /** Fills in the plot, details line and wide picture once the provider sends them. */
    private fun loadMovieExtras(item: SavedItem) {
        heroJob?.cancel()
        heroJob = host.lifecycleScope.launch {
            val d = Details.movieOrNull(item.id)
            if (heroKey != item.key) return@launch
            if (d == null) {
                item.image?.let { heroImage.load(it) { crossfade(true) } }
                return@launch
            }
            meta.text = listOfNotNull(d.year, d.genre, MovieActivity.shortDuration(d.duration), d.rating?.let { "★ $it" })
                .joinToString("  ·  ").ifBlank { "Movie" }
            desc.text = d.plot.orEmpty()
            (d.backdrop ?: d.image ?: item.image)?.let { heroImage.load(it) { crossfade(true) } }
        }
    }

    private fun showHero(s: Show) {
        val item = SavedItem.of(s)
        heroProgress.isVisible = false
        heroProgressText.isVisible = false
        val inList = Prefs.isFavorite(item.key)
        setHero(
            item.key, "NEW EPISODES", s.name,
            listOfNotNull(s.year, s.genre, s.rating?.let { "★ $it" }).joinToString("  ·  ").ifBlank { "Show" },
            s.plot, s.backdrop ?: s.cover, "Watch now", if (inList) "In My List" else "Add to My List"
        )
        primary.setOnClickListener { SeriesActivity.open(host, item) }
        secondary.setOnClickListener {
            val added = Prefs.toggleFavorite(item)
            secondary.text = if (added) "In My List" else "Add to My List"
            refresh()
        }
    }

    // ---- rows ----

    private fun buildRails(cont: List<Prefs.Resume>): List<Rail> {
        val out = ArrayList<Rail>()
        val favLive = Prefs.favoritesOf(Kind.LIVE)
        if (favLive.isNotEmpty()) {
            out += Rail("fav_live", "Live now on your favorites", favLive.map { Card(it, CardStyle.WIDE, live = true) })
        }
        if (cont.isNotEmpty()) {
            out += Rail("continue", "Continue watching", cont.map { resumeCard(it) })
        }
        val recent = Prefs.recentChannels().filter { it.id !in Prefs.hiddenChannelIds() }
        if (recent.isNotEmpty()) {
            out += Rail("recent_live", "Recently watched channels", recent.map { Card(it, CardStyle.WIDE, live = true) })
        }
        val mine = Prefs.favorites().filter { it.kind == Kind.MOVIE || it.kind == Kind.SERIES }
        if (mine.isNotEmpty()) {
            out += Rail("my_list", "My List", mine.map { Card(it, CardStyle.POSTER) })
        }
        latestMovies?.takeIf { it.isNotEmpty() }?.let { list ->
            out += Rail("new_movies", "Recently added movies", list.map { Card(SavedItem.of(it), CardStyle.POSTER) })
        }
        latestShows?.takeIf { it.isNotEmpty() }?.let { list ->
            out += Rail("new_shows", "Recently added shows", list.map { Card(SavedItem.of(it), CardStyle.POSTER) })
        }
        return out
    }

    private fun resumeCard(r: Prefs.Resume): Card {
        val item = r.item
        val pct = if (r.durMs > 0) (r.posMs * 100 / r.durMs).toInt() else 0
        val left = minutesLeft(r.posMs, r.durMs)
        return if (item.kind == Kind.EPISODE) {
            Card(
                item, CardStyle.WIDE,
                title = item.subtitle ?: item.title,
                sub = listOfNotNull(item.label, left).joinToString(" · "),
                progress = pct
            )
        } else {
            Card(item, CardStyle.WIDE, sub = left, progress = pct)
        }
    }

    private fun renderRails(list: List<Rail>) {
        val signature = list.joinToString("|") { r -> r.id + ":" + r.cards.joinToString(",") { it.item.key + it.progress } }
        if (signature == railSignature) {
            // Same rows; just let live cards pick up what's on now.
            for (i in 0 until railsBox.childCount) {
                railsBox.getChildAt(i).findViewById<RecyclerView>(R.id.rail_list)?.adapter?.notifyDataSetChanged()
            }
            return
        }
        railSignature = signature

        // Remember where the remote is, to put it back after rebuilding.
        val focused = root.findFocus()
        var focusRail: String? = null
        var focusIndex = 0
        var focusRow = 0
        for (i in 0 until railsBox.childCount) {
            val child = railsBox.getChildAt(i)
            if (focused != null && isAncestor(child, focused)) {
                focusRail = child.tag as? String
                focusRow = i
                val rv = child.findViewById<RecyclerView>(R.id.rail_list)
                rv.findContainingViewHolder(focused)?.bindingAdapterPosition?.let { focusIndex = it.coerceAtLeast(0) }
            }
        }

        rails = list
        railsBox.removeAllViews()
        if (gameAdapter.itemCount > 0) railsBox.addView(gamesRow)
        list.forEach { inflateRail(railsBox, it, this, host.lifecycleScope) }

        if (focusRail != null) {
            val target = (0 until railsBox.childCount).firstOrNull { railsBox.getChildAt(it).tag == focusRail }
                ?: focusRow.coerceAtMost(railsBox.childCount - 1)
            if (target >= 0) {
                railsBox.getChildAt(target).findViewById<RecyclerView>(R.id.rail_list)?.focusCard(focusIndex)
            } else if (primary.isVisible) {
                primary.requestFocus()
            }
        }
    }

    private fun isAncestor(parent: View, child: View): Boolean {
        var v: View? = child
        while (v != null) {
            if (v === parent) return true
            v = v.parent as? View
        }
        return false
    }

    // ---- cards ----

    override fun onCardFocus(card: Card, rail: Rail?, index: Int) {
        val id = rail?.id ?: return
        val view = (0 until railsBox.childCount).map { railsBox.getChildAt(it) }.firstOrNull { it.tag == id } ?: return
        scrollToRow(view)
    }

    private fun scrollToRow(view: View) {
        val row = railsBox.indexOfChild(view)
        if (row < 0) return
        if (row == 0) {
            scroll.smoothScrollTo(0, 0)
        } else {
            scroll.smoothScrollTo(0, (railsBox.top + view.top - host.dp(34)).coerceAtLeast(0))
        }
    }

    override fun onCardClick(card: Card, rail: Rail?, index: Int) {
        val item = card.item
        when {
            item.kind == Kind.LIVE -> {
                val channels = rail?.cards?.map { it.item } ?: listOf(item)
                Playback.playChannels(host, channels, index)
            }
            rail?.id == "continue" || item.kind == Kind.EPISODE -> Playback.resume(host, item)
            item.kind == Kind.MOVIE -> MovieActivity.open(host, item)
            item.kind == Kind.SERIES -> SeriesActivity.open(host, item)
        }
    }

    override fun onCardMenu(card: Card, rail: Rail?, index: Int) {
        val item = card.item
        if (rail?.id == "continue") {
            val name = if (item.kind == Kind.EPISODE) item.subtitle ?: item.title else item.title
            AlertDialog.Builder(host)
                .setTitle(name)
                .setItems(arrayOf("Resume", "Start over", "Remove from Continue watching")) { _, which ->
                    when (which) {
                        0 -> Playback.resume(host, item)
                        1 -> {
                            Prefs.removeProgress(item.key)
                            Playback.resume(host, item)
                        }
                        else -> {
                            Prefs.removeProgress(item.key)
                            refresh()
                        }
                    }
                }
                .show()
            return
        }
        if (item.kind == Kind.EPISODE) return
        if (item.kind == Kind.LIVE) {
            ChannelMenu.show(host, item) { refresh() }
            return
        }
        val added = Prefs.toggleFavorite(item)
        host.toast(if (added) "Added to My List" else "Removed from My List")
        refresh()
    }
}
