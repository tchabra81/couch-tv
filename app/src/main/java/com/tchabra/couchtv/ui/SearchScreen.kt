package com.tchabra.couchtv.ui

import android.content.Context
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Arrange
import com.tchabra.couchtv.data.Finder
import com.tchabra.couchtv.data.Game
import com.tchabra.couchtv.data.GameChannel
import com.tchabra.couchtv.data.Guide
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.LiveChannel
import com.tchabra.couchtv.data.Movie
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Section
import com.tchabra.couchtv.data.Show
import com.tchabra.couchtv.data.Sports
import com.tchabra.couchtv.data.Titles
import com.tchabra.couchtv.data.Tmdb
import com.tchabra.couchtv.util.dp
import com.tchabra.couchtv.util.friendlyError
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Search with the letters on screen next to the results (no keyboard covering them). Finds games
 * and teams, channel numbers and close spellings; the top result plays with one press.
 */
class SearchScreen(host: MainActivity) : Screen(host), CardActions, GameAdapter.Listener {
    override val root: View = host.layoutInflater.inflate(R.layout.screen_search, host.contentFrame, false)

    private val queryView: TextView = root.findViewById(R.id.search_query)
    private val countView: TextView = root.findViewById(R.id.search_count)
    private val keys: GridLayout = root.findViewById(R.id.search_keys)
    private val actionsRow: LinearLayout = root.findViewById(R.id.search_actions)
    private val recentLabel: TextView = root.findViewById(R.id.search_recent_label)
    private val recentBox: LinearLayout = root.findViewById(R.id.search_recent)
    private val scroll: ScrollView = root.findViewById(R.id.search_scroll)
    private val results: LinearLayout = root.findViewById(R.id.search_results)
    private val status: TextView = root.findViewById(R.id.search_status)
    private val input: EditText = root.findViewById(R.id.search_input)

    private val topView: View = host.layoutInflater.inflate(R.layout.item_top_result, results, false)
    private val gamesRow: View = host.layoutInflater.inflate(R.layout.item_rail, results, false).also {
        it.findViewById<TextView>(R.id.rail_title).text = "Games"
    }
    private val gameAdapter = GameAdapter(this)
    private var gameMatches: Map<String, List<GameChannel>> = emptyMap()

    private var query = ""
    /** Matching games to channels, which can still be running when a game is picked. */
    private var matchJob: kotlinx.coroutines.Deferred<Map<String, List<GameChannel>>>? = null

    private var pendingGame: Job? = null

    /** Runs [then] once the game's channels are known, only if Search is still on screen; a newer press replaces an older one. */
    private fun withMatches(then: () -> Unit) {
        pendingGame?.cancel()
        val job = matchJob
        pendingGame = host.lifecycleScope.launch {
            if (job != null) {
                val m = try {
                    job.await()
                } catch (e: CancellationException) {
                    ensureActive()
                    null
                } catch (e: Exception) {
                    null
                }
                m?.let { gameMatches = it }
            }
            if (host.isCurrent(this@SearchScreen) && host.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) then()
        }
    }
    private var found: Finder.Results = Finder.EMPTY
    private var searchJob: Job? = null
    private var lastKey: View? = null
    private var firstKey: View? = null
    private var problem: String? = null

