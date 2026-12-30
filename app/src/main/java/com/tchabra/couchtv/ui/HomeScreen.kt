package com.tchabra.couchtv.ui

import com.tchabra.couchtv.data.Moods
import com.tchabra.couchtv.data.Teams
import com.tchabra.couchtv.data.Tidy
import com.tchabra.couchtv.data.Titles
import com.tchabra.couchtv.data.Tmdb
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
    companion object {
        /** Home's rows, in their usual order: each can be moved or hidden in Settings → Edit Home. */
        val ROWS = listOf(
            "teams" to "My teams", "games" to "Games on now", "fav_live" to "Live now on your favorites", "continue" to "Continue watching",
            "recent_live" to "Recently watched channels", "my_list" to "My List", "new_movies" to "Recently added movies", "new_shows" to "Recently added shows"
        )

        fun orderedRowIds(): List<String> {
            val (order, hidden) = Prefs.homeLayout()
            val ids = ROWS.map { it.first }
            return (order.filter { it in ids } + ids.filter { it !in order }).filter { it !in hidden }
        }
    }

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
    private val surprise: TextView = root.findViewById(R.id.hero_surprise)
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
    /** Everything last handed to [renderRails], rows hidden in Edit Home included. */
    private var allRails: List<Rail> = emptyList()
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

    // "My teams": followed teams with their live score, next and last game.
    private val teamsRow: View = host.layoutInflater.inflate(R.layout.item_rail, railsBox, false).also {
        it.tag = "teams"
        it.findViewById<TextView>(R.id.rail_title).text = "My teams"
    }
    private val teamsList: RecyclerView = teamsRow.findViewById(R.id.rail_list)
    private val teamAdapter = TeamCardAdapter()
    private var teamsJob: Job? = null

    // A one-time suggestion to hide categories you'll never browse.
    private val tidyCard: View = host.layoutInflater.inflate(R.layout.view_tidy_card, railsBox, false).also { it.tag = "tidy" }
    private var tidyCount = 0

    init {
        gamesList.layoutManager = LinearLayoutManager(host, LinearLayoutManager.HORIZONTAL, false)
        gamesList.itemAnimator = null
        gamesList.adapter = gameAdapter
        teamsList.layoutManager = LinearLayoutManager(host, LinearLayoutManager.HORIZONTAL, false)
        teamsList.itemAnimator = null
        teamsList.adapter = teamAdapter
        tidyCard.findViewById<View>(R.id.tidy_review).setOnClickListener { host.startActivity(android.content.Intent(host, TidyActivity::class.java)) }
        tidyCard.findViewById<View>(R.id.tidy_later).setOnClickListener {
            Tidy.dismiss()
            tidyCount = 0
            railSignature = null
            refresh()
            focusContent()
        }

        teamAdapter.onClick = { st ->
            val g = st.live?.let { l -> Sports.cachedGames().firstOrNull { it.key == l.key } ?: l }
            if (g != null && !g.isFinal) GameActions.watch(host, g, gameMatches, gameAdapter.games)
            else host.startActivity(android.content.Intent(host, TeamsActivity::class.java))
        }
        teamAdapter.onFocus = { scrollToRow(teamsRow) }
        val tidyFocus = View.OnFocusChangeListener { _, has -> if (has) scrollToRow(tidyCard) }
        tidyCard.findViewById<View>(R.id.tidy_review).onFocusChangeListener = tidyFocus
        tidyCard.findViewById<View>(R.id.tidy_later).onFocusChangeListener = tidyFocus
        scroll.setOnScrollChangeListener { _, _, y, _, _ ->
            if (host.isCurrent(this)) host.showTopbar(y < host.dp(40))
        }
        val toTop = View.OnFocusChangeListener { _, hasFocus -> if (hasFocus && !rebuilding) scroll.smoothScrollTo(0, 0) }
        primary.onFocusChangeListener = toTop
        secondary.onFocusChangeListener = toTop
        surprise.onFocusChangeListener = toTop
        surprise.setOnClickListener { SurpriseActivity.open(host) }
        hero.isVisible = false
        Library.homeSnapshot(host)?.let { (m, s) ->
            // Categories hidden since stay hidden.
            val noMovies = Prefs.hiddenCategories(Kind.MOVIE)
            val noShows = Prefs.hiddenCategories(Kind.SERIES)
            latestMovies = m.filter { it.categoryId !in noMovies }
            latestShows = s.filter { it.categoryId !in noShows }
        }
    }

    /** The movie and show lists are on their way. */
    private var loadingLibrary = false

    /**
     * Keeps the top of Home clear. The rows tuck in under the big picture at the top; without one they'd slide up
     * under the menu. While the library loads the picture's place is kept, so nothing jumps when it arrives.
     */
    private fun placeRails() {
        if (!hero.isVisible) hero.visibility = if (loadingLibrary) View.INVISIBLE else View.GONE
        val top = host.dp(if (hero.visibility == View.GONE) 76 else -70)
        (railsBox.layoutParams as ViewGroup.MarginLayoutParams).let {
            if (it.topMargin != top) {
                it.topMargin = top
                railsBox.layoutParams = it
            }
        }
        val box = root.findViewById<View>(R.id.state)
        // The loading message shares the screen with rows that are already there: it stays above them.
        val height = if (railsBox.childCount > 0) host.dp(330) else ViewGroup.LayoutParams.MATCH_PARENT
        if (box.layoutParams.height != height) box.layoutParams = box.layoutParams.also { it.height = height }
    }

    private fun showState() {
        placeRails()
        val rows = railsBox.childCount > 0
        when {
            hero.isVisible -> state.hide()
            loadingLibrary -> state.loading("Loading your library…")
            rows -> state.hide()
            libraryFailed -> state.error("Couldn't load movies and shows.") {
                load()
                refresh()
            }
            else -> state.message("Nothing here yet. Open Live TV to start watching.")
        }
    }

    // Better pictures arrive after the first draw: redraw the top once the shown title's picture changes.
    private var heroArt: String? = null
    private val artArrived: () -> Unit = {
        val k = heroKey
        if (host.isCurrent(this) && k != null && !k.startsWith("team:")) {
            val art = Prefs.continueWatching().firstOrNull()?.item?.let { Tmdb.artFor(if (it.kind == Kind.EPISODE) SavedItem(Kind.SERIES, it.parentId ?: "", it.subtitle ?: it.title, null) else it) }
                ?: latestMovies?.firstOrNull()?.let { Tmdb.artFor(SavedItem.of(it)) }
            if (art?.backdrop != null && art.backdrop != heroArt) {
                heroArt = art.backdrop
                heroKey = null
                renderHero(Prefs.continueWatching())
            }
        }
    }

    private var arrangeSeen = Prefs.arrangeVersion

    override fun onShown() {
        Tmdb.addListener(artArrived)
        artArrived()
        // Categories hidden since (Tidy, or Edit categories): rebuild the "Recently added" rows.
        if (libraryLoaded && arrangeSeen != Prefs.arrangeVersion && loadJob?.isActive != true) {
            arrangeSeen = Prefs.arrangeVersion
            load()
        }
        // Started first, so the screen knows it's loading rather than empty.
        if (!libraryLoaded && loadJob?.isActive != true) load() else catchUp()
        refresh()
        startGames()
    }

    override fun onResume() {
        if (host.isCurrent(this)) {
            Tmdb.addListener(artArrived)
            artArrived()
            if (libraryLoaded && arrangeSeen != Prefs.arrangeVersion && loadJob?.isActive != true) {
                arrangeSeen = Prefs.arrangeVersion
                load()
            }
            catchUp()
            refresh()
            startGames()
        }
    }

    override fun onPause() {
        gamesTick?.cancel()
        Tmdb.removeListener(artArrived)
    }

    override fun onHidden() {
        gamesTick?.cancel()
        Tmdb.removeListener(artArrived)
    }

    // ---- games on now ----

    private fun startGames() {
        gamesTick?.cancel()
        if (Prefs.leagues().isEmpty() && Prefs.myTeams().isEmpty()) {
            showGames(emptyList())
            return
        }
        gamesTick = host.lifecycleScope.launch {
            var n = 0
            while (isActive) {
                loadGames()
                if (n++ % 2 == 0) loadTeams()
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
        // A followed team playing now leads Home.
        renderHero(Prefs.continueWatching())
        showState()
        teamAdapter.notifyItemRangeChanged(0, teamAdapter.itemCount)
    }

    private suspend fun loadTeams() {
        if (Prefs.myTeams().isEmpty()) {
            if (teamsRow.parent === railsBox) {
                railsBox.removeView(teamsRow)
                railSignature = signatureOf(allRails)
            }
            return
        }
        val teams = try {
            Teams.followed()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return
        }
        val statuses = teams.map { t ->
            try {
                Teams.status(t)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Teams.Status(t, null, null, null)
            }
        }
        teamAdapter.submit(statuses)
        if (teamAdapter.itemCount > 0 && teamsRow.parent !== railsBox && "teams" in orderedRowIds()) {
            placeRow("teams", teamsRow)
            showState()
        }
    }

    /** The followed team's game that's on now, if any. */
    private fun teamGame(): Game? {
        val mine = Prefs.myTeams().map { it.first }.toSet()
        if (mine.isEmpty()) return null
        return Sports.order(gameAdapter.games.filter { it.isLive && it.hasTeam(mine) }).firstOrNull()
    }

    private fun teamHero(g: Game) {
        val mine = Prefs.myTeams().map { it.first }.toSet()
        val fan = if (g.teamKey(g.home) in mine && g.teamKey(g.away) !in mine) g.home else g.away
        val chans = gameMatches[g.key].orEmpty()
        val best = chans.firstOrNull()?.channel
        heroProgress.isVisible = false
        heroProgressText.isVisible = false
        val changed = heroKey != "team:${g.key}"
        setHero(
            "team:${g.key}", "★ YOUR TEAM · ${fan.short.uppercase()} · LIVE",
            "${g.away.short} ${g.away.score} – ${g.home.score} ${g.home.short}",
            listOfNotNull(g.detail.ifBlank { null }, g.league.short, best?.let { "${it.name}${if (it.num > 0) " (Ch ${it.num})" else ""}" } ?: g.networks.joinToString(", ").ifBlank { null }).joinToString("  ·  "),
            null, null,
            if (best != null) "Watch on ${best.name}" else "Find a channel",
            if (chans.size > 1) "Other channels (${chans.size - 1})" else "More"
        )
        heroKey = "team:${g.key}"
        if (changed) heroImage.setImageDrawable(null)
        primary.setOnClickListener { GameActions.watch(host, g, gameMatches, gameAdapter.games) }
        secondary.setOnClickListener { GameActions.menu(host, g, gameMatches) { gameAdapter.refreshInPlace() } }
    }

    /** Adds a row where Edit Home puts it, leaving the others (and the remote) alone. */
    private fun placeRow(id: String, row: View) {
        if (railSignature == null) {
            renderRails(allRails.ifEmpty { buildRails(Prefs.continueWatching()) })
            return
        }
        val order = orderedRowIds()
        val at = order.indexOf(id)
        val index = (0 until railsBox.childCount).firstOrNull { order.indexOf(railsBox.getChildAt(it).tag as? String ?: "") > at } ?: railsBox.childCount
        railsBox.addView(row, index)
        railSignature = signatureOf(allRails)
    }

    private fun showGames(games: List<Game>) {
        val list = games.take(16)
        gameAdapter.submit(list, gameMatches)
        val attached = gamesRow.parent === railsBox
        if (list.isEmpty() && attached) {
            val hadFocus = gamesRow.hasFocus()
            railsBox.removeView(gamesRow)
            railSignature = signatureOf(allRails)
            showState()
            if (hadFocus) focusContent()
        } else if (list.isNotEmpty() && !attached && "games" in orderedRowIds()) {
            placeRow("games", gamesRow)
            showState()
        }
    }

    override fun onGameClick(game: Game, index: Int) {
        GameActions.watch(host, game, gameMatches, gameAdapter.games)
    }

    override fun onGameMenu(game: Game, index: Int) {
        GameActions.menu(host, game, gameMatches) { gameAdapter.refreshInPlace() }
    }

    override fun onGameFocus(game: Game, index: Int) {
        scrollToRow(gamesRow)
    }

    /** Back to the top first, or the menu would sit on whichever row had been scrolled to. */
    override fun onMenuFocused() {
        scroll.fling(0)
        scroll.scrollTo(0, 0)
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
        if (tidyCard.parent === railsBox) return tidyCard.findViewById<View>(R.id.tidy_review).requestFocus()
        wantsFocus = true
        return false
    }

    // ---- loading ----

    private fun load() {
        libraryFailed = false
        loadingLibrary = true
        loadJob = host.lifecycleScope.launch {
            val movies = async { quietly { Library.movies(host) } }
            val shows = async { quietly { Library.series(host) } }
            val m = movies.await()
            val s = shows.await()
            val (newMovies, newShows) = withContext(Dispatchers.Default) {
                // The same movie in several qualities is one card, as on the Movies screen.
                val a = m?.let { Arrange.visible(Kind.MOVIE, it) { x -> x.categoryId } }?.sortedByDescending { it.added }?.take(60)?.let { Titles.oneEach(it) }?.take(30)
                val b = s?.let { Arrange.visible(Kind.SERIES, it) { x -> x.categoryId } }?.sortedByDescending { it.added }?.take(30)
                a to b
            }
            // One list failing keeps what was there from last time.
            if (newMovies != null) latestMovies = newMovies
            if (newShows != null) latestShows = newShows
            libraryLoaded = m != null || s != null
            libraryFailed = !libraryLoaded
            loadingLibrary = false
            builtFrom = m to s
            refresh()
            if (m != null && s != null) launch(Dispatchers.IO) { Library.saveHomeSnapshot(host.applicationContext, newMovies.orEmpty(), newShows.orEmpty()) }
            // Gets the moods and the first Surprise me ready in the background.
            if (m != null) {
                Moods.warm(m)
                NextSurprise.prepare(host, wait = 2500)
            }
            refreshOld()
            // How much "Tidy your library" would hide, for the one-time suggestion.
            if (!Tidy.done()) {
                val live = quietly { Library.live(host) }
                tidyCount = withContext(Dispatchers.Default) { Tidy.find(live, m, s).filter { it.onByDefault }.sumOf { it.size } }
                if (tidyCount >= 5) {
                    tidyCard.findViewById<TextView>(R.id.tidy_text).text = "Hide $tidyCount categories and duplicate channels you'll likely never browse, on every device. You can undo it in Settings."
                    railSignature = null
                    refresh()
                }
            }
        }
    }

    private var refreshJob: Job? = null
    private var builtFrom: Pair<Any?, Any?>? = null

    /** Draws lists that were refreshed while Home wasn't looking, or checks whether they need it. */
    private fun catchUp() {
        val from = builtFrom
        val m = Library.movieSection
        val s = Library.seriesSection
        if (libraryLoaded && loadJob?.isActive != true && from != null && ((m != null && m !== from.first) || (s != null && s !== from.second))) load()
        else refreshOld()
    }

    /** New movies and shows come in while yesterday's lists are already on screen. */
    private fun refreshOld() {
        if (refreshJob?.isActive == true) return
        refreshJob = host.lifecycleScope.launch {
            if (quietly { Library.refreshOld(host) } == true) {
                loadJob?.join()
                load()
            }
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
        showState()
        val empty = !hero.isVisible && railsBox.childCount == 0
        if (wantsFocus && !empty && host.isCurrent(this) && (host.tabsHaveFocus() || root.findFocus() == null)) {
            wantsFocus = false
            focusContent()
        }
    }

    // ---- hero ----

    private fun renderHero(cont: List<Prefs.Resume>) {
        val resume = cont.firstOrNull { it.item.kind == Kind.MOVIE || it.item.kind == Kind.EPISODE }
        val game = teamGame()
        when {
            game != null -> teamHero(game)
            resume != null -> resumeHero(resume)
            // With the remote on its buttons, the movie on show stays: OK shouldn't suddenly play a different one.
            hero.hasFocus() && heroKey?.startsWith("MOVIE:") == true && eyebrow.text == "NEW TO WATCH" && latestMovies?.isNotEmpty() == true -> Unit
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
        // Surprise me sits next to a movie or show, not next to a live game.
        // It stays while the remote is on it, so OK doesn't suddenly mean something else.
        surprise.isVisible = surprise.isFocused || (!key.startsWith("team:") && latestMovies?.isNotEmpty() == true)
        secondary.isVisible = secondaryText != null
        secondary.text = secondaryText
        if (changed) {
            heroImage.setImageDrawable(null)
            image?.let { heroImage.load(it) { crossfade(true) } }
        }
        return changed
    }

    /** "Continue from the computer · 2h ago" when it was last watched on another device. */
    private fun resumeEyebrow(r: Prefs.Resume): String {
        val elsewhere = r.dev?.takeIf { it != Prefs.DEVICE }
        if (elsewhere != null) {
            val mins = ((System.currentTimeMillis() - r.t) / 60_000).coerceAtLeast(0)
            val ago = when {
                mins < 2 -> "just now"
                mins < 60 -> "$mins min ago"
                mins < 60 * 24 -> "${mins / 60}h ago"
                else -> "${mins / 1440}d ago"
            }
            return "CONTINUE FROM THE ${if (elsewhere == "PC") "COMPUTER" else elsewhere.uppercase()} · ${ago.uppercase()}"
        }
        return if (r.next) "UP NEXT" else "CONTINUE WATCHING"
    }

    private fun resumeHero(r: Prefs.Resume) {
        val item = r.item
        val left = minutesLeft(r.posMs, r.durMs)
        val pct = if (r.durMs > 0) (r.posMs * 100 / r.durMs).toInt() else 0
        heroProgress.isVisible = !r.next
        heroProgress.progress = pct
        heroProgressText.text = left
        heroProgressText.isVisible = !r.next
        if (item.kind == Kind.EPISODE) {
            val showId = item.parentId
            val showName = item.subtitle ?: item.title
            val label = item.label?.let { " · $it" } ?: ""
            val showArt = showId?.let { Tmdb.artFor(SavedItem(Kind.SERIES, it, showName, null)) }
            val changed = setHero(
                item.key, resumeEyebrow(r) + label, showName, item.title, showArt?.overview,
                Tmdb.img(showArt?.backdrop, "w1280") ?: Details.cachedSeries(showId ?: "")?.backdrop ?: item.image,
                if (r.next) "Play ${item.label ?: "next episode"}" else "Resume", "More info"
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
                    if (showArt?.backdrop == null) d.backdrop?.let { heroImage.load(it) { crossfade(true) } }
                    if (showArt?.overview != null) desc.text = showArt.overview
                }
            }
        } else {
            val art = Tmdb.artFor(item)
            val changed = setHero(
                item.key, resumeEyebrow(r), Titles.title(item.title), "Movie", art?.overview,
                Tmdb.img(art?.backdrop, "w1280") ?: Details.cachedMovie(item.id)?.backdrop, "Resume", "More info"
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
        val art = Tmdb.artFor(item)
        val changed = setHero(
            item.key, "NEW TO WATCH", Titles.title(m.name), (art?.rating?.toString() ?: m.rating)?.let { "★ $it" } ?: "Movie", art?.overview,
            Tmdb.img(art?.backdrop, "w1280") ?: Details.cachedMovie(item.id)?.backdrop, "Play", "More info"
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
            val art = Tmdb.artFor(item)
            meta.text = listOfNotNull(d.year, d.genre, MovieActivity.shortDuration(d.duration), (art?.rating?.toString() ?: d.rating)?.let { "★ $it" })
                .joinToString("  ·  ").ifBlank { "Movie" }
            desc.text = art?.overview ?: d.plot.orEmpty()
            if (art?.backdrop == null) (d.backdrop ?: d.image ?: item.image)?.let { heroImage.load(it) { crossfade(true) } }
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
            out += Rail("my_list", "My List", mine.map { poster(it) })
        }
        latestMovies?.takeIf { it.isNotEmpty() }?.let { list ->
            out += Rail("new_movies", "Recently added movies", list.map { poster(SavedItem.of(it)) })
        }
        latestShows?.takeIf { it.isNotEmpty() }?.let { list ->
            out += Rail("new_shows", "Recently added shows", list.map { poster(SavedItem.of(it)) })
        }
        return out
    }

    private fun poster(item: SavedItem) = Card(item, CardStyle.POSTER, title = Titles.title(item.title), badge = Titles.badge(item.title))

    private fun resumeCard(r: Prefs.Resume): Card {
        val item = r.item
        val pct = if (r.durMs > 0) (r.posMs * 100 / r.durMs).toInt() else 0
        val left = minutesLeft(r.posMs, r.durMs)
        val where = r.dev?.takeIf { it != Prefs.DEVICE }?.let { if (it == "PC") "on computer" else "on $it" }
        return if (item.kind == Kind.EPISODE) {
            Card(
                item, CardStyle.WIDE,
                title = item.subtitle ?: item.title,
                sub = if (r.next) listOfNotNull(item.label, item.title).joinToString(" · ") else listOfNotNull(item.label, left, where).joinToString(" · "),
                progress = if (r.next) -1 else pct,
                chip = if (r.next) "NEXT" else null
            )
        } else {
            Card(item, CardStyle.WIDE, title = Titles.title(item.title), sub = listOfNotNull(left, where).joinToString(" · "), progress = pct)
        }
    }

    private fun signatureOf(list: List<Rail>): String {
        val showTidy = tidyCount >= 5 && !Tidy.done()
        val ids = orderedRowIds()
        return "tidy:$showTidy|${ids.joinToString(",")}|teams:${teamAdapter.itemCount}|games:${gameAdapter.itemCount > 0}|" + list.joinToString("|") { r -> r.id + ":" + r.cards.joinToString(",") { it.item.key + it.progress + (it.chip ?: "") } }
    }

    /** Rows being taken out and put back: focus passes over the top buttons for a moment. */
    private var rebuilding = false

    private fun renderRails(list: List<Rail>) {
        allRails = list
        val showTidy = tidyCount >= 5 && !Tidy.done()
        val ids = orderedRowIds()
        val signature = signatureOf(list)
        if (signature == railSignature) {
            // Same rows; just let live cards pick up what's on now.
            for (i in 0 until railsBox.childCount) {
                railsBox.getChildAt(i).findViewById<RecyclerView>(R.id.rail_list)?.adapter?.refreshInPlace()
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
                val rv = child.findViewById<RecyclerView?>(R.id.rail_list)
                rv?.findContainingViewHolder(focused)?.bindingAdapterPosition?.let { focusIndex = it.coerceAtLeast(0) }
            }
        }

        val byId = list.associateBy { it.id }
        // The same title, wherever it is now, rather than whatever took its place.
        rails.firstOrNull { it.id == focusRail }?.cards?.getOrNull(focusIndex)?.item?.key?.let { key ->
            byId[focusRail]?.cards?.indexOfFirst { it.item.key == key }?.takeIf { it >= 0 }?.let { focusIndex = it }
        }
        rebuilding = true
        rails = list.filter { it.id in ids }
        railsBox.removeAllViews()
        if (showTidy) railsBox.addView(tidyCard)
        for (id in ids) when (id) {
            "teams" -> if (teamAdapter.itemCount > 0 && Prefs.myTeams().isNotEmpty()) railsBox.addView(teamsRow)
            "games" -> if (gameAdapter.itemCount > 0) railsBox.addView(gamesRow)
            else -> byId[id]?.let { inflateRail(railsBox, it, this, host.lifecycleScope) }
        }
        rebuilding = false

        if (focusRail != null) {
            val target = (0 until railsBox.childCount).firstOrNull { railsBox.getChildAt(it).tag == focusRail }
                ?: focusRow.coerceAtMost(railsBox.childCount - 1)
            val targetView = if (target >= 0) railsBox.getChildAt(target) else null
            val targetList = targetView?.findViewById<RecyclerView?>(R.id.rail_list)
            if (targetList != null) {
                targetList.focusCard(focusIndex)
            } else if (targetView === tidyCard) {
                tidyCard.findViewById<View>(R.id.tidy_review).requestFocus()
            } else if (hero.isVisible && primary.isVisible) {
                primary.requestFocus()
            } else {
                focusContent()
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

/** Cards for followed teams: the live score when they're playing, else the next and last game. */
class TeamCardAdapter : RecyclerView.Adapter<TeamCardAdapter.Holder>() {
    var items: List<Teams.Status> = emptyList()
        private set
    var onClick: ((Teams.Status) -> Unit)? = null
    var onFocus: (() -> Unit)? = null

    fun submit(list: List<Teams.Status>) {
        items = list
        notifyDataSetChanged()
    }

    class Holder(v: View) : RecyclerView.ViewHolder(v) {
        val abbr: TextView = v.findViewById(R.id.t_abbr)
        val logo: ImageView = v.findViewById(R.id.t_logo)
        val name: TextView = v.findViewById(R.id.t_name)
        val league: TextView = v.findViewById(R.id.t_league)
        val live: View = v.findViewById(R.id.t_live)
        val line: TextView = v.findViewById(R.id.t_line)
        val foot: TextView = v.findViewById(R.id.t_foot)
    }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val h = Holder(android.view.LayoutInflater.from(parent.context).inflate(R.layout.item_team_card, parent, false))
        h.itemView.setOnClickListener { items.getOrNull(h.bindingAdapterPosition)?.let { onClick?.invoke(it) } }
        h.itemView.setOnFocusChangeListener { _, has -> if (has) onFocus?.invoke() }
        return h
    }

    override fun onBindViewHolder(h: Holder, position: Int) {
        val s = items[position]
        val t = s.team
        h.name.text = t.short
        h.league.text = t.league.short
        h.abbr.text = t.abbr.ifBlank { initials(t.short) }
        h.logo.setImageDrawable(null)
        t.logo?.let { h.logo.load(it) }
        // A fresher score from today's games, when there is one.
        val g = Sports.cachedGames().firstOrNull { it.key == s.live?.key } ?: s.live
        if (g != null) {
            val me = if (g.teamKey(g.home) == t.key) g.home else g.away
            val them = if (me === g.home) g.away else g.home
            val vs = if (me === g.home) "vs" else "at"
            h.live.isVisible = g.isLive
            h.line.text = if (g.isLive) "${me.score}–${them.score} $vs ${them.abbr.ifBlank { them.short }} · ${g.detail}" else "${Teams.whenText(g.start)} $vs ${them.short}"
            h.foot.text = g.networks.take(2).joinToString(", ")
        } else {
            h.live.isVisible = false
            val next = s.next
            val last = s.last
            h.line.text = when {
                next != null -> "Next: ${Teams.whenText(next.start)} ${if (next.home) "vs" else "at"} ${next.opponent}"
                last != null -> "Last: ${last.result.orEmpty()} ${if (last.home) "vs" else "at"} ${last.opponent}"
                else -> "No games scheduled"
            }
            h.foot.text = when {
                next != null && last != null -> "Last: ${last.result.orEmpty()} ${if (last.home) "vs" else "at"} ${last.opponent}"
                next != null -> next.networks.take(2).joinToString(", ")
                else -> ""
            }
        }
        h.itemView.contentDescription = "${t.name}. ${h.line.text}"
    }
}
