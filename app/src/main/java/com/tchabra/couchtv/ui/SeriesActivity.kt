package com.tchabra.couchtv.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Episode
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Xtream
import com.tchabra.couchtv.util.formatDuration
import com.tchabra.couchtv.util.friendlyError
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

class SeriesActivity : AppCompatActivity() {
    companion object {
        private const val EXTRA_ITEM = "item"

        fun start(ctx: Context, item: SavedItem) {
            ctx.startActivity(Intent(ctx, SeriesActivity::class.java).putExtra(EXTRA_ITEM, item.toJson().toString()))
        }
    }

    private lateinit var item: SavedItem
    private lateinit var state: StateView
    private lateinit var body: View
    private lateinit var seasonList: RecyclerView
    private lateinit var episodeList: RecyclerView
    private lateinit var episodeHeader: TextView
    private lateinit var episodePlot: TextView
    private lateinit var favButton: TextView

    private var episodesBySeason: Map<Int, List<Episode>> = emptyMap()
    private var cover: String? = null

    private val seasonAdapter = RowAdapter<Int>(
        bind = { s ->
            val count = episodesBySeason[s]?.size ?: 0
            RowAdapter.Row(if (s > 0) "Season $s" else "Episodes", sub = "$count episodes")
        },
        onClick = { s, i ->
            showSeason(s, i)
            episodeList.focusRow(firstUnwatched())
        },
        onFocus = { s, i -> if (i != seasonAdapterSelected()) showSeason(s, i) }
    )

    private val episodeAdapter = RowAdapter<Episode>(
        bind = { e ->
            val progress = Prefs.progressOf("EPISODE:${e.id}")
            val sub = when {
                progress != null -> "Resume from ${formatDuration(progress.first)} of ${formatDuration(progress.second)}"
                e.durationSecs > 0 -> "${e.durationSecs / 60} min"
                else -> null
            }
            RowAdapter.Row(title = e.title, num = if (e.number > 0) "E${e.number}" else null, sub = sub)
        },
        onClick = { _, i -> playFrom(i) },
        onFocus = { e, _ -> episodePlot.text = e.plot ?: "No description." },
        onLeft = {
            seasonList.focusRow(seasonAdapterSelected().coerceAtLeast(0))
            true
        }
    )

    private fun seasonAdapterSelected(): Int = seasonAdapter.selectedIndex

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        val parsed = intent.getStringExtra(EXTRA_ITEM)?.let { SavedItem.fromJson(JSONObject(it)) }
        if (parsed == null) {
            finish()
            return
        }
        item = parsed
        cover = item.image
        setContentView(R.layout.activity_series)
        val root = findViewById<View>(android.R.id.content)
        state = StateView(root)
        body = findViewById(R.id.series_body)
        seasonList = findViewById(R.id.series_seasons)
        episodeList = findViewById(R.id.series_episodes)
        episodeHeader = findViewById(R.id.series_ep_header)
        episodePlot = findViewById(R.id.series_ep_plot)
        favButton = findViewById(R.id.series_fav)

        seasonList.layoutManager = LinearLayoutManager(this)
        seasonList.adapter = seasonAdapter
        seasonList.itemAnimator = null
        episodeList.layoutManager = LinearLayoutManager(this)
        episodeList.adapter = episodeAdapter
        episodeList.itemAnimator = null

        findViewById<TextView>(R.id.series_title).text = item.title
        item.image?.let { findViewById<ImageView>(R.id.series_cover).load(it) { crossfade(true) } }
        favButton.setOnClickListener {
            val added = Prefs.toggleFavorite(item)
            toast(if (added) "Added to Favorites" else "Removed from Favorites")
            renderFav()
        }
        renderFav()
        load()
    }

    override fun onResume() {
        super.onResume()
        if (::favButton.isInitialized) {
            episodeAdapter.notifyDataSetChanged()
            renderFav()
        }
    }

    private fun renderFav() {
        favButton.text = if (Prefs.isFavorite(item.key)) "★ In Favorites" else "☆ Add to Favorites"
    }

    private fun load() {
        val acc = Prefs.account ?: return
        body.isInvisible = true
        state.loading("Loading episodes…")
        lifecycleScope.launch {
            try {
                val d = Xtream.seriesDetails(acc, item.id)
                state.hide()
                body.isVisible = true
                if (d.name.isNotBlank()) findViewById<TextView>(R.id.series_title).text = d.name
                d.cover?.let {
                    cover = it
                    findViewById<ImageView>(R.id.series_cover).load(it) { crossfade(true) }
                }
                d.backdrop?.let { findViewById<ImageView>(R.id.series_backdrop).load(it) { crossfade(true) } }
                findViewById<TextView>(R.id.series_meta).text =
                    listOfNotNull(d.year, d.genre, d.rating?.let { "★ $it" }, "${d.seasons.size} seasons")
                        .joinToString("  ·  ")
                findViewById<TextView>(R.id.series_plot).text = d.plot.orEmpty()
                episodesBySeason = d.episodes
                if (d.seasons.isEmpty()) {
                    episodeHeader.text = "No episodes"
                    episodePlot.text = "The provider hasn't listed any episodes for this show."
                    favButton.requestFocus()
                    return@launch
                }
                seasonAdapter.submit(d.seasons)
                val resumeSeason = d.seasons.indexOfFirst { s ->
                    d.episodes[s].orEmpty().any { Prefs.progressOf("EPISODE:${it.id}") != null }
                }.takeIf { it >= 0 } ?: 0
                showSeason(d.seasons[resumeSeason], resumeSeason)
                episodeList.focusRow(firstUnwatched())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.error(friendlyError(e)) { load() }
            }
        }
    }

    private fun showSeason(season: Int, index: Int) {
        seasonAdapter.select(index)
        val episodes = episodesBySeason[season].orEmpty()
        episodeHeader.text = if (season > 0) "Season $season · ${episodes.size} episodes" else "${episodes.size} episodes"
        episodeAdapter.submit(episodes)
        episodeList.scrollToPosition(0)
        episodePlot.text = episodes.firstOrNull()?.plot ?: ""
    }

    private fun firstUnwatched(): Int {
        val list = episodeAdapter.items
        val resumeAt = list.indexOfFirst { Prefs.progressOf("EPISODE:${it.id}") != null }
        return if (resumeAt >= 0) resumeAt else 0
    }

    private fun playFrom(index: Int) {
        val episodes = episodeAdapter.items
        val showName = findViewById<TextView>(R.id.series_title).text.toString()
        val items = episodes.mapNotNull { e ->
            val saved = SavedItem(
                kind = Kind.EPISODE,
                id = e.id,
                title = e.title,
                image = e.image ?: cover,
                ext = e.ext,
                parentId = item.id,
                subtitle = showName
            )
            Playback.vodItem(saved)
        }
        if (items.isEmpty()) return
        val start = index.coerceIn(0, items.size - 1)
        val position = Prefs.progressOf(items[start].saved.key)?.first ?: 0L
        Playback.start(this, items, start, position)
    }
}
