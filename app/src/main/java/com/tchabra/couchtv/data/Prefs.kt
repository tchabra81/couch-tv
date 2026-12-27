package com.tchabra.couchtv.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Everything the app remembers on the TV: login, settings, favorites, history. */
object Prefs {
    const val UA_VLC = "VLC/3.0.20 LibVLC/3.0.20"
    const val UA_SMARTERS = "IPTVSmartersPlayer"
    const val UA_BROWSER =
        "Mozilla/5.0 (Linux; Android 9; AFTKA) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
    val USER_AGENTS = listOf("VLC" to UA_VLC, "IPTV Smarters" to UA_SMARTERS, "Web browser" to UA_BROWSER)

    private const val KEY_FAVORITES = "favorites"
    private const val KEY_RECENT_LIVE = "recent_live"
    private const val KEY_PROGRESS = "progress"
    private const val KEY_WATCHED = "watched"

    private lateinit var sp: SharedPreferences
    private var favoritesCache: List<SavedItem>? = null
    private var favoriteKeysCache: Set<String>? = null

    fun init(context: Context) {
        if (!::sp.isInitialized) {
            sp = context.applicationContext.getSharedPreferences("couchtv", Context.MODE_PRIVATE)
        }
    }

    var account: Account?
        get() {
            val server = sp.getString("server", null) ?: return null
            val user = sp.getString("user", null) ?: return null
            val pass = sp.getString("pass", null) ?: return null
            return Account(server, user, pass)
        }
        set(value) {
            val e = sp.edit()
            if (value == null) {
                e.remove("server").remove("user").remove("pass")
            } else {
                e.putString("server", value.server).putString("user", value.username).putString("pass", value.password)
            }
            e.apply()
        }

    /** "m3u8" (HLS) or "ts" for live channels. */
    var streamFormat: String
        get() = sp.getString("format", "m3u8") ?: "m3u8"
        set(value) = sp.edit().putString("format", value).apply()

    var userAgent: String
        get() = sp.getString("ua", UA_VLC) ?: UA_VLC
        set(value) = sp.edit().putString("ua", value).apply()

    /** Live TV's preview window: "sound", "muted" or "off". */
    var previewMode: String
        get() = sp.getString("preview", "sound") ?: "sound"
        set(value) = sp.edit().putString("preview", value).apply()

    /** How many streams the provider allows at once; 0 when not known yet. */
    var maxConnections: Int
        get() = sp.getInt("max_cons", 0)
        set(value) = sp.edit().putInt("max_cons", value).apply()

    /** Remembers the plan's stream limit from a login answer. */
    fun rememberLimits(info: AccountInfo) {
        info.maxConnections?.trim()?.toIntOrNull()?.takeIf { it > 0 }?.let { maxConnections = it }
    }

    // ---- Favorites ----

    fun favorites(): List<SavedItem> {
        favoritesCache?.let { return it }
        val list = readList(KEY_FAVORITES)
        favoritesCache = list
        return list
    }

    fun isFavorite(key: String): Boolean {
        val keys = favoriteKeysCache ?: favorites().map { it.key }.toSet().also { favoriteKeysCache = it }
        return key in keys
    }

    /** Returns true if the item is now a favorite. */
    fun toggleFavorite(item: SavedItem): Boolean {
        val list = readList(KEY_FAVORITES)
        val index = list.indexOfFirst { it.key == item.key }
        val added = if (index >= 0) {
            list.removeAt(index)
            false
        } else {
            list.add(0, item)
            true
        }
        writeList(KEY_FAVORITES, list)
        favoritesCache = null
        favoriteKeysCache = null
        return added
    }

    // ---- Recently watched channels ----

    fun recentChannels(): List<SavedItem> = readList(KEY_RECENT_LIVE)

    fun addRecentChannel(item: SavedItem) {
        val list = readList(KEY_RECENT_LIVE)
        list.removeAll { it.key == item.key }
        list.add(0, item)
        writeList(KEY_RECENT_LIVE, list.take(24))
    }

    // ---- Resume positions for movies and episodes ----

    private fun progressRoot(): JSONObject =
        try {
            JSONObject(sp.getString(KEY_PROGRESS, null) ?: "{}")
        } catch (e: Exception) {
            JSONObject()
        }

    /** (positionMs, durationMs) or null. */
    fun progressOf(key: String): Pair<Long, Long>? {
        val o = progressRoot().optJSONObject(key) ?: return null
        return o.optLong("pos") to o.optLong("dur")
    }

    fun saveProgress(item: SavedItem, posMs: Long, durMs: Long) {
        if (durMs <= 0) return
        val root = progressRoot()
        val nearEnd = posMs >= durMs * 0.95 || (durMs > 600_000 && durMs - posMs < 90_000)
        if (nearEnd) markWatched(item.key)
        if (nearEnd || posMs < 20_000) {
            root.remove(item.key)
        } else {
            root.put(
                item.key,
                JSONObject()
                    .put("pos", posMs)
                    .put("dur", durMs)
                    .put("t", System.currentTimeMillis())
                    .put("item", item.toJson())
            )
        }
        if (root.length() > 40) {
            val keys = root.keys().asSequence().toList()
                .sortedBy { root.optJSONObject(it)?.optLong("t") ?: 0L }
            keys.take(root.length() - 40).forEach { root.remove(it) }
        }
        sp.edit().putString(KEY_PROGRESS, root.toString()).apply()
    }

    fun removeProgress(key: String) {
        val root = progressRoot()
        root.remove(key)
        sp.edit().putString(KEY_PROGRESS, root.toString()).apply()
    }

    data class Resume(val item: SavedItem, val posMs: Long, val durMs: Long)

    fun continueWatching(): List<Resume> {
        val root = progressRoot()
        val out = ArrayList<Pair<Long, Resume>>()
        for (k in root.keys()) {
            val o = root.optJSONObject(k) ?: continue
            val item = o.optJSONObject("item")?.let { SavedItem.fromJson(it) } ?: continue
            out.add(o.optLong("t") to Resume(item, o.optLong("pos"), o.optLong("dur")))
        }
        return out.sortedByDescending { it.first }.map { it.second }
    }

    fun clearHistory() {
        sp.edit().remove(KEY_PROGRESS).remove(KEY_RECENT_LIVE).remove(KEY_WATCHED).apply()
    }

    // ---- Watched movies and episodes ----

    fun isWatched(key: String): Boolean = sp.getStringSet(KEY_WATCHED, null)?.contains(key) == true

    fun markWatched(key: String) {
        val set = HashSet(sp.getStringSet(KEY_WATCHED, null) ?: emptySet())
        if (set.add(key)) {
            // Keep the set from growing without bound.
            val trimmed = if (set.size > 2000) set.toList().takeLast(1500).toHashSet() else set
            sp.edit().putStringSet(KEY_WATCHED, trimmed).apply()
        }
    }

    fun favoritesOf(kind: Kind): List<SavedItem> = favorites().filter { it.kind == kind }

    fun signOut() {
        account = null
    }

    // ---- helpers ----

    private fun readList(key: String): MutableList<SavedItem> {
        val raw = sp.getString(key, null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<SavedItem>()
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { SavedItem.fromJson(it) }?.let { out.add(it) }
            }
            out
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    private fun writeList(key: String, list: List<SavedItem>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        sp.edit().putString(key, arr.toString()).apply()
    }
}
