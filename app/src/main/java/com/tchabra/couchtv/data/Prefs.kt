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

    const val MAIN_PROFILE = "main"

    private lateinit var sp: SharedPreferences
    private var favoritesCache: List<SavedItem>? = null
    private var favoriteKeysCache: Set<String>? = null
    private var hiddenChannelCache: Set<String>? = null

    /** Bumped whenever hidden or reordered categories/channels change, so screens know to rebuild. */
    var arrangeVersion = 0
        private set

    fun init(context: Context) {
        if (!::sp.isInitialized) {
            sp = context.applicationContext.getSharedPreferences("couchtv", Context.MODE_PRIVATE)
        }
    }

    // ---- Sync bookkeeping: when each synced field last changed on this TV ----

    internal val store: SharedPreferences get() = sp

    /** Called after anything that syncs changes, so Sync can send it a few seconds later. */
    var onLocalChange: (() -> Unit)? = null

    /** Called after a change that can wait (a resume point while playing), so Sync sends it within a few minutes. */
    var onLocalChangeLater: (() -> Unit)? = null

    /** The storage key for one profile's setting; [x] marks settings added with profiles. */
    internal fun keyFor(profile: String, name: String, x: Boolean): String =
        if (profile == MAIN_PROFILE) (if (x) "x.$name" else name) else "p.$profile.$name"

    internal fun stampOf(profile: String, field: String): Long = sp.getLong("sync.t.$profile.$field", 0L)

    internal fun setStamp(profile: String, field: String, t: Long) {
        sp.edit().putLong("sync.t.$profile.$field", t).apply()
    }

    private fun touch(vararg fields: String) {
        val now = System.currentTimeMillis()
        if (fields.isNotEmpty()) {
            val e = sp.edit()
            fields.forEach {
                val k = "sync.t.$currentProfileId.$it"
                e.putLong(k, maxOf(now, sp.getLong(k, 0L) + 1))
            }
            e.apply()
        }
        onLocalChange?.invoke()
    }

    internal fun refreshAfterSync() = clearCaches()

    /** Writes the profile list exactly as another device sent it. */
    internal fun adoptProfiles(list: List<Profile>, t: Long) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("color", it.color).put("t", it.t)) }
        sp.edit().putString("profiles", arr.toString()).putLong("sync.t.profiles", t).apply()
        clearCaches()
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
        val list = readList(pk(KEY_FAVORITES))
        favoritesCache = list
        return list
    }

    fun isFavorite(key: String): Boolean {
        val keys = favoriteKeysCache ?: favorites().map { it.key }.toSet().also { favoriteKeysCache = it }
        return key in keys
    }

    /** Returns true if the item is now a favorite. */
    fun toggleFavorite(item: SavedItem): Boolean {
        val list = readList(pk(KEY_FAVORITES))
        val index = list.indexOfFirst { it.key == item.key }
        val added = if (index >= 0) {
            list.removeAt(index)
            false
        } else {
            list.add(0, item)
            true
        }
        writeList(pk(KEY_FAVORITES), list)
        favoritesCache = null
        favoriteKeysCache = null
        touch("favorites")
        return added
    }

    // ---- Recently watched channels ----

    fun recentChannels(): List<SavedItem> = readList(pk(KEY_RECENT_LIVE))

    fun addRecentChannel(item: SavedItem) {
        val list = readList(pk(KEY_RECENT_LIVE))
        list.removeAll { it.key == item.key }
        list.add(0, item)
        writeList(pk(KEY_RECENT_LIVE), list.take(24))
        touch("recent")
    }

    // ---- Resume positions for movies and episodes ----

    private fun progressRoot(): JSONObject =
        try {
            JSONObject(sp.getString(pk(KEY_PROGRESS), null) ?: "{}")
        } catch (e: Exception) {
            JSONObject()
        }

    /** Every resume point at once, as (positionMs, durationMs), for screens that show many. */
    fun progressSnapshot(): Map<String, Pair<Long, Long>> {
        val r = progressRoot()
        val out = HashMap<String, Pair<Long, Long>>()
        for (k in r.keys()) {
            val o = r.optJSONObject(k) ?: continue
            if (!o.optBoolean("del") && !o.optBoolean("next") && o.optLong("dur") > 0L) out[k] = o.optLong("pos") to o.optLong("dur")
        }
        return out
    }

    /** (positionMs, durationMs) or null. */
    fun progressOf(key: String): Pair<Long, Long>? {
        val o = progressRoot().optJSONObject(key) ?: return null
        if (o.optBoolean("del") || o.optBoolean("next") || o.optLong("dur") <= 0L) return null
        return o.optLong("pos") to o.optLong("dur")
    }

    /** Which kind of device this is, shown on the others as "Continue from the TV". */
    const val DEVICE = "TV"

    /** [final] is the save when the player closes; the ones every few seconds while playing aren't.
     *  [next]: for an episode, the one after it, which waits in Continue watching once this one is finished. */
    fun saveProgress(item: SavedItem, posMs: Long, durMs: Long, final: Boolean = false, next: SavedItem? = null) {
        if (durMs <= 0) return
        val root = progressRoot()
        val prev = root.optJSONObject(item.key)
        val nearEnd = posMs >= durMs * 0.95 || (durMs > 600_000 && durMs - posMs < 90_000)
        val live = prev != null && !prev.optBoolean("del")
        val waiting = live && prev!!.optBoolean("next")
        // Paused, or barely moved: nothing worth saving (or sending to other devices).
        if (!final && !nearEnd && live && !waiting && kotlin.math.abs(prev!!.optLong("pos") - posMs) < 5_000) return
        // A waiting "next episode" stays put until it's actually been watched for a bit.
        if (waiting && !nearEnd && posMs < 20_000) return
        if (nearEnd) markWatched(item.key)
        val nextPrev = next?.let { root.optJSONObject(it.key) }
        val addNext = nearEnd && next != null && !isWatched(next.key) && (nextPrev == null || nextPrev.optBoolean("del"))
        if ((nearEnd || posMs < 20_000) && !live && !addNext) return // nothing saved for it, nothing to clear
        val t = maxOf(System.currentTimeMillis(), (prev?.optLong("t") ?: 0L) + 1)
        if (addNext) {
            root.put(next!!.key, JSONObject().put("pos", 0).put("dur", 0).put("t", t + 1).put("item", next.toJson()).put("next", true).put("dev", DEVICE))
        }
        if (nearEnd || posMs < 20_000) {
            // A marker instead of a plain delete, so other devices drop it too.
            root.put(item.key, tombstone(prev))
        } else {
            root.put(
                item.key,
                JSONObject()
                    .put("pos", posMs)
                    .put("dur", durMs)
                    .put("t", t)
                    .put("item", item.toJson())
                    .put("dev", DEVICE)
            )
        }
        if (root.length() > 60) {
            val keys = root.keys().asSequence().toList()
                .sortedBy { root.optJSONObject(it)?.optLong("t") ?: 0L }
            keys.take(root.length() - 60).forEach { root.remove(it) }
        }
        sp.edit().putString(pk(KEY_PROGRESS), root.toString()).apply()
        if (final || nearEnd || !live || addNext) touch() else onLocalChangeLater?.invoke()
    }

    private fun tombstone(prev: JSONObject?) =
        JSONObject().put("t", maxOf(System.currentTimeMillis(), (prev?.optLong("t") ?: 0L) + 1)).put("del", true)

    fun removeProgress(key: String) {
        val root = progressRoot()
        root.put(key, tombstone(root.optJSONObject(key)))
        sp.edit().putString(pk(KEY_PROGRESS), root.toString()).apply()
        touch()
    }

    /** [next]: the episode after one that was finished, waiting to be started. [dev]: where it was last watched. */
    data class Resume(val item: SavedItem, val posMs: Long, val durMs: Long, val next: Boolean = false, val dev: String? = null, val t: Long = 0L)

    fun continueWatching(): List<Resume> {
        val root = progressRoot()
        val out = ArrayList<Resume>()
        for (k in root.keys()) {
            val o = root.optJSONObject(k) ?: continue
            if (o.optBoolean("del")) continue
            val item = o.optJSONObject("item")?.let { SavedItem.fromJson(it) } ?: continue
            val next = o.optBoolean("next")
            if (!next && o.optLong("dur") <= 0L) continue
            out.add(Resume(item, if (next) 0L else o.optLong("pos"), o.optLong("dur"), next, o.optString("dev").ifBlank { null }, o.optLong("t")))
        }
        return out.sortedByDescending { it.t }
    }

    fun clearHistory() {
        val root = progressRoot()
        root.keys().asSequence().toList().forEach { root.put(it, tombstone(root.optJSONObject(it))) }
        // An empty list rather than no list, so the clear reaches other devices.
        sp.edit().putString(pk(KEY_PROGRESS), root.toString()).putString(pk(KEY_RECENT_LIVE), "[]").apply()
        touch("recent")
    }

    // ---- Watched movies and episodes ----

    fun isWatched(key: String): Boolean = sp.getStringSet(pk(KEY_WATCHED), null)?.contains(key) == true

    /** Ids of watched movies: for going through the whole library without building a key for each one. */
    fun watchedMovieIds(): Set<Int> = movieIds(sp.getStringSet(pk(KEY_WATCHED), null) ?: emptySet())

    /** The movie ids among keys such as "MOVIE:123". */
    fun movieIds(keys: Collection<String>): Set<Int> =
        keys.mapNotNullTo(HashSet()) { if (it.startsWith("MOVIE:")) it.substring(6).toIntOrNull() else null }

    fun markWatched(key: String) {
        val set = HashSet(sp.getStringSet(pk(KEY_WATCHED), null) ?: emptySet())
        if (set.add(key)) {
            sp.edit().putStringSet(pk(KEY_WATCHED), set).apply()
            touch("watched")
        }
    }

    fun favoritesOf(kind: Kind): List<SavedItem> = favorites().filter { it.kind == kind }

    /** Moves a favorite past its neighbour of the same kind. Returns false at either end. */
    fun moveFavorite(key: String, delta: Int): Boolean {
        val list = readList(pk(KEY_FAVORITES))
        val from = list.indexOfFirst { it.key == key }
        if (from < 0) return false
        val kind = list[from].kind
        val sameKind = list.indices.filter { list[it].kind == kind }
        val pos = sameKind.indexOf(from)
        val target = sameKind.getOrNull(pos + delta) ?: return false
        val item = list[from]
        list[from] = list[target]
        list[target] = item
        writeList(pk(KEY_FAVORITES), list)
        favoritesCache = null
        favoriteKeysCache = null
        arrangeVersion++
        touch("favorites")
        return true
    }

    /** Puts favorites of one kind in this order, keeping the others where they are. */
    fun setFavoriteOrder(kind: Kind, keys: List<String>) {
        val list = readList(pk(KEY_FAVORITES))
        val byKey = list.associateBy { it.key }
        val ordered = ArrayDeque(keys.mapNotNull { byKey[it] } + list.filter { it.kind == kind && it.key !in keys })
        val out = list.map { if (it.kind == kind) ordered.removeFirst() else it }
        writeList(pk(KEY_FAVORITES), out)
        favoritesCache = null
        favoriteKeysCache = null
        arrangeVersion++
        touch("favorites")
    }

    // ---- Profiles ----

    /** [t] is when this profile was added or last renamed or recolored, for sync. */
    data class Profile(val id: String, val name: String, val color: Int, val t: Long = 0L)

    fun profiles(): List<Profile> {
        val raw = sp.getString("profiles", null)
        val out = ArrayList<Profile>()
        if (raw != null) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    out += Profile(o.optString("id"), o.optString("name"), o.optInt("color"), o.optLong("t"))
                }
            } catch (e: Exception) {
                // Fall back to the single default profile below.
            }
        }
        if (out.none { it.id.isNotBlank() }) out += Profile(MAIN_PROFILE, "Ty", 0)
        return out.filter { it.id.isNotBlank() }
    }

    private fun saveProfiles(list: List<Profile>) {
        val now = System.currentTimeMillis()
        val before = profiles().associateBy { it.id }
        val arr = JSONArray()
        list.forEach {
            val old = before[it.id]
            val t = if (old == null || old.name != it.name || old.color != it.color) maxOf(now, (old?.t ?: 0L) + 1) else old.t
            arr.put(JSONObject().put("id", it.id).put("name", it.name).put("color", it.color).put("t", t))
        }
        sp.edit().putString("profiles", arr.toString()).putLong("sync.t.profiles", System.currentTimeMillis()).apply()
        profileIdCache = null
        onLocalChange?.invoke()
    }

    private var profileIdCache: String? = null

    val currentProfileId: String
        get() {
            profileIdCache?.let { return it }
            val id = sp.getString("profile", MAIN_PROFILE) ?: MAIN_PROFILE
            val all = profiles()
            return (if (all.any { it.id == id }) id else all.first().id).also { profileIdCache = it }
        }

    fun currentProfile(): Profile = profiles().let { all -> all.firstOrNull { it.id == currentProfileId } ?: all.first() }

    fun switchProfile(id: String) {
        sp.edit().putString("profile", id).apply()
        clearCaches()
    }

    fun addProfile(name: String): Profile {
        val all = profiles()
        val used = all.map { it.color }.toSet()
        val color = (0 until 8).firstOrNull { it !in used } ?: (all.size % 8)
        val p = Profile("p" + System.currentTimeMillis().toString(36), name.trim().ifEmpty { "Profile ${all.size + 1}" }, color)
        saveProfiles(all + p)
        return p
    }

    fun renameProfile(id: String, name: String) {
        saveProfiles(profiles().map { if (it.id == id) it.copy(name = name.trim().ifEmpty { it.name }) else it })
    }

    fun setProfileColor(id: String, color: Int) {
        saveProfiles(profiles().map { if (it.id == id) it.copy(color = color) else it })
    }

    /** Deletes a profile and everything saved for it. The last profile can't be deleted. */
    fun deleteProfile(id: String): Boolean {
        val all = profiles()
        if (all.size <= 1 || all.none { it.id == id }) return false
        val e = sp.edit()
        val deleted = try { JSONObject(sp.getString("sync.deleted", null) ?: "{}") } catch (x: Exception) { JSONObject() }
        e.putString("sync.deleted", deleted.put(id, System.currentTimeMillis()).toString())
        if (id == MAIN_PROFILE) {
            listOf(KEY_FAVORITES, KEY_RECENT_LIVE, KEY_PROGRESS, KEY_WATCHED).forEach { e.remove(it) }
            sp.all.keys.filter { it.startsWith("x.") }.forEach { e.remove(it) }
        } else {
            sp.all.keys.filter { it.startsWith("p.$id.") }.forEach { e.remove(it) }
        }
        // Its change times go too, so if it's ever added back its data downloads again.
        sp.all.keys.filter { it.startsWith("sync.t.$id.") }.forEach { e.remove(it) }
        e.apply()
        saveProfiles(all.filter { it.id != id })
        if (currentProfileId == id || sp.getString("profile", null) == id) switchProfile(profiles().first().id)
        return true
    }

    /** Per-profile key. The first profile keeps the original keys, so nothing saved before profiles is lost. */
    private fun pk(name: String): String = if (currentProfileId == MAIN_PROFILE) name else "p.$currentProfileId.$name"

    /** Per-profile key for settings added with profiles. */
    private fun xk(name: String): String = if (currentProfileId == MAIN_PROFILE) "x.$name" else "p.$currentProfileId.$name"

    private fun clearCaches() {
        profileIdCache = null
        favoritesCache = null
        favoriteKeysCache = null
        hiddenChannelCache = null
        arrangeVersion++
    }

    // ---- Hidden and reordered categories ----

    fun hiddenCategories(kind: Kind): Set<String> = sp.getStringSet(xk("hide_cat_${kind.name}"), null)?.toSet() ?: emptySet()

    fun setCategoryHidden(kind: Kind, id: String, hidden: Boolean) {
        val set = HashSet(hiddenCategories(kind))
        if (hidden) set.add(id) else set.remove(id)
        sp.edit().putStringSet(xk("hide_cat_${kind.name}"), set).apply()
        arrangeVersion++
        touch("hiddenCats")
    }

    fun categoryOrder(kind: Kind): List<String> {
        val raw = sp.getString(xk("order_cat_${kind.name}"), null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotEmpty() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun setCategoryOrder(kind: Kind, ids: List<String>) {
        val arr = JSONArray()
        ids.forEach { arr.put(it) }
        sp.edit().putString(xk("order_cat_${kind.name}"), arr.toString()).apply()
        arrangeVersion++
        touch("orderCats")
    }

    /** Back to the provider's order; hidden categories stay hidden. */
    fun resetCategories(kind: Kind) {
        sp.edit().remove(xk("order_cat_${kind.name}")).apply()
        arrangeVersion++
        touch("orderCats")
    }

    // ---- Hidden channels ----

    fun hiddenChannels(): List<SavedItem> = readList(xk("hidden_channels"))

    /** Stream ids of hidden channels. */
    fun hiddenChannelIds(): Set<String> =
        hiddenChannelCache ?: hiddenChannels().map { it.id }.toSet().also { hiddenChannelCache = it }

    /** Hides or shows many categories at once (Tidy). */
    fun setCategoriesHidden(kind: Kind, ids: Collection<String>, hidden: Boolean) {
        val set = HashSet(hiddenCategories(kind))
        if (hidden) set.addAll(ids) else set.removeAll(ids.toSet())
        sp.edit().putStringSet(xk("hide_cat_${kind.name}"), set).apply()
        arrangeVersion++
        touch("hiddenCats")
    }

    /** Hides many channels at once (Tidy); favorites are never passed in. */
    fun hideChannels(items: Collection<SavedItem>) {
        val list = readList(xk("hidden_channels"))
        val have = list.map { it.key }.toHashSet()
        items.forEach { if (have.add(it.key)) list.add(it) }
        writeList(xk("hidden_channels"), list)
        hiddenChannelCache = null
        arrangeVersion++
        touch("hiddenChannels")
    }

    fun hideChannel(item: SavedItem) {
        val list = readList(xk("hidden_channels"))
        if (list.none { it.key == item.key }) list.add(0, item)
        writeList(xk("hidden_channels"), list)
        if (isFavorite(item.key)) toggleFavorite(item)
        hiddenChannelCache = null
        arrangeVersion++
        touch("hiddenChannels")
    }

    fun unhideChannels(keys: Collection<String>) {
        writeList(xk("hidden_channels"), readList(xk("hidden_channels")).filter { it.key !in keys })
        hiddenChannelCache = null
        arrangeVersion++
        touch("hiddenChannels")
    }

    // ---- Sorting Movies and Shows ----

    /** "added", "az", "rating" or "year". */
    fun sortMode(kind: Kind): String = sp.getString(xk("sort_${kind.name}"), "added") ?: "added"

    fun setSortMode(kind: Kind, mode: String) {
        sp.edit().putString(xk("sort_${kind.name}"), mode).apply()
        arrangeVersion++
        touch("sort")
    }

    fun hideWatched(kind: Kind): Boolean = sp.getBoolean(xk("hide_watched_${kind.name}"), false)

    fun setHideWatched(kind: Kind, hide: Boolean) {
        sp.edit().putBoolean(xk("hide_watched_${kind.name}"), hide).apply()
        arrangeVersion++
        touch("sort")
    }

    // ---- Sports ----

    /** League ids shown on Home and under All in Sports. */
    fun leagues(): Set<String> = sp.getStringSet(xk("leagues"), null)?.toSet()
        ?: setOf("nfl", "cfb", "nba", "cbb", "nhl", "mlb")

    fun setLeagues(ids: Set<String>) {
        sp.edit().putStringSet(xk("leagues"), HashSet(ids)).apply()
        touch("leagues")
    }

    /** Followed teams as "league:teamId" with a display name, e.g. ("nfl:23", "Pittsburgh Steelers"). */
    fun myTeams(): List<Pair<String, String>> {
        val raw = sp.getString(xk("teams"), null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { it.optString("key") to it.optString("name") }
            }.filter { it.first.isNotEmpty() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun isMyTeam(key: String): Boolean = myTeams().any { it.first == key }

    /** Returns true if the team is now followed. */
    fun toggleTeam(key: String, name: String): Boolean {
        val list = myTeams().toMutableList()
        val followed = list.any { it.first == key }
        if (followed) list.removeAll { it.first == key } else list.add(key to name)
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("key", it.first).put("name", it.second)) }
        sp.edit().putString(xk("teams"), arr.toString()).apply()
        touch("teams")
        return !followed
    }

    // ---- Recent searches and Tidy (synced) ----

    fun recentSearches(): List<String> = try {
        val arr = JSONArray(sp.getString(xk("searches"), null) ?: "[]")
        (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
    } catch (e: Exception) {
        emptyList()
    }

    fun addSearch(text: String) {
        val t = text.trim()
        if (t.length < 2) return
        val list = listOf(t) + recentSearches().filterNot { it.equals(t, ignoreCase = true) }
        sp.edit().putString(xk("searches"), JSONArray(list.take(8)).toString()).apply()
        touch("searches")
    }

    fun clearSearches() {
        sp.edit().putString(xk("searches"), "[]").apply()
        touch("searches")
    }

    /** What "Tidy your library" hid, so it can be put back; null when it was never used. */
    fun tidyRecord(): JSONObject? = sp.getString(xk("tidy"), null)?.let { try { JSONObject(it) } catch (e: Exception) { null } }

    fun setTidyRecord(o: JSONObject) {
        sp.edit().putString(xk("tidy"), o.toString()).apply()
        touch("tidy")
    }

    // ---- Home rows: order and which are hidden, per profile (synced) ----

    /** Row ids in the order the person set, and the hidden ones. Rows not listed keep their usual place. */
    fun homeLayout(): Pair<List<String>, Set<String>> = try {
        val o = JSONObject(sp.getString(xk("home"), null) ?: "{}")
        val order = o.optJSONArray("order")?.let { a -> (0 until a.length()).map { a.optString(it) }.distinct() } ?: emptyList()
        val hidden = o.optJSONArray("hidden")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() } ?: emptySet()
        order to hidden
    } catch (e: Exception) {
        emptyList<String>() to emptySet()
    }

    fun setHomeLayout(order: List<String>, hidden: Set<String>) {
        sp.edit().putString(xk("home"), JSONObject().put("order", JSONArray(order)).put("hidden", JSONArray(hidden.toList())).toString()).apply()
        touch("home")
    }

    fun resetHomeLayout() {
        sp.edit().putString(xk("home"), "{}").apply()
        touch("home")
    }

    /** A plan that allows only one stream at a time: Multiview can't work, so it's hidden. */
    val oneStream: Boolean get() = maxConnections == 1

    /** City used to pick local CBS, NBC, ABC and FOX channels for games. */
    var localCity: String
        get() = sp.getString("local_city", "Chicago") ?: "Chicago"
        set(value) = sp.edit().putString("local_city", value.trim()).apply()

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
