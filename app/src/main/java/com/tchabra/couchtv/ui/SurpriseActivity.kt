package com.tchabra.couchtv.ui

import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import com.tchabra.couchtv.data.Section
import coil.request.ImageRequest
import coil.imageLoader
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import coil.load
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Details
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.Moods
import com.tchabra.couchtv.data.Movie
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Titles
import com.tchabra.couchtv.data.Tmdb
import com.tchabra.couchtv.util.friendlyError
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** "Surprise me": one unwatched, well-rated movie, ready to play. ⏩ (or Spin again) picks another; ☰ opens its page. */
/** The next "Surprise me", picked ahead of time with its picture already on the TV. */
object NextSurprise {
    private class Ready(val section: Section<Movie>, val version: Int, val movie: Movie)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var ready: Ready? = null
    private var job: Job? = null

    fun take(s: Section<Movie>, avoid: Set<String>): Movie? {
        val r = ready ?: return null
        ready = null
        val fits = r.section === s && r.version == Prefs.arrangeVersion && Titles.movieKey(r.movie) !in avoid && Moods.stillFits(r.movie)
        return r.movie.takeIf { fits }
    }

    fun prepare(ctx: Context, avoid: Set<String> = emptySet(), wait: Long = 0) {
        val s = Library.movieSection ?: return
        val app = ctx.applicationContext
        job?.cancel()
        job = scope.launch {
            delay(wait)
            val version = Prefs.arrangeVersion
            val m = Moods.surprise(s, avoid) ?: return@launch
            ready = Ready(s, version, m)
            val item = SavedItem.of(m)
            var art = Tmdb.artFor(item)
            for (i in 1..12) {
                if (art != null || !Tmdb.enabled) break
                delay(400)
                art = Tmdb.artFor(item)
            }
            Tmdb.img(art?.backdrop, "w1280")?.let { app.imageLoader.enqueue(ImageRequest.Builder(app).data(it).size(1280, 720).build()) }
        }
    }
}

