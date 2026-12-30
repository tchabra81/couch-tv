package com.tchabra.couchtv.ui

import android.widget.LinearLayout
import com.tchabra.couchtv.data.Arrange
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Titles
import com.tchabra.couchtv.data.Tmdb
import com.tchabra.couchtv.util.dp
import kotlinx.coroutines.delay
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
    private lateinit var trailerButton: TextView
    private val moreAdapter = CardAdapter(this, null)
    /** The copy picked in Versions; the page's own item stays the one that was opened. */
    private var base: SavedItem? = null
    private var providerTrailer: String? = null
    private var tmdbTrailer: String? = null
    private var tmdbOn = false
    /** TMDB filled in the cast and director; the provider's late details leave them alone. */
    private var tmdbPeople = false
    /** The file type the provider's details gave for the copy that was opened. */
    private var baseExt: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        val parsed = intent.getStringExtra(EXTRA_ITEM)?.let { SavedItem.fromJson(JSONObject(it)) }
        if (parsed == null) {
            finish()
            return
        }
        item = parsed
        base = parsed
        setContentView(R.layout.activity_movie)
        trailerButton = findViewById(R.id.movie_trailer)
        trailerButton.setOnClickListener { (providerTrailer ?: tmdbTrailer)?.let { TrailerActivity.open(this, it, Titles.title(item.title)) } }
        playButton = findViewById(R.id.movie_play)
        restartButton = findViewById(R.id.movie_restart)
        listButton = findViewById(R.id.movie_list)
        progressRow = findViewById(R.id.movie_progress_row)
        progress = findViewById(R.id.movie_progress)
        progressText = findViewById(R.id.movie_progress_text)

        findViewById<TextView>(R.id.movie_title).text = Titles.title(item.title)
        findViewById<TextView>(R.id.movie_meta).text = ""
        findViewById<TextView>(R.id.movie_plot).text = ""
        findViewById<TextView>(R.id.movie_people).isVisible = false

        val more = findViewById<RecyclerView>(R.id.movie_more_list)
        more.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        more.adapter = moreAdapter
        more.itemAnimator = null
        findViewById<View>(R.id.movie_more).addOnLayoutChangeListener { _, _, top, _, _, _, oldTop, _, _ -> if (top != oldTop) fitColumn() }

        playButton.setOnClickListener { play(fromStart = false) }
        restartButton.setOnClickListener { play(fromStart = true) }
        listButton.setOnClickListener {
            val added = Prefs.toggleFavorite(base ?: item)
            toast(if (added) "Added to My List" else "Removed from My List")
            renderListButton()
        }
        renderListButton()
        renderProgress()
        playButton.requestFocus()
        loadDetails()
        loadVersions()
        loadTmdb()
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean {
        // ☰: "Wrong match?" for the pictures and details.
        if (keyCode == android.view.KeyEvent.KEYCODE_MENU && Tmdb.enabled && currentFocus?.parent !== findViewById(R.id.movie_more_list)) {
            TmdbMatch.choose(this, Tmdb.lookupOf(base ?: item) ?: return true) { recreate() }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    /** Keeps the text column clear of "More like this": whatever doesn't fit goes, the least important first. */
    private fun fitColumn() {
        val column = findViewById<View>(R.id.movie_column)
        column.removeCallbacks(fitNow)
        column.post(fitNow)
    }

    private val fitNow = Runnable {
        val column = findViewById<View>(R.id.movie_column)
        val more = findViewById<View>(R.id.movie_more)
        val tagline = findViewById<TextView>(R.id.movie_tagline)
        val plot = findViewById<TextView>(R.id.movie_plot)
        val people = findViewById<TextView>(R.id.movie_people)
        val title = findViewById<TextView>(R.id.movie_title)
        val logo = findViewById<ImageView>(R.id.movie_logo)
        if (column.width == 0) return@Runnable
        val bottom = if (more.isVisible && more.top > 0) more.top else (column.parent as View).height - dp(10)
        val room = bottom - dp(12) - column.top
        tagline.isVisible = !tagline.text.isNullOrBlank()
        people.isVisible = !people.text.isNullOrBlank()
        plot.maxLines = 3
        title.maxLines = 2
        logo.maxHeight = dp(90)
        val width = View.MeasureSpec.makeMeasureSpec(column.width, View.MeasureSpec.EXACTLY)
        fun fits(): Boolean {
            column.measure(width, View.MeasureSpec.UNSPECIFIED)
            return column.measuredHeight <= room
        }
        val steps = listOf<() -> Unit>({ tagline.isVisible = false }, { plot.maxLines = 2 }, { people.isVisible = false }, { logo.maxHeight = dp(60) }, { title.maxLines = 1 }, { plot.maxLines = 1 })
        for (step in steps) {
            if (fits()) break
            step()
        }
        column.requestLayout()
    }

    private fun renderTrailer() {
        trailerButton.isVisible = (providerTrailer ?: tmdbTrailer) != null
    }

    /** Copies of this movie the provider lists (4K, other languages): one card, with a choice here. */
    private fun loadVersions() {
        lifecycleScope.launch {
            val section = try {
                Library.movies(this@MovieActivity)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@launch
            }
            val copies = withContext(Dispatchers.Default) {
                section.items.firstOrNull { it.id.toString() == item.id }?.let { Titles.copiesOf(section.items, it) }.orEmpty()
            }
            if (copies.size < 2) return@launch
            // Start on the copy that was being watched, wherever it was started.
            copies.firstOrNull { Prefs.progressOf("MOVIE:${it.id}") != null }?.let { if (it.id.toString() != item.id) item = SavedItem.of(it) }
            renderProgress()
            val button = findViewById<TextView>(R.id.movie_version)
            fun label() {
                val m = copies.firstOrNull { it.id.toString() == item.id } ?: copies.first()
                button.text = "${Titles.versionShort(m)}  ▾"
            }
            label()
            button.isVisible = true
            fitColumn()
            button.setOnClickListener {
                val current = copies.indexOfFirst { it.id.toString() == item.id }.coerceAtLeast(0)
                androidx.appcompat.app.AlertDialog.Builder(this@MovieActivity)
                    .setTitle("Which copy to play")
                    .setSingleChoiceItems(copies.map { Titles.versionLabel(it) }.toTypedArray(), current) { d, which ->
                        item = SavedItem.of(copies[which]).let { picked -> if (picked.id == base?.id && baseExt != null) picked.copy(ext = baseExt) else picked }
                        label()
                        renderProgress()
                        d.dismiss()
                    }
                    .show()
            }
        }
    }

    /** Pictures, title art, tagline, cast, trailer and "More like this" from TMDB, when it's set up. */
    private fun loadTmdb() {
        lifecycleScope.launch {
            tmdbOn = Tmdb.enabled || Tmdb.check(false)
            val lookup = Tmdb.lookupOf(base ?: item)
            var brief = Tmdb.artFor(lookup)
            // A first lookup is batched; wait a moment for it.
            var waited = 0
            while (tmdbOn && brief == null && waited < 8) {
                delay(400)
                brief = Tmdb.artFor(lookup)
                waited++
            }
            val credit = findViewById<TextView>(R.id.movie_credit)
            if (tmdbOn) {
                credit.text = if (brief != null) "Info and pictures from TMDB  ·  ☰ Wrong match?" else "Not found on TMDB  ·  ☰ Find it"
                credit.isVisible = true
            }
            if (brief == null) {
                loadMoreLikeThis(null)
                return@launch
            }
            Tmdb.img(brief.backdrop, "w1280")?.let { findViewById<ImageView>(R.id.movie_backdrop).load(it) { crossfade(true) } }
            brief.overview?.let { findViewById<TextView>(R.id.movie_plot).text = it }
            val d = Tmdb.details("movie", brief.id)
            loadMoreLikeThis(brief.id)
            if (d == null) return@launch
            tmdbTrailer = d.trailer
            renderTrailer()
            d.tagline?.let { t -> findViewById<TextView>(R.id.movie_tagline).text = t }
            val meta = listOfNotNull(
                (if (d.brief.year > 0) d.brief.year.toString() else null), d.cert,
                d.runtime.takeIf { it > 0 }?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" },
                d.genres.take(3).joinToString(", ").ifBlank { null },
                d.brief.rating?.let { "★ $it" },
                Titles.clean(item.title).let { c -> listOfNotNull(Titles.badge(item.title), if (c.hdr) "HDR" else null).joinToString(" ").ifBlank { null } }
            )
            findViewById<TextView>(R.id.movie_meta).text = meta.joinToString("  ·  ")
            val people = listOfNotNull(
                d.cast.take(4).joinToString(", ") { it.name }.ifBlank { null }?.let { "Starring  $it" },
                d.by?.let { "Director  $it" }
            )
            if (people.isNotEmpty()) tmdbPeople = true
            findViewById<TextView>(R.id.movie_people).apply {
                text = people.joinToString("   ·   ")
                isVisible = people.isNotEmpty()
            }
            fitColumn()
            Tmdb.img(d.logo, "w500")?.let { url ->
                val logo = findViewById<ImageView>(R.id.movie_logo)
                logo.load(url) {
                    listener(onSuccess = { _, _ ->
                        logo.isVisible = true
                        findViewById<TextView>(R.id.movie_title).isVisible = false
                        fitColumn()
                    })
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::playButton.isInitialized) renderProgress()
    }

    private fun renderListButton() {
        val inList = Prefs.isFavorite((base ?: item).key)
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
        fitColumn()
    }

    private fun loadDetails() {
        lifecycleScope.launch {
            try {
                val d = Details.movie(item.id)
                if (d.name.isNotBlank()) findViewById<TextView>(R.id.movie_title).text = Titles.title(d.name)
                // These details are for the copy that was opened; leave a different picked copy alone.
                if (d.ext.isNotBlank()) baseExt = d.ext
                if (d.ext.isNotBlank() && item.id == base?.id && d.ext != item.ext) item = item.copy(ext = d.ext)
                providerTrailer = Tmdb.youtubeId(d.trailer)
                renderTrailer()
                // TMDB's line, when it's there, says more.
                if (!tmdbPeople) findViewById<TextView>(R.id.movie_meta).text = listOfNotNull(
                    d.year, shortDuration(d.duration), d.genre, d.rating?.let { "★ $it" }
                ).joinToString("  ·  ")
                if (findViewById<TextView>(R.id.movie_plot).text.isNullOrBlank()) findViewById<TextView>(R.id.movie_plot).text = d.plot.orEmpty()
                fitColumn()
                if (tmdbPeople) return@launch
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
                if (Tmdb.artFor(base ?: item)?.backdrop == null) (d.backdrop ?: d.image ?: item.image)?.let {
                    findViewById<ImageView>(R.id.movie_backdrop).load(it) { crossfade(true) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Only worth saying when TMDB hasn't filled the page already.
                if (Tmdb.artFor(base ?: item) == null) {
                    val plot = findViewById<TextView>(R.id.movie_plot)
                    if (plot.text.isNullOrBlank()) plot.text = "Couldn't load the details: ${friendlyError(e)}"
                    item.image?.let { findViewById<ImageView>(R.id.movie_backdrop).load(it) }
                    fitColumn()
                }
            }
        }
    }

    /** TMDB's recommendations that are in the library, else the newest in the same category. */
    private fun loadMoreLikeThis(tmdbId: Int?) {
        lifecycleScope.launch {
            val section = try {
                Library.movies(this@MovieActivity)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@launch
            }
            val similar = tmdbId?.let { Tmdb.similar("movie", it) }.orEmpty()
            val cards = withContext(Dispatchers.Default) {
                val visible = Titles.oneEach(Arrange.visible(Kind.MOVIE, section) { it.categoryId })
                val self = Titles.movieKey(section.items.firstOrNull { it.id.toString() == item.id } ?: return@withContext emptyList<Card>())
                if (similar.isNotEmpty()) {
                    val find = Tmdb.libraryIndex(visible, { it.name }, { it.tmdb }, { it.year })
                    val picks = similar.mapNotNull { find(it) }.filter { Titles.movieKey(it) != self }.distinctBy { it.id }.take(20)
                    if (picks.size >= 3) return@withContext picks.map { Card(SavedItem.of(it), CardStyle.POSTER_SMALL, title = Titles.title(it.name)) }
                }
                val category = base?.parentId ?: section.items.firstOrNull { it.id.toString() == item.id }?.categoryId
                    ?: return@withContext emptyList<Card>()
                Titles.oneEach(section.itemsFor(category))
                    .filter { Titles.movieKey(it) != self }
                    .sortedByDescending { it.added }
                    .take(20)
                    .map { Card(SavedItem.of(it), CardStyle.POSTER_SMALL, title = Titles.title(it.name)) }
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

