package com.tchabra.couchtv.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** In-memory copy of the provider's channel, movie and show lists. */
object Library {
    @Volatile
    var liveSection: Section<LiveChannel>? = null
        private set

    @Volatile
    var movieSection: Section<Movie>? = null
        private set

    @Volatile
    var seriesSection: Section<Show>? = null
        private set

    private val liveLock = Mutex()
    private val movieLock = Mutex()
    private val seriesLock = Mutex()

    private fun account(): Account = Prefs.account ?: throw AuthException("You're signed out.")

    suspend fun live(ctx: Context, force: Boolean = false): Section<LiveChannel> = liveLock.withLock {
        val cached = liveSection
        if (!force && cached != null) {
            cached
        } else {
            val loaded = withContext(Dispatchers.IO) { Xtream.loadLive(ctx.applicationContext, account(), force) }
            liveSection = loaded
            loaded
        }
    }

    suspend fun movies(ctx: Context, force: Boolean = false): Section<Movie> = movieLock.withLock {
        val cached = movieSection
        if (!force && cached != null) {
            cached
        } else {
            val loaded = withContext(Dispatchers.IO) { Xtream.loadMovies(ctx.applicationContext, account(), force) }
            movieSection = loaded
            loaded
        }
    }

    suspend fun series(ctx: Context, force: Boolean = false): Section<Show> = seriesLock.withLock {
        val cached = seriesSection
        if (!force && cached != null) {
            cached
        } else {
            val loaded = withContext(Dispatchers.IO) { Xtream.loadSeries(ctx.applicationContext, account(), force) }
            seriesSection = loaded
            loaded
        }
    }

    fun clear() {
        liveSection = null
        movieSection = null
        seriesSection = null
    }
}
