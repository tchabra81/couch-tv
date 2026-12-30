package com.tchabra.couchtv.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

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

    private var triedAt = 0L

    /**
     * Brings the saved lists up to date in the background when they're over 12 hours old. True when there are new
     * movies or shows to draw. New channels are picked up the next time the app starts.
     */
    suspend fun refreshOld(ctx: Context): Boolean {
        val now = System.currentTimeMillis()
        if (now - triedAt < 30 * 60_000L) return false
        triedAt = now
        val acc = Prefs.account ?: return false
        val app = ctx.applicationContext
        return withContext(Dispatchers.IO) {
            val fresh = Xtream.refreshOld(app, acc)
            if (Prefs.account != acc) return@withContext false
            if ("vod" in fresh) movieLock.withLock { Xtream.loadMovies(app, acc, false).let { if (it.items.isNotEmpty()) movieSection = it } }
            if ("series" in fresh) seriesLock.withLock { Xtream.loadSeries(app, acc, false).let { if (it.items.isNotEmpty()) seriesSection = it } }
            "vod" in fresh || "series" in fresh
        }
    }

    // ---- Home's newest movies and shows, kept so Home draws straight away while the lists load ----

    private fun homeFile(ctx: Context): java.io.File? {
        val a = Prefs.account ?: return null
        val tag = Integer.toHexString((a.server + "|" + a.username + "|" + Prefs.currentProfile().id).hashCode())
        // Next to the lists themselves, so signing out or refreshing clears it too.
        return java.io.File(java.io.File(ctx.cacheDir, "xtream").apply { mkdirs() }, "home_$tag.json")
    }

    /** The newest movies and shows as they were last time, or null. */
    fun homeSnapshot(ctx: Context): Pair<List<Movie>, List<Show>>? = try {
        homeFile(ctx)?.takeIf { it.exists() }?.let { f ->
            val o = JSONObject(f.readText())
            fun <T> each(name: String, make: (JSONObject) -> T): List<T> = o.getJSONArray(name).let { a -> (0 until a.length()).map { make(a.getJSONObject(it)) } }
            fun JSONObject.text(k: String) = optString(k).ifBlank { null }
            each("m") { Movie(it.getInt("i"), it.getString("n"), it.text("p"), it.optString("c"), it.optString("e", "mp4"), it.text("r"), it.optLong("a"), it.optInt("y"), it.text("t")) } to
                each("s") { Show(it.getInt("i"), it.getString("n"), it.text("p"), it.optString("c"), it.text("r"), it.optLong("a"), it.text("d"), it.text("g"), it.text("y"), it.text("b"), it.text("t")) }
        }
    } catch (e: Exception) {
        null
    }

    fun saveHomeSnapshot(ctx: Context, movies: List<Movie>, shows: List<Show>) {
        try {
            val f = homeFile(ctx) ?: return
            val o = JSONObject()
            o.put("m", JSONArray(movies.map { JSONObject().put("i", it.id).put("n", it.name).put("p", it.icon).put("c", it.categoryId).put("e", it.ext).put("r", it.rating).put("a", it.added).put("y", it.year).put("t", it.tmdb) }))
            o.put("s", JSONArray(shows.map { JSONObject().put("i", it.id).put("n", it.name).put("p", it.cover).put("c", it.categoryId).put("r", it.rating).put("a", it.added).put("d", it.plot).put("g", it.genre).put("y", it.year).put("b", it.backdrop).put("t", it.tmdb) }))
            val tmp = java.io.File(f.path + ".tmp")
            tmp.writeText(o.toString())
            tmp.renameTo(f)
        } catch (e: Exception) {
            // Only a head start for next time.
        }
    }

    fun clear() {
        liveSection = null
        movieSection = null
        seriesSection = null
    }
}
