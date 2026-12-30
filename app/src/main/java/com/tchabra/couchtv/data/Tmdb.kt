package com.tchabra.couchtv.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Posters, backdrops, cast, ratings and trailers from TMDB, through the Couch TV service (which holds
 * the key). Lookups are batched and kept on the TV, so each title is looked up once.
 */
object Tmdb {
    private const val SERVICE = "https://couch-tv-sync.ty-chabra.workers.dev"
    private val BASE: String get() = Prefs.store.getString("dev.service", null) ?: SERVICE

    /** Points pictures and details at a stand-in service, for the virtual TV test. Only the emulator's host is accepted. */
    fun useTestService(url: String) {
        if (!Regex("^http://10\\.0\\.2\\.2:\\d{2,5}$").matches(url)) return
        Prefs.store.edit().putString("dev.service", url).putLong("tmdb.at", 0L).apply()
        art.clear()
        scope.launch { check(true) }
    }
    private const val DAY = 86_400_000L

    data class Brief(val id: Int, val title: String, val year: Int, val poster: String?, val backdrop: String?, val rating: Double?, val overview: String?)
    data class Person(val name: String, val role: String, val photo: String?)
    data class Details(
        val brief: Brief, val tagline: String?, val genres: List<String>, val runtime: Int, val logo: String?, val cert: String?,
        val cast: List<Person>, val by: String?, val trailer: String?, val seasons: Int
    )

    fun img(path: String?, size: String = "w342"): String? = path?.let { "https://image.tmdb.org/t/p/$size$it" }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var dir: File

    /** Screens listen for pictures arriving, to refresh their cards. */
    private val listeners = mutableSetOf<() -> Unit>()
    private var bumpQueued = false
    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun bump() {
        if (bumpQueued) return
        bumpQueued = true
        main.postDelayed({
            bumpQueued = false
            listeners.toList().forEach { it() }
        }, 350)
    }

    // ---- is TMDB set up? ----

    @Volatile var enabled = false
        private set

    fun init(ctx: Context) {
        dir = File(ctx.cacheDir, "tmdb").apply { mkdirs() }
        enabled = Prefs.store.getBoolean("tmdb.ok", false)
        scope.launch {
            loadArt()
            check(false)
        }
    }

    suspend fun check(force: Boolean): Boolean {
        val at = Prefs.store.getLong("tmdb.at", 0L)
        if (!force && System.currentTimeMillis() - at < 6 * 3600_000L) return enabled
        try {
            val text = withContext(Dispatchers.IO) {
                Xtream.http.newCall(Request.Builder().url("$BASE/").build()).execute().use { it.body?.string().orEmpty() }
            }
            enabled = JSONObject(text).optBoolean("tmdb")
            Prefs.store.edit().putBoolean("tmdb.ok", enabled).putLong("tmdb.at", System.currentTimeMillis()).apply()
            bump()
        } catch (e: Exception) {
            // Offline: keep the last answer.
        }
        return enabled
    }

    // ---- matching titles, in batches ----

    private class Entry(val at: Long, val v: Brief?)

    private val art = ConcurrentHashMap<String, Entry>()
    @Volatile private var loaded = false
    private val saveLock = Mutex()
    private var saveJob: Job? = null

    private fun briefFrom(o: JSONObject?): Brief? {
        if (o == null || o.optInt("id") <= 0) return null
        return Brief(
            o.optInt("id"), o.optString("t"), o.optInt("y"), o.optString("p").ifBlank { null }, o.optString("b").ifBlank { null },
            if (o.has("r")) o.optDouble("r") else null, o.optString("o").ifBlank { null }
        )
    }

    private fun briefJson(b: Brief): JSONObject = JSONObject().put("id", b.id).put("t", b.title).put("y", b.year)
        .apply { b.poster?.let { put("p", it) }; b.backdrop?.let { put("b", it) }; b.rating?.let { put("r", it) }; b.overview?.let { put("o", it) } }

    private fun loadArt() {
        try {
            val f = File(dir, "art.json")
            if (f.exists()) {
                val o = JSONObject(f.readText())
                for (k in o.keys()) {
                    val e = o.optJSONObject(k) ?: continue
                    art.putIfAbsent(k, Entry(e.optLong("at"), briefFrom(e.optJSONObject("v"))))
                }
            }
        } catch (e: Exception) {
            // Start fresh.
        }
        loaded = true
        bump()
    }

