package com.tchabra.couchtv.data

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

/**
 * Keeps profiles, favorites, My List, history and list settings the same on the TV, iPhone and
 * computer. Every device that has the same sync code sends what it has; the service keeps the
 * newest version of each setting and sends the result back. Provider logins are never synced.
 */
object Sync {
    private const val URL = "https://couch-tv-sync.ty-chabra.workers.dev/"
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val FIELDS = listOf("favorites", "recent", "watched", "hiddenCats", "orderCats", "hiddenChannels", "sort", "teams", "leagues", "searches", "tidy", "home")
    private val CAT_KINDS = listOf("LIVE", "MOVIE", "SERIES")
    private val SORT_KINDS = listOf("MOVIE", "SERIES")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val main = Handler(Looper.getMainLooper())
    private var pending: Job? = null
    private var loop: Job? = null

    /** Runs on the main thread after another device's changes were saved here. */
    var onApplied: (() -> Unit)? = null

    var lastError: String? = null
        private set
    val lastSyncedAt: Long get() = Prefs.store.getLong("sync.last", 0L)

    val code: String? get() = Prefs.store.getString("sync.code", null)

    fun newCode(): String {
        val r = SecureRandom()
        return (1..10).map { ALPHABET[r.nextInt(ALPHABET.length)] }.joinToString("")
    }

