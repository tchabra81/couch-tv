package com.tchabra.couchtv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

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

    private class Pool(val section: Section<Movie>, val version: Int, val watched: Int, val movies: List<Movie>)
    @Volatile private var lastPool: Pool? = null

    /**
     * Movies that are shown (not in hidden categories), one card per title in its best copy, without the ones
     * already watched. Kept until something it depends on changes: working it out takes a moment on a big library.
     */
    private fun pool(s: Section<Movie>): List<Movie> {
        val watchedIds = s.items.filter { Prefs.isWatched("MOVIE:${it.id}") }
        val mark = watchedIds.fold(watchedIds.size) { h, m -> h * 31 + m.id }
        lastPool?.let { if (it.section === s && it.version == Prefs.arrangeVersion && it.watched == mark) return it.movies }
        val version = Prefs.arrangeVersion
        val visible = Titles.oneEach(Arrange.visible(Kind.MOVIE, s) { it.categoryId })
        val watched = watchedIds.map { Titles.movieKey(it) }.toHashSet()
        val movies = if (watched.isEmpty()) visible else visible.filter { Titles.movieKey(it) !in watched }
        lastPool = Pool(s, version, mark, movies)
        return movies
    }

    /** TMDB's rating when it's already known, otherwise the provider's. Never starts a lookup: this runs over the whole library. */
    private fun ratingOf(m: Movie): Double =
        Tmdb.cachedArt(Tmdb.lookupOf(m))?.rating ?: m.rating?.toDoubleOrNull()?.takeIf { it in 0.0..10.0 } ?: 0.0

    suspend fun pick(mood: Mood, s: Section<Movie>, limit: Int = 40): List<Movie> {
        val popular = Tmdb.discover("movie", mood.id)
        return withContext(Dispatchers.Default) {
            val all = pool(s)
            ensureActive()
            val fromTmdb = if (popular.isEmpty()) emptyList() else {
                val find = Tmdb.libraryIndex(all, { it.name }, { it.tmdb }, { it.year })
                popular.mapNotNull { find(it) }
            }
            ensureActive()
            val fromCategories = mood.categories?.let { r ->
                val cats = s.categories.filter { r.containsMatchIn(it.name) }.map { it.id }.toSet()
                all.filter { it.categoryId in cats }
                    .map { it to ratingOf(it) }
                    .sortedWith(compareByDescending<Pair<Movie, Double>> { it.second }.thenByDescending { it.first.added })
                    .map { it.first }
            }.orEmpty()
            ensureActive()
            val list = (fromTmdb + fromCategories).distinctBy { it.id }
            // The pool already holds the best copy of each movie, so "4K" only needs those moved to the front.
            val ordered = if (mood.uhdFirst) list.sortedBy { if (Titles.clean(it.name).quality == Titles.Quality.UHD) 0 else 1 } else list
            ordered.take(limit)
        }
    }

    /** "Surprise me": an unwatched, well-rated movie, different from the ones already shown. */
    suspend fun surprise(s: Section<Movie>, avoid: Set<String>): Movie? {
        val top = Tmdb.list("movie", "top_rated") + Tmdb.list("movie", "popular")
        return withContext(Dispatchers.Default) {
            // Started in any copy counts as started.
            val started = Prefs.progressSnapshot().keys
            val skip = s.items.filter { "MOVIE:${it.id}" in started }.map { Titles.movieKey(it) }.toHashSet().apply { addAll(avoid) }
            val all = pool(s).filter { Titles.movieKey(it) !in skip }
            ensureActive()
            if (all.isEmpty()) return@withContext null
            val find = Tmdb.libraryIndex(all, { it.name }, { it.tmdb }, { it.year })
            val liked = top.mapNotNull { find(it) }.distinctBy { it.id }
            if (liked.size >= 5) return@withContext liked.random()
            ensureActive()
            val rated = all.filter { ratingOf(it) >= 7.0 }
            (if (rated.size >= 5) rated else all).random()
        }
    }
}