    private fun persist() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(4000)
            saveLock.withLock {
                val keep = art.entries.sortedByDescending { it.value.at }.take(9000)
                val o = JSONObject()
                keep.forEach { (k, e) -> o.put(k, JSONObject().put("at", e.at).apply { e.v?.let { put("v", briefJson(it)) } }) }
                val tmp = File(dir, "art.json.tmp")
                tmp.writeText(o.toString())
                tmp.renameTo(File(dir, "art.json"))
            }
        }
    }

    data class Lookup(val kind: String, val name: String, val year: Int, val tmdb: String?)

    fun lookupOf(item: SavedItem): Lookup? = when (item.kind) {
        Kind.MOVIE -> Lookup("movie", item.title, item.year, item.tmdb)
        Kind.SERIES -> Lookup("tv", item.title, item.year, item.tmdb)
        else -> null
    }

    fun lookupOf(m: Movie) = Lookup("movie", m.name, m.year, m.tmdb)
    fun lookupOf(s: Show) = Lookup("tv", s.name, s.year?.toIntOrNull() ?: 0, s.tmdb)

    private fun keyOf(l: Lookup): String {
        val c = Titles.clean(l.name)
        return "${l.kind}|${Titles.titleKey(c.title, if (c.year > 0) c.year else l.year)}"
    }

    private var picksCache: JSONObject? = null
    private fun picks(): JSONObject = picksCache ?: (try { JSONObject(Prefs.store.getString("tmdb.picks", null) ?: "{}") } catch (e: Exception) { JSONObject() }).also { picksCache = it }

    private class Want(val kind: String, val q: String, val y: Int, val id: String?)
    private val queue = LinkedHashMap<String, Want>()
    private var flushing = 0
    private var flushQueued = false

    /** The TMDB match for a title, or null while it's being looked up (or when there isn't one). */
    fun artFor(l: Lookup?): Brief? {
        if (l == null || !enabled) return null
        val k = keyOf(l)
        val pick = picks().opt(k)
        if (pick == 0) return null
        val hit = art[k]
        if (hit != null && (hit.v != null || System.currentTimeMillis() - hit.at < 7 * DAY)) return hit.v
        if (!loaded) return null
        synchronized(queue) {
            if (!queue.containsKey(k)) {
                val c = Titles.clean(l.name)
                queue[k] = Want(l.kind, c.title, if (c.year > 0) c.year else l.year, (pick as? Int)?.toString() ?: l.tmdb)
            }
        }
        scheduleFlush()
        return null
    }

    fun artFor(item: SavedItem): Brief? = artFor(lookupOf(item))

    /** What's already known about a movie, without asking for it. For going through the whole library. */
    fun cachedArt(m: Movie): Brief? {
        if (!enabled || art.isEmpty()) return null
        val k = "movie|${Titles.movieKey(m)}"
        val v = art[k]?.v ?: return null
        return if (picks().opt(k) == 0) null else v
    }

    private fun scheduleFlush() {
        synchronized(queue) {
            if (flushQueued) return
            flushQueued = true
        }
        scope.launch {
            delay(150)
            synchronized(queue) { flushQueued = false }
            flush()
        }
    }

    private suspend fun flush() {
        val batch: List<Pair<String, Want>>
        synchronized(queue) {
            if (flushing >= 2 || queue.isEmpty()) return
            val kind = queue.values.first().kind
            batch = queue.entries.filter { it.value.kind == kind }.take(20).map { it.key to it.value }
            batch.forEach { queue.remove(it.first) }
            flushing++
        }
        try {
            val items = JSONArray()
            batch.forEach { (_, w) -> items.put(JSONObject().put("q", w.q).apply { if (w.y > 0) put("y", w.y); w.id?.let { put("id", it) } }) }
            val req = Request.Builder().url("$BASE/tmdb/match?kind=${batch.first().second.kind}")
                .post(JSONObject().put("items", items).toString().toRequestBody("application/json".toMediaType())).build()
            Xtream.http.newCall(req).execute().use { res ->
                val text = res.body?.string().orEmpty()
                if (res.code == 502 || res.code == 503) {
                    val err = try { JSONObject(text).optString("error") } catch (e: Exception) { "" }
                    if (err == "nokey" || err == "key") {
                        enabled = false
                        Prefs.store.edit().putBoolean("tmdb.ok", false).putLong("tmdb.at", System.currentTimeMillis()).apply()
                    }
                    return
                }
                if (!res.isSuccessful) return
                val results = JSONObject(text).optJSONArray("results") ?: JSONArray()
                val now = System.currentTimeMillis()
                batch.forEachIndexed { i, (k, _) -> art[k] = Entry(now, briefFrom(results.optJSONObject(i))) }
            }
            persist()
            bump()
        } catch (e: Exception) {
            // Offline: these are tried again the next time they're shown.
        } finally {
            synchronized(queue) { flushing-- }
            if (synchronized(queue) { queue.isNotEmpty() }) scheduleFlush()
        }
    }

    /** "Wrong match?": use this TMDB entry for the title from now on, or 0 for none. */
    fun pickMatch(l: Lookup, id: Int) {
        val k = keyOf(l)
        val p = picks().put(k, id)
        picksCache = p
        Prefs.store.edit().putString("tmdb.picks", p.toString()).apply()
        art.remove(k)
        persist()
        bump()
    }

    // ---- details and lists, kept in files ----

    private fun fileFor(path: String) = File(dir, path.replace(Regex("[^A-Za-z0-9]+"), "_") + ".json")

    private fun readStored(f: File): JSONObject? = if (f.exists()) try { JSONObject(f.readText()) } catch (e: Exception) { null } else null

    private val fetching = ConcurrentHashMap.newKeySet<String>()

    private fun fetch(path: String, f: File): JSONObject? = try {
        Xtream.http.newCall(Request.Builder().url(BASE + path).build()).execute().use { res ->
            if (!res.isSuccessful) return@use null
            val o = JSONObject(res.body?.string().orEmpty())
            // Whole or not at all: it may be read while it's being written.
            val tmp = File.createTempFile("get", ".tmp", dir)
            tmp.writeText(o.toString())
            if (!tmp.renameTo(f)) tmp.delete()
            o
        }
    } catch (e: Exception) {
        null
    }

    /**
     * What's stored is used right away, and refreshed for next time once it's older than [keepMs]: waiting on the
     * network is only for the very first time. [wait] false never waits, even then.
     */
    private suspend fun getJson(path: String, keepMs: Long, wait: Boolean = true): JSONObject? = withContext(Dispatchers.IO) {
        val f = fileFor(path)
        val stored = readStored(f)
        if (stored != null && System.currentTimeMillis() - f.lastModified() < keepMs) return@withContext stored
        if (stored == null && wait) return@withContext fetch(path, f)
        if (fetching.add(path)) scope.launch {
            try {
                fetch(path, f)
            } finally {
                fetching.remove(path)
            }
        }
        stored
    }

    suspend fun details(kind: String, id: Int): Details? {
        val o = getJson("/tmdb/details?kind=$kind&id=$id", 14 * DAY) ?: return null
        if (o.has("error")) return null
        val b = briefFrom(o) ?: return null
        val cast = o.optJSONArray("cast")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Person(it.optString("n"), it.optString("c"), it.optString("p").ifBlank { null }) } } ?: emptyList()
        val gen = o.optJSONArray("gen")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
        return Details(b, o.optString("tag").ifBlank { null }, gen, o.optInt("rt"), o.optString("logo").ifBlank { null }, o.optString("cert").ifBlank { null },
            cast, o.optString("by").ifBlank { null }, o.optString("trailer").ifBlank { null }, o.optInt("seasons"))
    }

    private fun briefs(o: JSONObject?): List<Brief> = o?.optJSONArray("results")?.let { a -> (0 until a.length()).mapNotNull { briefFrom(a.optJSONObject(it)) } } ?: emptyList()

    suspend fun list(kind: String, name: String, wait: Boolean = true): List<Brief> =
        if (!enabled) emptyList() else briefs(getJson("/tmdb/list?kind=$kind&list=$name", if (name == "trending") 12 * 3600_000L else 3 * DAY, wait))

    /** Popular titles for a mood ("funny", "scary"...); empty with an older service that doesn't know moods. */
    suspend fun discover(kind: String, mood: String, wait: Boolean = true): List<Brief> =
        if (!enabled) emptyList() else briefs(getJson("/tmdb/discover?kind=$kind&mood=$mood", 3 * DAY, wait))

    suspend fun similar(kind: String, id: Int): List<Brief> = if (!enabled) emptyList() else briefs(getJson("/tmdb/similar?kind=$kind&id=$id", 14 * DAY))

    /** The top few TMDB choices for a title, for "Wrong match?". */
    suspend fun options(kind: String, q: String): List<Brief> = withContext(Dispatchers.IO) {
        try {
            val body = JSONObject().put("all", true).put("items", JSONArray().put(JSONObject().put("q", q))).toString()
            Xtream.http.newCall(Request.Builder().url("$BASE/tmdb/match?kind=$kind").post(body.toRequestBody("application/json".toMediaType())).build()).execute().use { res ->
                val o = JSONObject(res.body?.string().orEmpty())
                val a = o.optJSONArray("options") ?: JSONArray()
                (0 until a.length()).mapNotNull { briefFrom(a.optJSONObject(it)) }
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun trailerPage(youtubeId: String) = "$BASE/trailer?v=$youtubeId"

    /** The YouTube video id in whatever the provider put in its trailer field. */
    fun youtubeId(v: String?): String? {
        val s = v?.trim() ?: return null
        if (Regex("^[A-Za-z0-9_-]{11}$").matches(s)) return s
        return Regex("(?:v=|youtu\\.be/|embed/|shorts/)([A-Za-z0-9_-]{11})").find(s)?.groupValues?.get(1)
    }

    // ---- matching TMDB lists to what's in the library ----

    fun <T : Any> libraryIndex(items: List<T>, name: (T) -> String, tmdb: (T) -> String?, yearOf: (T) -> Int): (Brief) -> T? {
        val byId = HashMap<String, T>()
        val byTitle = HashMap<String, MutableList<T>>()
        for (it in items) {
            tmdb(it)?.let { id -> byId[id] = it }
            byTitle.getOrPut(Titles.norm(Titles.title(name(it)))) { mutableListOf() }.add(it)
        }
        return { b ->
            byId[b.id.toString()] ?: byTitle[Titles.norm(b.title)]?.firstOrNull { x ->
                val c = Titles.clean(name(x))
                val iy = if (c.year > 0) c.year else yearOf(x)
                b.year == 0 || iy == 0 || kotlin.math.abs(iy - b.year) <= 1
            }
        }
    }
}
