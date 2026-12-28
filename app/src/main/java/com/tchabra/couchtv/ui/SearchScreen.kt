package com.tchabra.couchtv.ui

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Arrange
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.LiveChannel
import com.tchabra.couchtv.data.Movie
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Section
import com.tchabra.couchtv.data.Show
import com.tchabra.couchtv.util.friendlyError
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SearchScreen(host: MainActivity) : Screen(host), CardActions {
    override val root: View = host.layoutInflater.inflate(R.layout.screen_rails, host.contentFrame, false)

    private val input: EditText = root.findViewById(R.id.rails_search)
    private val status: TextView = root.findViewById(R.id.rails_status)
    private val list: RecyclerView = root.findViewById(R.id.rails_list)
    private val adapter = RailAdapter(this, host.lifecycleScope)

    private var typingJob: Job? = null
    private var searchJob: Job? = null

    private val hint = "Type at least 2 letters. Searches every channel, movie and show."

    init {
        root.findViewById<TextView>(R.id.rails_heading).text = host.getString(R.string.search)
        input.isVisible = true
        status.isVisible = true
        status.text = hint
        list.layoutManager = TopSnapLayoutManager(host)
        list.adapter = adapter
        list.itemAnimator = null

        input.doAfterTextChanged {
            typingJob?.cancel()
            typingJob = host.lifecycleScope.launch {
                delay(450)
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
        input.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && event.action == KeyEvent.ACTION_DOWN && adapter.rails.isNotEmpty()) {
                hideKeyboard()
                list.focusRail(0, 0)
                true
            } else {
                false
            }
        }
    }

    override fun onResume() {
        if (host.isCurrent(this)) adapter.notifyDataSetChanged()
    }

    override fun onHidden() = hideKeyboard()

    override fun focusContent(): Boolean = input.requestFocus()

    fun searchFor(query: String) {
        input.setText(query)
        input.setSelection(query.length)
        typingJob?.cancel()
        search(focusResults = true)
    }

    override fun onBack(): Boolean {
        // From the results, Back returns to the search box first.
        if (list.hasFocus()) {
            input.requestFocus()
            return true
        }
        return false
    }

    private fun hideKeyboard() {
        val imm = host.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun matches(name: String, words: List<String>): Boolean = words.all { name.contains(it, ignoreCase = true) }

    private fun search(focusResults: Boolean = false) {
        val query = input.text?.toString()?.trim().orEmpty()
        searchJob?.cancel()
        if (query.length < 2) {
            adapter.submit(emptyList())
            status.text = hint
            return
        }
        val words = query.split(Regex("\\s+")).filter { it.isNotBlank() }
        searchJob = host.lifecycleScope.launch {
            val needsLoad = Library.liveSection == null || Library.movieSection == null || Library.seriesSection == null
            if (needsLoad) status.text = "Loading your full library for search (first time only)…"
            var problem: String? = null
            suspend fun <T> attempt(block: suspend () -> Section<T>): Section<T>? = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = problem ?: friendlyError(e)
                null
            }
            val live: Section<LiveChannel>? = attempt { Library.live(host) }
            val movies: Section<Movie>? = attempt { Library.movies(host) }
            val shows: Section<Show>? = attempt { Library.series(host) }

            val counts = IntArray(3)
            val rails = withContext(Dispatchers.Default) {
                val out = ArrayList<Rail>()
                val ch = live?.items.orEmpty().filter { matches(it.name, words) && Arrange.isChannelShown(it) }
                val hiddenMovies = Prefs.hiddenCategories(Kind.MOVIE)
                val hiddenShows = Prefs.hiddenCategories(Kind.SERIES)
                val mv = movies?.items.orEmpty().filter { matches(it.name, words) && it.categoryId !in hiddenMovies }
                val sh = shows?.items.orEmpty().filter { matches(it.name, words) && it.categoryId !in hiddenShows }
                counts[0] = ch.size
                counts[1] = mv.size
                counts[2] = sh.size
                if (ch.isNotEmpty()) {
                    out += Rail("live", "Channels · ${ch.size}", ch.take(60).map { Card(SavedItem.of(it), CardStyle.WIDE, live = true) })
                }
                if (mv.isNotEmpty()) {
                    out += Rail("movies", "Movies · ${mv.size}", mv.take(60).map { Card(SavedItem.of(it), CardStyle.POSTER, caption = true) })
                }
                if (sh.isNotEmpty()) {
                    out += Rail("shows", "Shows · ${sh.size}", sh.take(60).map { Card(SavedItem.of(it), CardStyle.POSTER, caption = true) })
                }
                out
            }
            adapter.submit(rails)
            list.scrollToPosition(0)
            val total = counts.sum()
            val more = counts.any { it > 60 }
            status.text = when {
                total == 0 && problem != null -> "Couldn't search everything: $problem"
                total == 0 -> "No matches for \"$query\"."
                problem != null -> "Some lists couldn't load: $problem"
                more -> "Showing up to 60 of each. Add a word to narrow it down."
                else -> "Results for \"$query\""
            }
            if (focusResults && rails.isNotEmpty()) list.post { list.focusRail(0, 0) }
        }
    }

    override fun onCardClick(card: Card, rail: Rail?, index: Int) {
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
        host.toast(if (added) "Added ${card.item.title} to My List" else "Removed ${card.item.title} from My List")
    }
}