class SurpriseActivity : AppCompatActivity() {
    companion object {
        private const val SPIN = "Spin again"

        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, SurpriseActivity::class.java))
    }

    private val shown = HashSet<String>()
    private var spins = 0
    private var current: SavedItem? = null
    private var trailer: String? = null
    private var job: Job? = null

    private lateinit var title: TextView
    private lateinit var meta: TextView
    private lateinit var plot: TextView
    private lateinit var backdrop: ImageView
    private lateinit var trailerButton: TextView
    private lateinit var spinButton: TextView
    private lateinit var listButton: ImageView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        // The movie page's layout, with Spin again where Start over usually is.
        setContentView(R.layout.activity_movie)
        title = findViewById(R.id.movie_title)
        meta = findViewById(R.id.movie_meta)
        plot = findViewById(R.id.movie_plot)
        backdrop = findViewById(R.id.movie_backdrop)
        trailerButton = findViewById(R.id.movie_trailer)
        listButton = findViewById(R.id.movie_list)
        findViewById<View>(R.id.movie_more).isVisible = false
        findViewById<View>(R.id.movie_people).isVisible = false
        findViewById<TextView>(R.id.movie_crumb).text = "Surprise me"
        findViewById<TextView>(R.id.movie_credit).apply {
            text = "▶▶ spin again  ·  ☰ more about it"
            isVisible = true
        }
        val play = findViewById<TextView>(R.id.movie_play)
        play.text = "Play"
        play.setOnClickListener { current?.let { Playback.resume(this, it) } }
        spinButton = findViewById(R.id.movie_restart)
        spinButton.apply {
            text = SPIN
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_dice, 0, 0, 0)
            isVisible = true
            setOnClickListener { spin() }
        }
        trailerButton.setOnClickListener { val c = current; trailer?.let { if (c != null) TrailerActivity.open(this, it, c.title) } }
        listButton.setOnClickListener {
            val c = current ?: return@setOnClickListener
            toast(if (Prefs.toggleFavorite(c)) "Added to My List" else "Removed from My List")
            renderList()
        }
        play.requestFocus()
        spin()
    }

    private fun renderList() {
        val inList = current?.let { Prefs.isFavorite(it.key) } == true
        listButton.setImageResource(if (inList) R.drawable.ic_check else R.drawable.ic_plus)
    }

    private var picking = false
    private var hasArt = false

    /** TMDB's match for the movie on screen may arrive a moment after it's shown. */
    private val artArrived: () -> Unit = {
        val item = current
        if (item != null && !hasArt && !picking) Tmdb.artFor(item)?.let { art ->
            showArt(art)
            if (trailer == null) {
                job?.cancel()
                job = lifecycleScope.launch { fill(item) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        Tmdb.addListener(artArrived)
        artArrived()
        // It may have been added to My List on its own page.
        if (current != null) renderList()
    }

    override fun onPause() {
        Tmdb.removeListener(artArrived)
        super.onPause()
    }

    private fun spin() {
        // One pick at a time, however often the button is pressed.
        if (picking) return
        picking = true
        job?.cancel()
        val began = android.os.SystemClock.elapsedRealtime()
        job = lifecycleScope.launch {
            // Only said when there's a wait.
            val saying = launch {
                delay(250)
                spinButton.text = "Picking…"
            }
            try {
                pickNext()
            } finally {
                saying.cancel()
                android.util.Log.i("CouchTV", "surprise ready in ${android.os.SystemClock.elapsedRealtime() - began} ms")
                picking = false
                spinButton.text = SPIN
            }
            current?.let { fill(it) }
        }
    }

    private suspend fun pickNext() {
        val s = try {
            Library.movies(this@SurpriseActivity)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            plot.text = "Couldn't load your movies: ${friendlyError(e)}"
            return
        }
        val m = NextSurprise.take(s, shown) ?: Moods.surprise(s, shown) ?: Moods.surprise(s, emptySet<String>().also { shown.clear() })
        if (m == null) {
            title.text = "Nothing to pick"
            plot.text = "You've watched everything that's shown. Hidden categories aren't picked from."
            return
        }
        shown += Titles.movieKey(m)
        spins++
        show(m)
        NextSurprise.prepare(this, HashSet(shown))
    }

    private fun show(m: Movie) {
        val item = SavedItem.of(m)
        current = item
        trailer = null
        // Hiding the button the remote is on would leave it nowhere.
        if (trailerButton.isFocused) spinButton.requestFocus()
        trailerButton.isVisible = false
        renderList()
        val c = Titles.clean(m.name)
        findViewById<TextView>(R.id.movie_crumb).text = if (spins > 1) "Surprise me · pick $spins" else "Surprise me"
        title.text = c.title
        val art = Tmdb.artFor(item)
        meta.text = listOfNotNull((if (c.year > 0) c.year else m.year).takeIf { it > 0 }?.toString(), (art?.rating?.toString() ?: m.rating)?.let { "★ $it" }, Titles.badge(m.name)).joinToString("  ·  ")
        plot.text = ""
        backdrop.setImageDrawable(null)
        hasArt = false
        art?.let { showArt(it) }
    }

    private fun showArt(art: Tmdb.Brief) {
        hasArt = true
        art.overview?.let { plot.text = it }
        Tmdb.img(art.backdrop, "w1280")?.let { backdrop.load(it) { crossfade(true) } }
        if (art.rating != null && !meta.text.contains("★")) meta.text = listOf(meta.text.toString(), "★ ${art.rating}").filter { it.isNotBlank() }.joinToString("  ·  ")
    }

    /** The slower parts: the provider's details and the trailer. */
    private suspend fun fill(item: SavedItem) {
        val art = Tmdb.artFor(item)
        val fromTmdb = if (art != null) lifecycleScope.async { Tmdb.details("movie", art.id) } else null
        val d = Details.movieOrNull(item.id)
        if (current?.key != item.key) return
        if (d != null) {
            if (plot.text.isNullOrBlank()) plot.text = d.plot.orEmpty()
            if (art?.backdrop == null) (d.backdrop ?: d.image ?: item.image)?.let { backdrop.load(it) { crossfade(true) } }
            trailer = Tmdb.youtubeId(d.trailer)
        }
        if (trailer == null && art != null) trailer = fromTmdb?.await()?.trailer
        if (current?.key == item.key) trailerButton.isVisible = trailer != null
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) {
            if (event.repeatCount == 0) spin()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            current?.let { MovieActivity.open(this, it) }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }
}
