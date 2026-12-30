package com.tchabra.couchtv.ui

import com.tchabra.couchtv.data.Titles
import com.tchabra.couchtv.data.Tmdb
import kotlinx.coroutines.delay
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Details
import com.tchabra.couchtv.data.Episode
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Xtream
import com.tchabra.couchtv.util.friendlyError
import com.tchabra.couchtv.util.minutesLeft
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

class SeriesActivity : AppCompatActivity(), CardActions {

    companion object {
        private const val EXTRA_ITEM = "item"

        fun open(ctx: Context, item: SavedItem) {
            ctx.startActivity(Intent(ctx, SeriesActivity::class.java).putExtra(EXTRA_ITEM, item.toJson().toString()))
        }

        private val PREFIX = Regex("^.*?\\b[Ss]\\d{1,3}\\s*[Ee]\\d{1,4}\\b\\s*[-–:.]?\\s*")

        /** Providers often name episodes "Show - S01E02 - Title"; keep just the title. */
        fun cleanTitle(e: Episode): String {
            val stripped = e.title.replace(PREFIX, "").trim()
            return stripped.ifBlank { "Episode ${e.number}" }
        }
    }

    private lateinit var item: SavedItem
    private lateinit var state: StateView
    private lateinit var body: View
    private lateinit var playButton: TextView
    private lateinit var listButton: ImageView
    private lateinit var seasonList: RecyclerView
    private lateinit var episodeList: RecyclerView

    private var details: Xtream.SeriesDetails? = null
    private var seasons: List<Int> = emptyList()
    private var selectedSeason = 0
    private var episodes: List<Episode> = emptyList()
    private var seasonJob: Job? = null
    private val seasonAdapter = SeasonAdapter()
    private val episodeAdapter = CardAdapter(this, null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        val parsed = intent.getStringExtra(EXTRA_ITEM)?.let { SavedItem.fromJson(JSONObject(it)) }
        if (parsed == null) {
            finish()
            return
        }
        item = parsed
        setContentView(R.layout.activity_series)
        state = StateView(findViewById(android.R.id.content))
        body = findViewById(R.id.series_body)
        playButton = findViewById(R.id.series_play)
        listButton = findViewById(R.id.series_list)
        seasonList = findViewById(R.id.series_seasons)
        episodeList = findViewById(R.id.series_episodes)

        seasonList.layoutManager = PillLayoutManager(this)
        seasonList.setHasFixedSize(true)
        seasonList.adapter = seasonAdapter
        // Up or down into the seasons lands on the season being shown, not the nearest pill (which would switch seasons).
        seasonList.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            if (new == null || new.parent !== seasonList || old?.parent === seasonList) return@addOnGlobalFocusChangeListener
            seasonJob?.cancel()
            if (seasonList.getChildAdapterPosition(new) != selectedSeason) {
                // It may be scrolled off screen.
                seasonList.post { seasonList.focusRow(selectedSeason) }
            }
        }
        seasonList.itemAnimator = null
        episodeList.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        episodeList.adapter = episodeAdapter
        episodeList.itemAnimator = null

        findViewById<TextView>(R.id.series_title).text = Titles.title(item.title)
        findViewById<TextView>(R.id.series_trailer).setOnClickListener {
            (providerTrailer ?: tmdbTrailer)?.let { TrailerActivity.open(this, it, item.title) }
        }
        findViewById<TextView>(R.id.series_meta).text = ""
        findViewById<TextView>(R.id.series_plot).text = ""
        item.image?.let { findViewById<ImageView>(R.id.series_backdrop).load(it) { crossfade(true) } }

