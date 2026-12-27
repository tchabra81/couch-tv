package com.tchabra.couchtv.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import coil.load
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Xtream
import com.tchabra.couchtv.util.formatDuration
import com.tchabra.couchtv.util.friendlyError
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

class MovieActivity : AppCompatActivity() {
    companion object {
        private const val EXTRA_ITEM = "item"

        fun start(ctx: Context, item: SavedItem) {
            ctx.startActivity(Intent(ctx, MovieActivity::class.java).putExtra(EXTRA_ITEM, item.toJson().toString()))
        }
    }

    private lateinit var item: SavedItem
    private lateinit var title: TextView
    private lateinit var meta: TextView
    private lateinit var plot: TextView
    private lateinit var people: TextView
    private lateinit var poster: ImageView
    private lateinit var backdrop: ImageView
    private lateinit var play: TextView
    private lateinit var restart: TextView
    private lateinit var fav: TextView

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
        title = findViewById(R.id.movie_title)
        meta = findViewById(R.id.movie_meta)
        plot = findViewById(R.id.movie_plot)
        people = findViewById(R.id.movie_people)
        poster = findViewById(R.id.movie_poster)
        backdrop = findViewById(R.id.movie_backdrop)
        play = findViewById(R.id.movie_play)
        restart = findViewById(R.id.movie_restart)
        fav = findViewById(R.id.movie_fav)

        title.text = item.title
        item.image?.let { poster.load(it) { crossfade(true) } }
        meta.text = "Loading details…"

        play.setOnClickListener { startPlayback(resume = true) }
        restart.setOnClickListener { startPlayback(resume = false) }
        fav.setOnClickListener {
            val added = Prefs.toggleFavorite(item)
            toast(if (added) "Added to Favorites" else "Removed from Favorites")
            renderButtons()
        }
        renderButtons()
        play.requestFocus()
        loadDetails()
    }

    override fun onResume() {
        super.onResume()
        if (::play.isInitialized) renderButtons()
    }

    private fun renderButtons() {
        val progress = Prefs.progressOf(item.key)
        if (progress != null && progress.first > 0) {
            play.text = "Resume from ${formatDuration(progress.first)}"
            restart.isVisible = true
        } else {
            play.text = "Play"
            restart.isVisible = false
        }
        fav.text = if (Prefs.isFavorite(item.key)) "★ In Favorites" else "☆ Add to Favorites"
    }

    private fun loadDetails() {
        val acc = Prefs.account ?: return
        lifecycleScope.launch {
            try {
                val d = Xtream.movieDetails(acc, item.id)
                if (d.name.isNotBlank()) title.text = d.name
                val image = d.image ?: item.image
                item = item.copy(ext = d.ext, image = image)
                if (image != null && image != poster.tag) {
                    poster.load(image) { crossfade(true) }
                }
                d.backdrop?.let { backdrop.load(it) { crossfade(true) } }
                meta.text = listOfNotNull(d.year, d.duration, d.genre, d.rating?.let { "★ $it" })
                    .filter { it.isNotBlank() }
                    .joinToString("  ·  ")
                plot.text = d.plot.orEmpty()
                people.text = listOfNotNull(
                    d.director?.let { "Director: $it" },
                    d.cast?.let { "Cast: $it" }
                ).joinToString("\n")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                meta.text = "Couldn't load details (${friendlyError(e)}). You can still press Play."
            }
        }
    }

    private fun startPlayback(resume: Boolean) {
        val playItem = Playback.vodItem(item) ?: return
        val position = if (resume) Prefs.progressOf(item.key)?.first ?: 0L else 0L
        Playback.start(this, listOf(playItem), 0, position)
    }
}