    init {
        gamesRow.findViewById<RecyclerView>(R.id.rail_list).apply {
            layoutManager = LinearLayoutManager(host, LinearLayoutManager.HORIZONTAL, false)
            itemAnimator = null
            adapter = gameAdapter
        }
        buildKeys()
        input.isFocusable = false
        input.isFocusableInTouchMode = false
        // Closed with the keyboard's own Back: the box stops taking focus again.
        input.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                input.post { hideKeyboard() }
            }
            false
        }
        input.setOnFocusChangeListener { _, has ->
            if (!has) input.post {
                input.isFocusable = false
                input.isFocusableInTouchMode = false
            }
        }
        input.doAfterTextChanged { if (input.hasFocus()) setQuery(it?.toString().orEmpty()) }
        input.setOnEditorActionListener { _, actionId, event ->
            val enter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE || enter) {
                hideKeyboard()
                if (!focusResults()) lastKey?.requestFocus()
                true
            } else {
                false
            }
        }
        setQuery("", run = false)
    }

    private fun key(text: String, weight: Float = 0f, onClick: () -> Unit): TextView = TextView(host).apply {
        this.text = text
        gravity = Gravity.CENTER
        textSize = 15f
        typeface = Fonts.bold(host)
        setTextColor(ContextCompat.getColorStateList(host, R.color.key_text))
        setBackgroundResource(R.drawable.bg_key)
        isFocusable = true
        isClickable = true
        setOnClickListener { onClick() }
        setOnFocusChangeListener { v, has -> if (has) lastKey = v }
        if (weight > 0) layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply { marginEnd = host.dp(4) }
    }

    private fun buildKeys() {
        val size = host.dp(43)
        "abcdefghijklmnopqrstuvwxyz1234567890".forEachIndexed { i, ch ->
            val k = key(ch.toString()) { setQuery(query + ch) }
            k.layoutParams = GridLayout.LayoutParams().apply {
                width = size
                height = host.dp(36)
                setMargins(0, 0, host.dp(4), host.dp(4))
            }
            keys.addView(k)
            if (i == 0) firstKey = k
        }
        actionsRow.addView(key("Space", 2f) { setQuery("$query ") })
        actionsRow.addView(key("⌫", 1f) { setQuery(query.dropLast(1)) }.apply { contentDescription = "Delete" })
        actionsRow.addView(key("Clear", 1f) { setQuery("") })
        actionsRow.addView(key("⌨", 1f) { openKeyboard() }.apply { contentDescription = "Fire TV keyboard" })
    }

    private fun openKeyboard() {
        input.isFocusable = true
        input.isFocusableInTouchMode = true
        input.setText(query)
        input.setSelection(query.length)
        input.requestFocus()
        val imm = host.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        val imm = host.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(input.windowToken, 0)
        // The hidden box only takes focus while the keyboard is open, so the remote can't get lost in it.
        if (input.hasFocus()) (lastKey ?: firstKey)?.requestFocus()
        input.isFocusable = false
        input.isFocusableInTouchMode = false
    }

    override fun onShown() {
        renderRecent()
        // Scores for games in search.
        host.lifecycleScope.launch {
            try {
                Sports.games(Prefs.leagues() + Prefs.myTeams().map { it.first.substringBefore(':') })
                // Again with today's games, through the same job as typing so a newer search replaces it.
                if (query.isNotBlank() && host.isCurrent(this@SearchScreen) && searchJob?.isActive != true && !scroll.hasFocus()) {
                    searchJob = host.lifecycleScope.launch { runSearch() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Search still works without scores.
            }
        }
    }

    override fun onResume() {
        if (host.isCurrent(this)) {
            renderRecent()
            for (i in 0 until results.childCount) results.getChildAt(i).findViewById<RecyclerView>(R.id.rail_list)?.adapter?.refreshInPlace()
        }
    }

    override fun onHidden() = hideKeyboard()

    override fun focusContent(): Boolean = (lastKey ?: firstKey)?.requestFocus() == true

    /** Voice search and "Search for…" from other screens land here. */
    fun searchFor(text: String) {
        setQuery(text, delayMs = 0, focusResults = text.isNotBlank())
        if (text.isBlank()) focusContent()
    }

    /** Set by searchFor: put the remote on the results once they're in. */
    private var focusAfter = false

    override fun onBack(): Boolean {
        // From the results, Back returns to the letters first.
        if (scroll.hasFocus()) {
            focusContent()
            return true
        }
        if (input.hasFocus()) {
            hideKeyboard()
            focusContent()
            return true
        }
        return false
    }

    private fun focusResults(): Boolean {
        if (topView.parent === results && topView.isShown) return topView.requestFocus()
        for (i in 0 until results.childCount) {
            val rv = results.getChildAt(i).findViewById<RecyclerView>(R.id.rail_list) ?: continue
            if ((rv.adapter?.itemCount ?: 0) > 0) {
                rv.focusCard(0)
                return true
            }
        }
        return false
    }

    private fun setQuery(text: String, run: Boolean = true, delayMs: Long = 220, focusResults: Boolean = false) {
        focusAfter = focusResults
        query = text.take(60)
        queryView.text = if (query.isEmpty()) "Search" else "$query▏"
        queryView.setTextColor(ContextCompat.getColor(host, if (query.isEmpty()) R.color.text_dim else R.color.text))
        if (!input.hasFocus() && input.text.toString() != query) input.setText(query)
        searchJob?.cancel()
        if (!run || query.isBlank()) {
            found = Finder.EMPTY
            render()
            return
        }
        searchJob = host.lifecycleScope.launch {
            delay(delayMs)
            runSearch()
        }
    }

    private suspend fun <T> attempt(block: suspend () -> Section<T>): Section<T>? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        problem = problem ?: friendlyError(e)
        null
    }

    private suspend fun find(text: String, live: Section<LiveChannel>?, movies: Section<Movie>?, shows: Section<Show>?): Finder.Results =
        withContext(Dispatchers.Default) {
            val hiddenMovies = Prefs.hiddenCategories(Kind.MOVIE)
            val hiddenShows = Prefs.hiddenCategories(Kind.SERIES)
            Finder.run(
                text,
                live?.items.orEmpty().filter { Arrange.isChannelShown(it) },
                movies?.items.orEmpty().filter { it.categoryId !in hiddenMovies },
                shows?.items.orEmpty().filter { it.categoryId !in hiddenShows },
                Sports.cachedGames().filter { !it.isFinal },
                alive = { isActive }
            )
        }

    private suspend fun runSearch() {
        val text = query
        if (text.isBlank()) return
        problem = null
        if (Library.liveSection == null || Library.movieSection == null || Library.seriesSection == null) {
            status.text = "Loading your full library for search (first time only)…"
        }
        val firstTime = Library.movieSection == null || Library.seriesSection == null
        if (!firstTime && Library.liveSection != null && found === Finder.EMPTY) status.text = "Searching…"
        // Together, and channels don't wait for the much longer movie and show lists.
        val moviesLater = host.lifecycleScope.async { attempt { Library.movies(host) } }
        val showsLater = host.lifecycleScope.async { attempt { Library.series(host) } }
        val live: Section<LiveChannel>? = attempt { Library.live(host) }
        if (firstTime && live != null) {
            val quick = find(text, live, null, null)
            if (text != query) return
            if (!quick.isEmpty) {
                found = quick
                render()
                status.text = "Still loading movies and shows…"
            }
        }
        val movies: Section<Movie>? = moviesLater.await()
        val shows: Section<Show>? = showsLater.await()
        val r = find(text, live, movies, shows)
        if (text != query) return
        // Already browsing the channels when the rest came in: stay on the same card.
        val on = scroll.findFocus()
        val row = on?.let { f -> (0 until results.childCount).map { results.getChildAt(it) }.firstOrNull { it.findViewById<RecyclerView?>(R.id.rail_list)?.findContainingViewHolder(f) != null } }
        val spot = row?.findViewById<RecyclerView>(R.id.rail_list)?.findContainingViewHolder(on)?.bindingAdapterPosition
        found = r
        render()
        if (on != null) {
            val same = (0 until results.childCount).map { results.getChildAt(it) }.firstOrNull { row != null && it.tag == row.tag }?.findViewById<RecyclerView?>(R.id.rail_list)
            if (same != null && spot != null && spot >= 0) same.focusCard(spot) else root.post { if (!focusResults()) focusContent() }
        }
        if (focusAfter) {
            focusAfter = false
            root.post { if (!focusResults()) focusContent() }
        }
        // Channels for the games come after: the rest of the results don't wait for them.
        if (live != null && r.games.isNotEmpty()) {
            val job = host.lifecycleScope.async { GameActions.matchAll(r.games, live) }
            matchJob = job
            gameMatches = job.await()
            if (text == query) gameAdapter.submit(r.games, gameMatches)
        }
    }

    private fun renderRecent() {
        recentBox.removeAllViews()
        val list = Prefs.recentSearches().take(2)
        recentLabel.isVisible = list.isNotEmpty()
        list.forEach { t ->
            val pill = host.layoutInflater.inflate(R.layout.item_pill, recentBox, false) as TextView
            pill.text = t
            pill.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, host.dp(32)).apply { bottomMargin = host.dp(6) }
            pill.setOnClickListener { setQuery(t, delayMs = 0) }
            recentBox.addView(pill)
        }
    }

    private fun render() {
        val r = found
        // Keep the status line; rebuild everything under it.
        while (results.childCount > 1) results.removeViewAt(1)
        val total = r.channels.size + r.movies.size + r.shows.size + r.games.size
        countView.text = if (query.isBlank()) "" else if (total == 0) "No results" else "$total results"
        status.text = when {
            query.isBlank() -> "Use the letters, or ⌨ for the Fire TV keyboard. Try a channel name or number, a team, or a movie. Close spellings work too."
            r.isEmpty && problem != null -> "Couldn't search everything: $problem"
            r.isEmpty -> "No matches for \"${query.trim()}\"."
            r.corrected != null -> "Showing results for \"${r.corrected}\"  ·  ▶ from the letters to browse"
            else -> "Results for \"${query.trim()}\"  ·  ▶ from the letters to browse"
        }
        r.top?.let { bindTop(it) }
        if (r.games.isNotEmpty()) {
            gameAdapter.submit(r.games, gameMatches)
            results.addView(gamesRow)
        }
        if (r.channels.isNotEmpty()) {
            inflateRail(results, Rail("live", "Channels · ${r.channels.size}", r.channels.map { Card(SavedItem.of(it), CardStyle.WIDE, live = true) }), this, host.lifecycleScope)
        }
        if (r.movies.isNotEmpty()) {
            inflateRail(results, Rail("movies", "Movies · ${r.movies.size}", r.movies.map { posterCard(SavedItem.of(it)) }), this, host.lifecycleScope)
        }
        if (r.shows.isNotEmpty()) {
            inflateRail(results, Rail("shows", "Shows · ${r.shows.size}", r.shows.map { posterCard(SavedItem.of(it)) }), this, host.lifecycleScope)
        }
        scroll.scrollTo(0, 0)
    }

    private fun bindTop(hit: Finder.Hit) {
        val pic: ImageView = topView.findViewById(R.id.top_pic)
        val picText: TextView = topView.findViewById(R.id.top_pic_text)
        val box: View = topView.findViewById(R.id.top_pic_box)
        val titleView: TextView = topView.findViewById(R.id.top_title)
        val metaView: TextView = topView.findViewById(R.id.top_meta)
        fun picture(url: String?, fallback: String, wide: Boolean) {
            box.layoutParams = box.layoutParams.apply { width = host.dp(if (wide) 96 else 64) }
            pic.scaleType = if (wide) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            pic.setPadding(if (wide) host.dp(14) else 0, if (wide) host.dp(18) else 0, if (wide) host.dp(14) else 0, if (wide) host.dp(18) else 0)
            picText.text = fallback
            picText.isVisible = url == null
            if (url == null) {
                pic.dispose()
                pic.setImageDrawable(null)
            } else {
                pic.load(url) { listener(onError = { _, _ -> picText.isVisible = true }) }
            }
        }
        when (hit) {
            is Finder.Hit.GameHit -> {
                val g = hit.game
                picture(g.away.logo, g.away.abbr.ifBlank { initials(g.away.short) }, true)
                titleView.text = if (g.state == "pre") "${g.away.short} at ${g.home.short}" else "${g.away.short} ${g.away.score} · ${g.home.short} ${g.home.score}"
                metaView.text = listOfNotNull(if (g.isLive) "Live" else null, g.detail.ifBlank { null }, g.league.short).joinToString(" · ")
                topView.setOnClickListener {
                    remember()
                    withMatches { GameActions.watch(host, g, gameMatches, found.games) }
                }
            }
            is Finder.Hit.ChannelHit -> {
                val c = hit.channel
                picture(c.icon, initials(c.name), true)
                titleView.text = c.name
                val now = Guide.cached(c.id)?.let { Guide.current(it) }?.title
                metaView.text = listOfNotNull(if (c.num > 0) "Ch ${c.num}" else null, now).joinToString(" · ").ifBlank { "Channel" }
                topView.setOnClickListener {
                    remember()
                    val list = found.channels.map { SavedItem.of(it) }
                    Playback.playChannels(host, list, list.indexOfFirst { it.id == c.id.toString() }.coerceAtLeast(0))
                }
            }
            is Finder.Hit.MovieHit -> {
                val m = hit.movie
                val item = SavedItem.of(m)
                val art = Tmdb.artFor(item)
                val c = Titles.clean(m.name)
                picture(Tmdb.img(art?.poster, "w185") ?: m.icon, initials(c.title), false)
                titleView.text = c.title
                metaView.text = listOfNotNull("Movie", (if (c.year > 0) c.year else m.year).takeIf { it > 0 }?.toString(), (art?.rating ?: m.rating?.toDoubleOrNull())?.let { "★ $it" }, Titles.badge(m.name)).joinToString(" · ")
                topView.setOnClickListener {
                    remember()
                    Playback.resume(host, item)
                }
            }
            is Finder.Hit.ShowHit -> {
                val s = hit.show
                val item = SavedItem.of(s)
                val art = Tmdb.artFor(item)
                picture(Tmdb.img(art?.poster, "w185") ?: s.cover, initials(s.name), false)
                titleView.text = Titles.title(s.name)
                metaView.text = listOfNotNull("Show", s.year, (art?.rating ?: s.rating?.toDoubleOrNull())?.let { "★ $it" }).joinToString(" · ")
                topView.setOnClickListener {
                    remember()
                    SeriesActivity.open(host, item)
                }
            }
        }
        // ☰ on the top result: the full page instead of playing.
        topView.setOnKeyListener { _, keyCode, event ->
            if (keyCode != KeyEvent.KEYCODE_MENU) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_UP) when (hit) {
                is Finder.Hit.MovieHit -> MovieActivity.open(host, SavedItem.of(hit.movie))
                is Finder.Hit.ShowHit -> SeriesActivity.open(host, SavedItem.of(hit.show))
                is Finder.Hit.ChannelHit -> ChannelMenu.show(host, SavedItem.of(hit.channel)) {}
                is Finder.Hit.GameHit -> withMatches { GameActions.menu(host, hit.game, gameMatches) {} }
            }
            true
        }
        results.addView(topView)
    }

    private fun posterCard(item: SavedItem) = Card(item, CardStyle.POSTER, title = Titles.title(item.title), caption = true, badge = Titles.badge(item.title))

    private fun remember() = Prefs.addSearch(query)

    override fun onCardClick(card: Card, rail: Rail?, index: Int) {
        remember()
        when (card.item.kind) {
            Kind.LIVE -> Playback.playChannels(host, rail?.cards?.map { it.item } ?: listOf(card.item), index)
            Kind.MOVIE -> MovieActivity.open(host, card.item)
            Kind.SERIES -> SeriesActivity.open(host, card.item)
            Kind.EPISODE -> Playback.resume(host, card.item)
        }
    }

    override fun onCardMenu(card: Card, rail: Rail?, index: Int) {
        if (card.item.kind == Kind.LIVE) {
            ChannelMenu.show(host, card.item) {}
            return
        }
        val added = Prefs.toggleFavorite(card.item)
        host.toast(if (added) "Added to My List" else "Removed from My List")
    }

    override fun onGameClick(game: Game, index: Int) {
        remember()
        withMatches { GameActions.watch(host, game, gameMatches, gameAdapter.games) }
    }

    override fun onGameMenu(game: Game, index: Int) {
        withMatches { GameActions.menu(host, game, gameMatches) { gameAdapter.refreshInPlace() } }
    }
}
