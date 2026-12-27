package com.tchabra.couchtv.data

import kotlinx.coroutines.CancellationException

/** Small in-memory cache of movie and show details, so revisiting a title is instant. */
object Details {
    private const val MAX = 40

    private val movies = object : LinkedHashMap<String, Xtream.MovieDetails>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Xtream.MovieDetails>?) = size > MAX
    }
    private val series = object : LinkedHashMap<String, Xtream.SeriesDetails>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Xtream.SeriesDetails>?) = size > MAX
    }

    fun cachedMovie(id: String): Xtream.MovieDetails? = synchronized(movies) { movies[id] }

    fun cachedSeries(id: String): Xtream.SeriesDetails? = synchronized(series) { series[id] }

    suspend fun movie(id: String): Xtream.MovieDetails {
        cachedMovie(id)?.let { return it }
        val acc = Prefs.account ?: throw AuthException("You're signed out.")
        val d = Xtream.movieDetails(acc, id)
        synchronized(movies) { movies[id] = d }
        return d
    }

    suspend fun series(id: String): Xtream.SeriesDetails {
        cachedSeries(id)?.let { return it }
        val acc = Prefs.account ?: throw AuthException("You're signed out.")
        val d = Xtream.seriesDetails(acc, id)
        synchronized(series) { series[id] = d }
        return d
    }

    /** Same as [movie] but returns null instead of throwing. */
    suspend fun movieOrNull(id: String): Xtream.MovieDetails? = try {
        movie(id)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    suspend fun seriesOrNull(id: String): Xtream.SeriesDetails? = try {
        series(id)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    fun clear() {
        synchronized(movies) { movies.clear() }
        synchronized(series) { series.clear() }
    }
}