    fun clean(input: String): String = input.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }

    fun isValid(code: String) = code.length == 10 && code.all { it in ALPHABET }

    fun format(code: String) = if (code.length == 10) "${code.substring(0, 4)}-${code.substring(4, 8)}-${code.substring(8)}" else code

    fun setCode(value: String?) {
        val e = Prefs.store.edit()
        // The first sync after entering a code combines lists with what's already there instead of replacing them.
        if (value == null) e.remove("sync.code").remove("sync.last").remove("sync.join")
        else e.putString("sync.code", clean(value)).putBoolean("sync.join", true)
        e.apply()
        lastError = null
        if (value != null) {
            stampExisting()
            syncSoon(0)
        }
    }

    fun init() {
        Prefs.onLocalChange = { syncSoon(4000) }
        // Resume points while playing go out every 5 minutes at most (the free sync plan allows 1,000 saves a day).
        Prefs.onLocalChangeLater = { if (pending?.isActive != true) syncSoon(300_000) }
    }

    /** Called when the app comes to the front: sync now, then every two minutes while it stays open. */
    fun resume() {
        if (code == null) return
        loop?.cancel()
        loop = scope.launch {
            while (isActive) {
                syncNow()
                delay(120_000)
            }
        }
    }

    fun pause() {
        loop?.cancel()
        loop = null
        if (code != null && pending?.isActive == true) {
            pending?.cancel()
            scope.launch { syncNow() }
        }
    }

    fun syncSoon(ms: Long) {
        if (code == null) return
        pending?.cancel()
        pending = scope.launch {
            delay(ms)
            // Once it starts, a sync finishes even if another change comes in meanwhile.
            withContext(NonCancellable) { syncNow() }
        }
    }

    suspend fun syncNow(): Boolean = lock.withLock {
        val c = code ?: return false
        try {
            val joining = Prefs.store.getBoolean("sync.join", false)
            val body = JSONObject().put("code", c).put("state", snapshot()).put("join", joining).toString()
            val req = Request.Builder().url(URL)
                .post(body.toRequestBody("application/json".toMediaType()))
                .build()
            val text = withContext(Dispatchers.IO) {
                Xtream.http.newCall(req).execute().use { res ->
                    val t = res.body?.string().orEmpty()
                    if (!res.isSuccessful) {
                        val msg = try { JSONObject(t).optString("error") } catch (e: Exception) { "" }
                        throw IllegalStateException(msg.ifBlank { "Sync service error ${res.code}" })
                    }
                    t
                }
            }
            val reply = JSONObject(text)
            reply.optJSONObject("state")?.let { apply(it) }
            Prefs.store.edit().putLong("sync.last", System.currentTimeMillis()).remove("sync.join").apply()
            lastError = null
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = e.message ?: "Couldn't reach the sync service"
            false
        }
    }

    // ---- this TV's state, in the shared format ----

    private fun k(profile: String, name: String, x: Boolean) = Prefs.keyFor(profile, name, x)

    private fun listJson(key: String): JSONArray? =
        Prefs.store.getString(key, null)?.let { try { JSONArray(it) } catch (e: Exception) { null } }

    private fun setJson(key: String): JSONArray? = Prefs.store.getStringSet(key, null)?.let { JSONArray(it.toList()) }

    /** One profile's value for a field, or null when nothing was ever saved. */
    private fun read(p: String, field: String): Any? {
        val sp = Prefs.store
        return when (field) {
            "favorites" -> listJson(k(p, "favorites", false))
            "recent" -> listJson(k(p, "recent_live", false))
            "watched" -> setJson(k(p, "watched", false))
            "hiddenCats" -> JSONObject().also { o ->
                CAT_KINDS.forEach { kind -> setJson(k(p, "hide_cat_$kind", true))?.let { o.put(kind, it) } }
            }.takeIf { it.length() > 0 }
            "orderCats" -> JSONObject().also { o ->
                CAT_KINDS.forEach { kind -> listJson(k(p, "order_cat_$kind", true))?.let { o.put(kind, it) } }
            }.takeIf { it.length() > 0 }
            "hiddenChannels" -> listJson(k(p, "hidden_channels", true))
            "sort" -> JSONObject().also { o ->
                SORT_KINDS.forEach { kind ->
                    sp.getString(k(p, "sort_$kind", true), null)?.let { o.put(kind, it) }
                    if (sp.contains(k(p, "hide_watched_$kind", true))) o.put("hideWatched$kind", sp.getBoolean(k(p, "hide_watched_$kind", true), false))
                }
            }.takeIf { it.length() > 0 }
            "teams" -> listJson(k(p, "teams", true))
            "leagues" -> setJson(k(p, "leagues", true))
            "searches" -> listJson(k(p, "searches", true))
            "tidy" -> sp.getString(k(p, "tidy", true), null)?.let { try { JSONObject(it) } catch (e: Exception) { null } }
            "home" -> sp.getString(k(p, "home", true), null)?.let { try { JSONObject(it) } catch (e: Exception) { null } }
            else -> null
        }
    }

    private fun write(p: String, field: String, v: Any?) {
        val e = Prefs.store.edit()
        when (field) {
            "favorites" -> e.putString(k(p, "favorites", false), (v as? JSONArray ?: JSONArray()).toString())
            "recent" -> e.putString(k(p, "recent_live", false), (v as? JSONArray ?: JSONArray()).toString())
            "watched" -> e.putStringSet(k(p, "watched", false), strings(v))
            "hiddenCats" -> CAT_KINDS.forEach { kind ->
                val arr = (v as? JSONObject)?.optJSONArray(kind)
                if (arr == null) e.remove(k(p, "hide_cat_$kind", true)) else e.putStringSet(k(p, "hide_cat_$kind", true), strings(arr))
            }
            "orderCats" -> CAT_KINDS.forEach { kind ->
                val arr = (v as? JSONObject)?.optJSONArray(kind)
                if (arr == null) e.remove(k(p, "order_cat_$kind", true)) else e.putString(k(p, "order_cat_$kind", true), arr.toString())
            }
            "hiddenChannels" -> e.putString(k(p, "hidden_channels", true), (v as? JSONArray ?: JSONArray()).toString())
            "sort" -> SORT_KINDS.forEach { kind ->
                val o = v as? JSONObject
                val mode = o?.optString(kind).orEmpty()
                if (mode.isBlank()) e.remove(k(p, "sort_$kind", true)) else e.putString(k(p, "sort_$kind", true), mode)
                e.putBoolean(k(p, "hide_watched_$kind", true), o?.optBoolean("hideWatched$kind") == true)
            }
            "teams" -> e.putString(k(p, "teams", true), (v as? JSONArray ?: JSONArray()).toString())
            "leagues" -> if (v is JSONArray) e.putStringSet(k(p, "leagues", true), strings(v)) else e.remove(k(p, "leagues", true))
            "searches" -> e.putString(k(p, "searches", true), (v as? JSONArray ?: JSONArray()).toString())
            "tidy" -> if (v is JSONObject) e.putString(k(p, "tidy", true), v.toString()) else e.remove(k(p, "tidy", true))
            "home" -> if (v is JSONObject) e.putString(k(p, "home", true), v.toString()) else e.remove(k(p, "home", true))
        }
        e.apply()
    }

    private fun progress(p: String): JSONObject =
        Prefs.store.getString(k(p, "progress", false), null)?.let { try { JSONObject(it) } catch (e: Exception) { null } } ?: JSONObject()

    /** Data saved before sync existed has no change time; give it one so it isn't lost to an empty device. */
    private fun stampExisting() {
        val now = 1L
        if (Prefs.store.getLong("sync.t.profiles", 0L) == 0L && Prefs.store.contains("profiles")) {
            Prefs.store.edit().putLong("sync.t.profiles", now).apply()
        }
        for (p in Prefs.profiles()) for (f in FIELDS) {
            if (Prefs.stampOf(p.id, f) == 0L && read(p.id, f) != null) Prefs.setStamp(p.id, f, now)
        }
        // Resume points from before sync need a time too.
        for (p in Prefs.profiles()) {
            val root = progress(p.id)
            var changed = false
            root.keys().asSequence().toList().forEach { key ->
                val o = root.optJSONObject(key) ?: return@forEach
                if (o.optLong("t") == 0L) {
                    o.put("t", now)
                    changed = true
                }
            }
            if (changed) Prefs.store.edit().putString(k(p.id, "progress", false), root.toString()).apply()
        }
    }

    private fun snapshot(): JSONObject {
        val sp = Prefs.store
        val profiles = JSONArray()
        Prefs.profiles().forEach { profiles.put(JSONObject().put("id", it.id).put("name", it.name).put("color", it.color).put("t", it.t)) }
        val state = JSONObject().put("v", 1)
            .put("profiles", JSONObject().put("t", sp.getLong("sync.t.profiles", 0L)).put("v", profiles))
            .put("deleted", try { JSONObject(sp.getString("sync.deleted", null) ?: "{}") } catch (e: Exception) { JSONObject() })
        val all = JSONObject()
        for (p in Prefs.profiles()) {
            val o = JSONObject()
            for (f in FIELDS) {
                // A list that was cleared still goes out (empty), so the clear reaches other devices.
                val v = read(p.id, f) ?: if (Prefs.stampOf(p.id, f) > 0L) emptyFor(f) else continue
                o.put(f, JSONObject().put("t", Prefs.stampOf(p.id, f)).put("v", v))
            }
            o.put("progress", progress(p.id))
            all.put(p.id, o)
        }
        return state.put("p", all)
    }

    private fun emptyFor(f: String): Any = when (f) {
        "hiddenCats", "orderCats", "sort", "tidy", "home" -> JSONObject()
        "leagues" -> JSONObject.NULL
        else -> JSONArray()
    }

    private fun strings(a: Any?): Set<String> =
        (a as? JSONArray)?.let { arr -> (0 until arr.length()).map { arr.optString(it) }.toSet() } ?: emptySet()

    private fun sameProgress(a: JSONObject, b: JSONObject): Boolean {
        if (a.length() != b.length()) return false
        for (key in a.keys()) {
            if (a.optJSONObject(key)?.optLong("t") != b.optJSONObject(key)?.optLong("t")) return false
        }
        return true
    }

    private fun apply(state: JSONObject) {
        if (state.optInt("v") != 1) return
        var changed = false
        state.optJSONObject("profiles")?.let { remote ->
            val t = remote.optLong("t")
            val arr = remote.optJSONArray("v")
            if (arr != null && arr.length() > 0 && t >= Prefs.store.getLong("sync.t.profiles", 0L)) {
                val list = (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let { Prefs.Profile(it.optString("id"), it.optString("name"), it.optInt("color"), it.optLong("t")) }
                }.filter { it.id.isNotBlank() }
                if (list.isNotEmpty() && list != Prefs.profiles()) {
                    Prefs.adoptProfiles(list, t)
                    changed = true
                }
            }
        }
        state.optJSONObject("deleted")?.let { remote ->
            // Keep deletions made here while the request was out, too.
            val local = try { JSONObject(Prefs.store.getString("sync.deleted", null) ?: "{}") } catch (e: Exception) { JSONObject() }
            for (key in local.keys()) remote.put(key, maxOf(remote.optLong(key), local.optLong(key)))
            Prefs.store.edit().putString("sync.deleted", remote.toString()).apply()
            // A profile deleted on another device: drop what this TV still has saved for it.
            val alive = Prefs.profiles().map { it.id }.toSet()
            val e = Prefs.store.edit()
            for (id in remote.keys()) if (id !in alive && id != Prefs.MAIN_PROFILE) {
                Prefs.store.all.keys.filter { it.startsWith("p.$id.") || it.startsWith("sync.t.$id.") }.forEach { e.remove(it) }
            }
            e.apply()
        }
        val ps = state.optJSONObject("p") ?: JSONObject()
        for (id in ps.keys()) {
            val fields = ps.optJSONObject(id) ?: continue
            for (f in FIELDS) {
                val remote = fields.optJSONObject(f) ?: continue
                val t = remote.optLong("t")
                val newer = t > Prefs.stampOf(id, f)
                val moreWatched = f == "watched" && t > 0 && strings(remote.opt("v")) != strings(read(id, f))
                if (newer || moreWatched) {
                    // Watched marks only ever add up: keep any made here while the request was out.
                    val v = if (f == "watched") JSONArray((strings(remote.opt("v")) + strings(read(id, f))).toList()) else remote.opt("v")
                    write(id, f, v)
                    Prefs.setStamp(id, f, maxOf(t, Prefs.stampOf(id, f)))
                    changed = true
                }
            }
            fields.optJSONObject("progress")?.let { r ->
                // Resume points saved here while the request was out win over the reply's older copy.
                val local = progress(id)
                for (key in local.keys()) {
                    val l = local.optJSONObject(key) ?: continue
                    if (l.optLong("t") > (r.optJSONObject(key)?.optLong("t") ?: -1L)) r.put(key, l)
                }
                if (!sameProgress(r, local)) {
                    Prefs.store.edit().putString(k(id, "progress", false), r.toString()).apply()
                    changed = true
                }
            }
        }
        if (changed) main.post {
            Prefs.refreshAfterSync()
            onApplied?.invoke()
        }
    }
}