        playButton.setOnClickListener { playNext() }
        listButton.setOnClickListener {
            val added = Prefs.toggleFavorite(item)
            toast(if (added) "Added to My List" else "Removed from My List")
            renderListButton()
        }
        renderListButton()
        load()
    }

    override fun onResume() {
        super.onResume()
        if (::playButton.isInitialized && details != null) {
            renderEpisodes()
            renderPlayButton()
        }
    }

    private fun renderListButton() {
        val inList = Prefs.isFavorite(item.key)
        listButton.setImageResource(if (inList) R.drawable.ic_check else R.drawable.ic_plus)
        listButton.contentDescription = if (inList) "In My List" else getString(R.string.add_to_my_list)
    }

    private fun load() {
        body.isInvisible = true
        state.loading("Loading episodes…")
        lifecycleScope.launch {
            try {
                val d = Details.series(item.id)
                details = d
                state.hide()
                body.isVisible = true
                if (d.name.isNotBlank()) findViewById<TextView>(R.id.series_title).text = Titles.title(d.name)
                if (tmdbBackdrop == null) (d.backdrop ?: d.cover)?.let { findViewById<ImageView>(R.id.series_backdrop).load(it) { crossfade(true) } }
                providerTrailer = Tmdb.youtubeId(d.trailer)
                findViewById<View>(R.id.series_trailer).isVisible = (providerTrailer ?: tmdbTrailer) != null
                loadTmdb(d.tmdb)
                val count = d.seasons.size
                val seasonText = when {
                    count == 0 -> null
                    count == 1 -> "1 Season"
                    else -> "$count Seasons"
                }
                findViewById<TextView>(R.id.series_meta).text =
                    listOfNotNull(d.year, d.genre, seasonText, d.rating?.let { "★ $it" }).joinToString("  ·  ")
                findViewById<TextView>(R.id.series_plot).text = tmdbPlot ?: d.plot.orEmpty()
                seasons = d.seasons
                if (seasons.isEmpty()) {
                    playButton.isVisible = false
                    findViewById<TextView>(R.id.series_plot).text =
                        "Your provider hasn't listed any episodes for this show yet."
                    listButton.requestFocus()
                    return@launch
                }
                seasonAdapter.notifyDataSetChanged()
                val target = resumeTarget()
                val startSeason = target?.let { t -> seasons.indexOf(t.first.season) }?.takeIf { it >= 0 } ?: 0
                showSeason(startSeason)
                seasonList.scrollToPosition(startSeason)
                target?.let { episodeList.scrollToPosition(it.second) }
                renderPlayButton()
                playButton.requestFocus()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.error(friendlyError(e)) { load() }
            }
        }
    }

    private fun seasonItems(season: Int): List<SavedItem> {
        val d = details ?: return emptyList()
        val name = findViewById<TextView>(R.id.series_title).text.toString()
        return d.episodes[season].orEmpty().map { Playback.episodeItem(it, item.id, name, d.cover ?: item.image) }
    }

    private fun showSeason(index: Int) {
        seasonJob?.cancel()
        val previous = selectedSeason
        selectedSeason = index.coerceIn(0, seasons.size - 1)
        seasonAdapter.notifyItemChanged(previous)
        seasonAdapter.notifyItemChanged(selectedSeason)
        episodes = details?.episodes?.get(seasons[selectedSeason]).orEmpty()
        renderEpisodes()
        episodeList.scrollToPosition(0)
    }

    private fun renderEpisodes() {
        val items = seasonItems(seasons.getOrNull(selectedSeason) ?: return)
        val history = Prefs.progressSnapshot()
        val cards = episodes.mapIndexed { i, e ->
            val saved = items[i]
            val p = history[saved.key]
            val minutes = (e.durationSecs / 60).takeIf { it > 0 }?.let { "$it min" }
            Card(
                saved, CardStyle.EPISODE,
                title = "${e.number}. ${cleanTitle(e)}",
                sub = if (p != null && p.second > 0) minutesLeft(p.first, p.second) else minutes,
                progress = if (p != null && p.second > 0) (p.first * 100 / p.second).toInt() else -1,
                watched = p == null && Prefs.isWatched(saved.key)
            )
        }
        val focusedPos = episodeList.findFocus()?.let { episodeList.findContainingViewHolder(it)?.bindingAdapterPosition }
        episodeAdapter.submit(null, cards)
        if (focusedPos != null && focusedPos >= 0) episodeList.post { episodeList.focusCard(focusedPos) }
    }

    /** The episode to offer on the main button: the one in progress, else the first not yet watched. */
    private fun resumeTarget(): Pair<Episode, Int>? {
        val d = details ?: return null
        val latest = Prefs.continueWatching().firstOrNull { it.item.kind == Kind.EPISODE && it.item.parentId == item.id }
        if (latest != null) {
            for (s in d.seasons) {
                val list = d.episodes[s].orEmpty()
                val i = list.indexOfFirst { it.id == latest.item.id }
                if (i >= 0) return list[i] to i
            }
        }
        for (s in d.seasons) {
            val list = d.episodes[s].orEmpty()
            val i = list.indexOfFirst { !Prefs.isWatched("EPISODE:${it.id}") }
            if (i >= 0) return list[i] to i
        }
        val first = d.seasons.firstOrNull()?.let { d.episodes[it]?.firstOrNull() } ?: return null
        return first to 0
    }

    private fun renderPlayButton() {
        val target = resumeTarget()
        if (target == null) {
            playButton.isVisible = false
            return
        }
        val e = target.first
        val inProgress = Prefs.progressOf("EPISODE:${e.id}") != null
        playButton.isVisible = true
        playButton.text = "${if (inProgress) "Resume" else "Play"} ${Playback.episodeLabel(e)}"
    }

    /** This season from the chosen episode on, then the later seasons, so the next one always follows. */
    private fun queueFrom(season: Int): List<SavedItem> = seasons.drop(seasons.indexOf(season).coerceAtLeast(0)).flatMap { seasonItems(it) }

    private fun playNext() {
        val target = resumeTarget() ?: return
        val season = target.first.season
        Playback.playEpisodes(this, queueFrom(season), target.second)
    }

    override fun onCardClick(card: Card, rail: Rail?, index: Int) {
        Playback.playEpisodes(this, queueFrom(seasons[selectedSeason]), index)
    }

    // ---- TMDB: pictures, description, rating, trailer ----

    private var providerTrailer: String? = null
    private var tmdbTrailer: String? = null
    private var tmdbBackdrop: String? = null
    private var tmdbPlot: String? = null
    private var tmdbStarted = false

    private fun loadTmdb(providerId: String?) {
        if (tmdbStarted) return
        tmdbStarted = true
        lifecycleScope.launch {
            if (!(Tmdb.enabled || Tmdb.check(false))) return@launch
            val lookup = Tmdb.lookupOf(item.copy(tmdb = item.tmdb ?: providerId)) ?: return@launch
            var brief = Tmdb.artFor(lookup)
            var waited = 0
            while (brief == null && waited < 8) {
                delay(400)
                brief = Tmdb.artFor(lookup)
                waited++
            }
            if (brief == null) return@launch
            tmdbBackdrop = Tmdb.img(brief.backdrop, "w1280")
            tmdbBackdrop?.let { findViewById<ImageView>(R.id.series_backdrop).load(it) { crossfade(true) } }
            brief.overview?.let { tmdbPlot = it; if (seasons.isNotEmpty() || details == null) findViewById<TextView>(R.id.series_plot).text = it }
            val d = Tmdb.details("tv", brief.id) ?: return@launch
            tmdbTrailer = d.trailer
            findViewById<View>(R.id.series_trailer).isVisible = (providerTrailer ?: tmdbTrailer) != null
            val count = details?.seasons?.size ?: 0
            findViewById<TextView>(R.id.series_meta).text = listOfNotNull(
                if (d.brief.year > 0) d.brief.year.toString() else details?.year, d.cert,
                d.genres.take(2).joinToString(", ").ifBlank { null },
                if (count == 1) "1 Season" else if (count > 1) "$count Seasons" else null,
                d.brief.rating?.let { "★ $it" }
            ).joinToString("  ·  ")
        }
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean {
        // ☰ away from the episodes: "Wrong match?" for the pictures and details.
        if (keyCode == android.view.KeyEvent.KEYCODE_MENU && Tmdb.enabled && !episodeList.hasFocus()) {
            TmdbMatch.choose(this, Tmdb.lookupOf(item) ?: return true) { recreate() }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onCardMenu(card: Card, rail: Rail?, index: Int) {
        val episode = episodes.getOrNull(index) ?: return
        AlertDialog.Builder(this)
            .setTitle("${Playback.episodeLabel(episode)} · ${cleanTitle(episode)}")
            .setItems(arrayOf("Play", "Play from the beginning")) { _, which ->
                Playback.playEpisodes(this, queueFrom(seasons[selectedSeason]), index, fromStart = which == 1)
            }
            .show()
    }

    private inner class SeasonAdapter : RecyclerView.Adapter<SeasonAdapter.Holder>() {
        inner class Holder(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun getItemCount(): Int = seasons.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_pill, parent, false) as TextView
            val h = Holder(view)
            view.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p == RecyclerView.NO_POSITION) return@setOnClickListener
                if (p != selectedSeason) showSeason(p)
                episodeList.post { episodeList.focusCard(0) }
            }
            view.setOnFocusChangeListener { _, hasFocus ->
                val p = h.bindingAdapterPosition
                if (!hasFocus || p == RecyclerView.NO_POSITION || p == selectedSeason) return@setOnFocusChangeListener
                seasonJob?.cancel()
                seasonJob = lifecycleScope.launch {
                    delay(220)
                    showSeason(p)
                }
            }
            return h
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val season = seasons[position]
            holder.text.text = if (season > 0) "Season $season" else if (seasons.size > 1) "Specials" else "Episodes"
            holder.text.isSelected = position == selectedSeason
        }
    }
}
