package com.tchabra.couchtv.data

import kotlinx.coroutines.Dispatchers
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
        Mood("edge", "Edge of your seat", rx("THRILL|ACTION|CRIME|MYSTER|SUSPENSE|SPY")),
        Mood("feelgood", "Feel-good", rx("FAMIL|ANIMAT|MUSICAL|CHRISTMAS|HOLIDAY|DISNEY|PIXAR")),
        Mood("date", "Date night", rx("ROMAN|LOVE")),
        Mood("scary", "Scary", rx("HORROR|SCARY|HALLOWEEN")),
        Mood("short", "Under 100 min", null, needsTmdb = true),
        Mood("big", "Big & loud · 4K", rx("4K|UHD|ACTION|SCI.?FI|ADVENTURE|MARVEL|DC\\b"), uhdFirst = true),
        Mood("acclaimed", "Award winners", rx("OSCAR|AWARD|ACCLAIM|TOP.?100|IMDB|CLASSIC"))
    )

    fun available(): List<Mood> = ALL.filter { !it.needsTmdb || Tmdb.enabled }

    /** Movies that are shown (not in hidden categories), one card per title, without the ones already watched. */
    private fun pool(s: Section<Movie>): List<Movie> {
        val visible = Titles.oneEach(Arrange.visible(Kind.MOVIE, s) { it.categoryId })
        val watched = s.items.filter { Prefs.isWatched("MOVIE:${it.id}") }.map { Titles.movieKey(it) }.toHashSet()
        return if (watched.isEmpty()) visible else visible.filter { Titles.movieKey(it) !in watched }
    }

    private fun ratingOf(m: Movie): Double = Tmdb.artFor(Tmdb.lookupOf(m))?.rating ?: m.rating?.toDoubleOrNull()?.takeIf { it in 0.0..10.0 } ?: 0.0

    suspend fun pick(mood: Mood, s: Section<Movie>, limit: Int = 40): List<Movie> {
        val popular = Tmdb.discover("movie", mood.id)
        return withContext(Dispatchers.Default) {
            val all = pool(s)
            val keys = HashMap<String, Movie>()
            all.forEach { keys[Titles.movieKey(it)] = it }
            val fromTmdb = if (popular.isEmpty()) emptyList() else {
                val find = Tmdb.libraryIndex(all, { it.name }, { it.tmdb }, { it.year })
                popular.mapNotNull { find(it) }
            }
            val catNames = s.categories.associate { it.id to it.name }
            val fromCategories = mood.categories?.let { r ->
                all.filter { m -> catNames[m.categoryId]?.let { r.containsMatchIn(it) } == true }
                    .sortedWith(compareByDescending<Movie> { ratingOf(it) }.thenByDescending { it.added })
            }.orEmpty()
            var list = (fromTmdb + fromCategories).distinctBy { Titles.movieKey(it) }
            if (mood.uhdFirst) {
                // The 4K copy where there is one, and those first.
                val uhd = s.items.filter { Titles.clean(it.name).quality == Titles.Quality.UHD }.associateBy { Titles.movieKey(it) }
                list = list.map { uhd[Titles.movieKey(it)] ?: it }.sortedBy { if (Titles.clean(it.name).quality == Titles.Quality.UHD) 0 else 1 }
            }
            list.take(limit)
        }
    }

    /** "Surprise me": an unwatched, well-rated movie, different from the ones already shown. */
    suspend fun surprise(s: Section<Movie>, avoid: Set<String>): Movie? {
        val top = Tmdb.list("movie", "top_rated") + Tmdb.list("movie", "popular")
        return withContext(Dispatchers.Default) {
            val all = pool(s).filter { Prefs.progressOf("MOVIE:${it.id}") == null && Titles.movieKey(it) !in avoid }
            if (all.isEmpty()) return@withContext null
            val find = Tmdb.libraryIndex(all, { it.name }, { it.tmdb }, { it.year })
            val liked = top.mapNotNull { find(it) }.distinctBy { it.id }
            val rated = all.filter { ratingOf(it) >= 7.0 }
            val pickFrom = when {
                liked.size >= 5 -> liked
                rated.size >= 5 -> rated
                else -> all
            }
            pickFrom.random()
        }
    }
}
