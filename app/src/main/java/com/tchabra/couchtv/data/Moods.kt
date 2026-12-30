package com.tchabra.couchtv.data

import android.os.Process
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * "In the mood for…" and "Surprise me": picks from the movies in the library. TMDB's popular titles
 * for a mood come first when TMDB is set up; the provider's own categories (COMEDY, HORROR…) fill in.
 */
object Moods {
    class Mood(val id: String, val label: String, val categories: Regex?, val needsTmdb: Boolean = false, val uhdFirst: Boolean = false)

    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)

    val ALL = listOf(
        Mood("funny", "Funny", rx("COMED|STAND.?UP")),
        Mood("edge", "Edge of your seat", rx("THRILL|ACTION|CRIME|MYSTER|SUSPENSE|\\bSPY\\b")),
        Mood("feelgood", "Feel-good", rx("FAMIL|ANIMAT|MUSICAL|CHRISTMAS|HOLIDAY|DISNEY|PIXAR")),
        Mood("date", "Date night", rx("\\bROMAN(CE|TIC)|\\bLOVE\\b")),
        Mood("scary", "Scary", rx("HORROR|SCARY|HALLOWEEN")),
        Mood("short", "Under 100 min", null, needsTmdb = true),
        Mood("big", "Big & loud · 4K", rx("4K|UHD|ACTION|SCI.?FI|ADVENTURE|MARVEL|DC\\b"), uhdFirst = true),
        Mood("acclaimed", "Award winners", rx("OSCAR|AWARD|ACCLAIM|TOP.?100|IMDB|CLASSIC"))
    )

    fun available(): List<Mood> = ALL.filter { !it.needsTmdb || Tmdb.enabled }

    /** Movies to pick from, with everything worked out from them so far. */
    private class Pool(val section: Section<Movie>, val version: Int, val watched: Set<Int>, val movies: List<Movie>) {
        /** Finds a TMDB title among [movies]. Built once, on first use. */
        val find by lazy { Tmdb.libraryIndex(movies, { it.name }, { it.tmdb }, { it.year }) }
        val byMood = ConcurrentHashMap<String, Picks>()
        @Volatile var liked: List<Movie>? = null
        val rated by lazy { movies.filter { ratingOf(it) >= 7.0 } }
    }

    /** [full]: TMDB's list for the mood was in, so there's no need to work it out again. */
    private class Picks(val full: Boolean, val movies: List<Movie>)

    @Volatile private var lastPool: Pool? = null

    /**
     * Movies that are shown (not in hidden categories), one card per title in its best copy, without the ones
     * already watched. Kept until something it depends on changes: working it out takes a moment on a big library.
     */
    @Synchronized
    private fun pool(s: Section<Movie>): Pool {
        val watched = Prefs.watchedMovieIds()
        val version = Prefs.arrangeVersion
        lastPool?.let { if (it.section === s && it.version == version && it.watched == watched) return it }
        val visible = Titles.oneEach(Arrange.visible(Kind.MOVIE, s) { it.categoryId })
        val seen = if (watched.isEmpty()) emptySet() else s.items.filter { it.id in watched }.map { Titles.movieKey(it) }.toHashSet()
        val movies = if (seen.isEmpty()) visible else visible.filter { Titles.movieKey(it) !in seen }
        return Pool(s, version, watched, movies).also { lastPool = it }
    }

    /** TMDB's rating when it's already known, otherwise the provider's. Never starts a lookup: this runs over the whole library. */
    private fun ratingOf(m: Movie): Double =
        Tmdb.cachedArt(m)?.rating ?: m.rating?.toDoubleOrNull()?.takeIf { it in 0.0..10.0 } ?: 0.0

    suspend fun pick(mood: Mood, s: Section<Movie>, limit: Int = 40): List<Movie> = withContext(Dispatchers.Default) {
        val pool = pool(s)
        pool.byMood[mood.id]?.takeIf { it.full }?.let { return@withContext it.movies.take(limit) }
        ensureActive()
        val fromCategories = mood.categories?.let { r ->
            val hidden = Prefs.hiddenCategories(Kind.MOVIE)
            // By title: the best copy may sit in another category ("4K MOVIES") than the one that says it's a comedy.
            val titles = HashSet<String>()
            s.categories.filter { it.id != Section.ALL && it.id !in hidden && r.containsMatchIn(it.name) }
                .forEach { c -> s.itemsFor(c.id).forEach { titles.add(Titles.movieKey(it)) } }
            if (titles.isEmpty()) emptyList() else pool.movies.filter { Titles.movieKey(it) in titles }
                .map { it to ratingOf(it) }
                .sortedWith(compareByDescending<Pair<Movie, Double>> { it.second }.thenByDescending { it.first.added })
                .map { it.first }
        }.orEmpty()
        ensureActive()
        // With enough from the provider's own categories there's no need to wait for TMDB; it joins in next time.
        val popular = Tmdb.discover("movie", mood.id, wait = fromCategories.size < 12)
        ensureActive()
        val list = (popular.mapNotNull { pool.find(it) } + fromCategories).distinctBy { it.id }
        // The pool already holds the best copy of each movie, so "4K" only needs those moved to the front.
        val ordered = if (mood.uhdFirst) list.sortedBy { if (Titles.clean(it.name).quality == Titles.Quality.UHD) 0 else 1 } else list
        val picks = ordered.take(60)
        pool.byMood[mood.id] = Picks(popular.isNotEmpty() || !Tmdb.enabled, picks)
        picks.take(limit)
    }

    /** "Surprise me": an unwatched, well-rated movie, different from the ones already shown. */
    suspend fun surprise(s: Section<Movie>, avoid: Set<String>): Movie? = withContext(Dispatchers.Default) {
        val pool = pool(s)
        // Started in any copy counts as started.
        val started = Prefs.movieIds(Prefs.progressSnapshot().keys)
        val skip = HashSet(avoid)
        if (started.isNotEmpty()) s.items.forEach { if (it.id in started) skip.add(Titles.movieKey(it)) }
        ensureActive()
        val liked = pool.liked ?: run {
            val top = Tmdb.list("movie", "top_rated", wait = false) + Tmdb.list("movie", "popular", wait = false)
            top.mapNotNull { pool.find(it) }.distinctBy { it.id }.also { if (top.isNotEmpty()) pool.liked = it }
        }
        fun List<Movie>.left() = filter { Titles.movieKey(it) !in skip }
        liked.left().takeIf { it.size >= 5 }?.let { return@withContext it.random() }
        ensureActive()
        pool.rated.left().takeIf { it.size >= 5 }?.let { return@withContext it.random() }
        pool.movies.left().randomOrNull()
    }

    /** Whether a movie picked earlier is still one to offer. */
    fun stillFits(m: Movie): Boolean =
        !Prefs.isWatched("MOVIE:${m.id}") && Prefs.progressOf("MOVIE:${m.id}") == null && m.categoryId !in Prefs.hiddenCategories(Kind.MOVIE)

    // A little below normal, so it doesn't hold up what's on screen.
    private val quiet = Executors.newSingleThreadExecutor { r ->
        Thread({
            Process.setThreadPriority(5)
            r.run()
        }, "moods")
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + quiet)
    private var warmJob: Job? = null
    private var warming: Section<Movie>? = null

    /** Works everything out ahead of time, so the moods and Surprise me answer straight away. */
    fun warm(s: Section<Movie>) {
        if (warmJob?.isActive == true) {
            if (warming === s) return
            // A newer library came in meanwhile.
            warmJob?.cancel()
        }
        warming = s
        warmJob = scope.launch {
            try {
                val began = android.os.SystemClock.elapsedRealtime()
                // Lets the screen that's opening go first.
                delay(800)
                for (m in s.items) {
                    ensureActive()
                    Titles.movieKey(m)
                }
                val pool = pool(s)
                pool.find(Tmdb.Brief(0, "", 0, null, null, null, null))
                if (Tmdb.enabled) {
                    Tmdb.list("movie", "trending")
                    Tmdb.list("movie", "top_rated")
                    Tmdb.list("movie", "popular")
                    for (m in ALL) Tmdb.discover("movie", m.id)
                }
                for (m in available()) pick(m, s)
                android.util.Log.i("CouchTV", "moods ready in ${android.os.SystemClock.elapsedRealtime() - began} ms for ${s.items.size} movies")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // They're worked out when asked for instead.
            }
        }
    }
}
