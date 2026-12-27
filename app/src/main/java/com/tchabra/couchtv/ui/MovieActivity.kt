package com.tchabra.couchtv.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Details
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.util.friendlyError
import com.tchabra.couchtv.util.minutesLeft
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class MovieActivity : AppCompatActivity(), CardActions {

    companion object {
        private const val EXTRA_ITEM = "item"

        fun open(ctx: Context, item: SavedItem) {
            ctx.startActivity(Intent(ctx, MovieActivity::class.java).putExtra(EXTRA_ITEM, item.toJson().toString()))
        }

        /** "01:52:00" or "112 min" → "1h 52m". */
        fun shortDuration(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split(":").mapNotNull { it.trim().toIntOrNull() }
            if (parts.size >= 2) {
                val h = parts[0]
                val m = parts[1]
                return if (h > 0) "${h}h ${m}m" else "${m}m"
            }
            return raw.trim()
        }
    }

    private lateinit var item: SavedItem
    private lateinit var playButton: TextView
    private lateinit var restartButton: TextView
    private lateinit var listButton: ImageView
    private lateinit var progressRow: View
    private lateinit var progress: ProgressBar
    private lateinit var progressText: TextView
    private val moreAdapter = CardAdapter(this, null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        val parsed = intent.getStringExtra(EXTRA_ITEM)?.let { SavedItem.fromJson(JSONObject(it)) }
        if (parsed == null) {
            finish()
            return
        }
        item = parsed
        setContentView(R.layout.activity_movie)
        playButton = findViewById(R.id.movie_play)
        restartButton = findViewById(R.id.movie_restart)
        listButton = findViewById(R.id.movie_list)
        progressRow = findViewById(R.id.movie_progress_row)
        progress = findViewById(R.id.movie_progress)
        progressText = findViewById(R.id.movie_progress_text)

        findViewById<TextView>(R.id.movie_title).text = item.title
        findViewById<TextView>(R.id.movie_meta).text = ""
        findViewById<TextView>(R.id.movie_plot).text = ""
        findViewById<TextView>(R.id.movie_people).isVisible = false

        val more = findViewById<RecyclerView>(R.id.movie_more_list)
        more.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        more.adapter = moreAdapter
        more.itemAnimator = null

        playButton.setOnClickListener { play(fromStart = false) }
        restartButton.setOnClickListener { play(fromStart = true) }
        listButton.setOnClickListener {
            val added = Prefs.toggleFavorite(item)
            toast(if (added) "Added to My List" else "Removed from My List")
            renderListButton()
        }
        renderListButton()
        renderProgress()
        playButton.requestFocus()
        loadDetails()
        loadMoreLikeThis()
    }

    override fun onResume() {
        super.onResume()
        if (::playButton.isInitialized) renderProgress()
    }

    private fun renderListButton() {
        val inList = Prefs.isFavorite(item.key)
        listButton.setImageResource(if (inList) R.drawable.ic_check else R.drawable.ic_plus)
        listButton.contentDescription = if (inList) "In My List" else getString(R.string.add_to_my_list)
    }

    private fun renderProgress() {
        val p = Prefs.progressOf(item.key)
        if (p != null && p.second > 0) {
            playButton.text = "Resume"
            restartButton.isVisible = true
            progressRow.isVisible = true
            progress.progress = (p.first * 100 / p.second).toInt()
            progressText.text = minutesLeft(p.first, p.second)
        } else {
            playButton.text = "Play"
            restartButton.isVisible = false
            progressRow.isVisible = false
        }
    }

    private fun loadDetails() {
        lifecycleScope.launch {
            try {
                val d = Details.movie(item.id)
                if (d.name.isNotBlank()) findViewById<TextView>(R.id.movie_title).text = d.name
                if (d.ext.isNotBlank() && d.ext != item.ext) item = item.copy(ext = d.ext)
                findViewById<TextView>(R.id.movie_meta).text = listOfNotNull(
                    d.year, shortDuration(d.duration), d.genre, d.rating?.let { "★ $it" }
                ).joinToString("  ·  ")
                findViewById<TextView>(R.id.movie_plot).text = d.plot.orEmpty()
                val people = listOfNotNull(
                    d.director?.takeIf { it.isNotBlank() }?.let { "Director  $it" },
                    d.cast?.takeIf { it.isNotBlank() }?.let { cast ->
                        "Starring  " + cast.split(",").map { it.trim() }.filter { it.isNotEmpty() }.take(4).joinToString(", ")
                    }
                )
                findViewById<TextView>(R.id.movie_people).apply {
                    text = people.joinToString("\n")
                    isVisible = people.isNotEmpty()
                }
                (d.backdrop ?: d.image ?: item.image)?.let {
                    findViewById<ImageView>(R.id.movie_backdrop).load(it) { crossfade(true) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                findViewById<TextView>(R.id.movie_plot).text = "Couldn't load the details: ${friendlyError(e)}"
                item.image?.let { findViewById<ImageView>(R.id.movie_backdrop).load(it) }
            }
        }
    }

    private fun loadMoreLikeThis() {
        lifecycleScope.launch {
            val section = try {
                Library.movies(this@MovieActivity)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@launch
            }
            val cards = withContext(Dispatchers.Default) {
                val category = item.parentId ?: section.items.firstOrNull { it.id.toString() == item.id }?.categoryId
                    ?: return@withContext emptyList<Card>()
                section.itemsFor(category)
                    .filter { it.id.toString() != item.id }
                    .sortedByDescending { it.added }
                    .take(20)
                    .map { Card(SavedItem.of(it), CardStyle.POSTER_SMALL) }
            }
            moreAdapter.submit(null, cards)
            findViewById<View>(R.id.movie_more).isVisible = cards.isNotEmpty()
        }
    }

    private fun play(fromStart: Boolean) {
        if (fromStart) Prefs.removeProgress(item.key)
        val p = Playback.vodItem(item) ?: return
        val position = if (fromStart) 0L else Prefs.progressOf(item.key)?.first ?: 0L
        Playback.start(this, listOf(p), 0, position)
    }

    override fun onCardClick(card: Card, rail: Rail?, index: Int) {
        open(this, card.item)
    }

    override fun onCardMenu(card: Card, rail: Rail?, index: Int) {
        val added = Prefs.toggleFavorite(card.item)
        toast(if (added) "Added ${card.item.title} to My List" else "Removed ${card.item.title} from My List")
    }
}

