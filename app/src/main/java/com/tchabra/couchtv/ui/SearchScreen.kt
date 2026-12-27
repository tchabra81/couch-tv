package com.tchabra.couchtv.ui

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.LiveChannel
import com.tchabra.couchtv.data.Movie
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Section
import com.tchabra.couchtv.data.Show
import com.tchabra.couchtv.util.autoSpan
import com.tchabra.couchtv.util.friendlyError
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SearchScreen(host: MainActivity) : Screen(host) {
    override val root: View = host.layoutInflater.inflate(R.layout.screen_search, host.contentFrame, false)

    private val input: EditText = root.findViewById(R.id.search_input)
    private val status: TextView = root.findViewById(R.id.search_status)
    private val results: RecyclerView = root.findViewById(R.id.search_results)

    private var typingJob: Job? = null
    private var searchJob: Job? = null
    private var lastLiveResults: List<SavedItem> = emptyList()

    private val adapter = TileAdapter(
        onClick = { e, _ -> open(e.item) },
        onMenu = { e, p ->
            val added = Prefs.toggleFavorite(e.item)
            refreshTile(p)
            host.toast(if (added) "Added to Favorites" else "Removed from Favorites")
        },
        onLeft = { p -> leftFromGrid(p) }
    )

    init {
        val lm = GridLayoutManager(host, 5)
        lm.spanSizeLookup = adapter.spanLookup(lm)
        results.layoutManager = lm
        results.adapter = adapter
        results.itemAnimator = null
        status.text = "Type at least 2 letters. Searches every channel, movie and show."

        input.doAfterTextChanged {
            typingJob?.cancel()
            typingJob = host.lifecycleScope.launch {
                delay(500)
                search()
            }
        }
        input.setOnEditorActionListener { _, actionId, event ->
            val isEnter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE || isEnter) {
                typingJob?.cancel()
                hideKeyboard()
                search(focusResults = true)
                true
            } else {
                false
            }
        }
    }

    override fun onShown() {
        results.autoSpan(138)
    }

    override fun onResume() {
        adapter.notifyDataSetChanged()
    }

    override fun focusContent(): Boolean = input.requestFocus()

    private fun refreshTile(position: Int) {
        adapter.refresh(position)
    }

    private fun hideKeyboard() {
        val imm = host.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun leftFromGrid(position: Int): Boolean {
        val lm = results.layoutManager as? GridLayoutManager ?: return false
        if (lm.spanSizeLookup.getSpanIndex(position, lm.spanCount) != 0) return false
        return host.focusNav()
    }

    private fun matches(name: String, words: List<String>): Boolean = words.all { name.contains(it, ignoreCase = true) }

    private fun search(focusResults: Boolean = false) {
        val query = input.text?.toString()?.trim().orEmpty()
        searchJob?.cancel()
        if (query.length < 2) {
            adapter.submit(emptyList())
            status.text = "Type at least 2 letters. Searches every channel, movie and show."
            return
        }
        val words = query.split(Regex("\\s+")).filter { it.isNotBlank() }
        searchJob = host.lifecycleScope.launch {
            val needsLoad = Library.liveSection == null || Library.movieSection == null || Library.seriesSection == null
            if (needsLoad) status.text = "Loading your full library for search (first time only)…"
            var live: Section<LiveChannel>? = null
            var movies: Section<Movie>? = null
            var shows: Section<Show>? = null
            var problem: String? = null
            try {
                live = Library.live(host)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = friendlyError(e)
            }
            try {
                movies = Library.movies(host)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = problem ?: friendlyError(e)
            }
            try {
                shows = Library.series(host)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = problem ?: friendlyError(e)
            }

            val liveHits = live?.items.orEmpty()
            val movieHits = movies?.items.orEmpty()
            val showHits = shows?.items.orEmpty()
            val entries = withContext(Dispatchers.Default) {
                val out = ArrayList<GridEntry>()
                val ch = liveHits.filter { matches(it.name, words) }
                val mv = movieHits.filter { matches(it.name, words) }
                val sh = showHits.filter { matches(it.name, words) }
                if (ch.isNotEmpty()) {
                    out.add(GridEntry.Header("Channels · ${ch.size}"))
                    ch.take(60).forEach { out.add(GridEntry.Tile(SavedItem.of(it), sub = if (it.num > 0) "Ch ${it.num}" else null)) }
                }
                if (mv.isNotEmpty()) {
                    out.add(GridEntry.Header("Movies · ${mv.size}"))
                    mv.take(60).forEach { out.add(GridEntry.Tile(SavedItem.of(it), sub = it.rating?.let { r -> "★ $r" })) }
                }
                if (sh.isNotEmpty()) {
                    out.add(GridEntry.Header("Shows · ${sh.size}"))
                    sh.take(60).forEach { out.add(GridEntry.Tile(SavedItem.of(it), sub = it.rating?.let { r -> "★ $r" })) }
                }
                out
            }
            lastLiveResults = entries.mapNotNull { (it as? GridEntry.Tile)?.item }.filter { it.kind == Kind.LIVE }
            adapter.submit(entries)
            results.scrollToPosition(0)
            val count = entries.count { it is GridEntry.Tile }
            status.text = when {
                count == 0 && problem != null -> "Couldn't search everything: $problem"
                count == 0 -> "No matches for \"$query\"."
                problem != null -> "Some lists couldn't load: $problem"
                else -> "Results for \"$query\" (up to 60 of each kind)"
            }
            if (focusResults && count > 0) results.focusRow(adapter.firstTilePosition())
        }
    }

    private fun open(item: SavedItem) {
        when (item.kind) {
            Kind.LIVE -> Playback.playChannels(host, lastLiveResults, lastLiveResults.indexOfFirst { it.key == item.key }.coerceAtLeast(0))
            Kind.MOVIE -> MovieActivity.start(host, item)
            Kind.SERIES -> SeriesActivity.start(host, item)
            Kind.EPISODE -> Unit
        }
    }
}
