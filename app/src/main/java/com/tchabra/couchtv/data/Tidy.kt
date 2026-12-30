package com.tchabra.couchtv.data

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/**
 * "Tidy your library": finds categories you'll likely never browse (other languages, adult, replays,
 * nearly empty ones) and duplicate copies of channels, and hides them in one step on every device.
 * What it hid is remembered, so it can all be put back. Same rules as the iPhone and computer app.
 */
object Tidy {
    data class Cat(val kind: Kind, val id: String, val name: String, val count: Int)
    class Group(val id: String, val title: String, var sub: String, val onByDefault: Boolean, val cats: MutableList<Cat> = mutableListOf(), val channels: MutableList<LiveChannel> = mutableListOf()) {
        val size get() = cats.size + channels.size
    }

    private val CODES = setOf("FR", "DE", "GER", "ES", "SP", "IT", "PT", "BR", "NL", "AR", "TR", "IN", "PK", "HI", "PL", "RU", "SE", "NO", "DK", "FI", "GR", "RO", "HU", "CZ", "SK",
        "AL", "EX", "YU", "LAT", "MX", "KR", "JP", "CN", "PH", "VN", "TH", "IL", "IR", "AF", "KU", "SO", "BG", "HR", "RS", "SI", "UA", "BE", "CH", "AT", "BD", "LK", "NP", "ARM", "CAR")
    private val WORDS = setOf("FRANCE", "FRENCH", "GERMANY", "GERMAN", "DEUTSCH", "DEUTSCHLAND", "ARABIC", "ARAB", "TURKEY", "TURKISH", "TURK", "INDIA", "INDIAN", "HINDI",
        "PUNJABI", "TAMIL", "TELUGU", "MALAYALAM", "BENGALI", "BANGLA", "GUJARATI", "MARATHI", "KANNADA", "PAKISTAN", "URDU", "SPAIN", "SPANISH", "ESPANA", "LATINO", "LATINA",
        "MEXICO", "PORTUGAL", "PORTUGUESE", "BRASIL", "BRAZIL", "ITALY", "ITALIAN", "ITALIA", "POLAND", "POLISH", "POLSKA", "RUSSIA", "RUSSIAN", "AFRICA", "AFRICAN",
        "NIGERIA", "KURDISH", "PERSIAN", "IRAN", "AFGHAN", "AFGHANISTAN", "ALBANIA", "ALBANIAN", "BALKAN", "EXYU", "GREECE", "GREEK", "ROMANIA", "ROMANIAN", "HUNGARY",
        "CZECH", "SLOVAKIA", "NETHERLANDS", "DUTCH", "BELGIUM", "SWEDEN", "SWEDISH", "NORWAY", "NORWEGIAN", "DENMARK", "DANISH", "FINLAND", "NORDIC", "SCANDINAVIA",
        "CHINA", "CHINESE", "JAPAN", "JAPANESE", "KOREA", "KOREAN", "FILIPINO", "PHILIPPINES", "PINOY", "VIETNAM", "VIETNAMESE", "THAI", "THAILAND", "ISRAEL", "SOMALI",
        "ETHIOPIA", "BANGLADESH", "NEPAL", "ARMENIA", "ARMENIAN", "UKRAINE", "BULGARIA", "CROATIA", "SERBIA", "BOSNIA", "MACEDONIA", "SLOVENIA", "QUEBEC", "MAGHREB",
        "CARAIBES", "ANTILLES", "VOSTFR", "DUBBED")
    private val SEP = Regex("^\\W*(?:[\\[(|┃▎]\\s*)?([A-Z]{2,3})\\s*(?:[\\])|┃▎:\\-–]|\\s+[|┃▎:\\-–])")
    private val ADULT = Regex("\\b(ADULTS?|XXX|PORN|EROTIC|FOR\\s+ADULTS)\\b|18\\s*\\+", RegexOption.IGNORE_CASE)
    private val REPLAY = Regex("24\\s*/\\s*7|\\b247\\b|\\bPPV\\b|REPLAY|\\bEVENTS?\\b|\\bRECAPS?\\b", RegexOption.IGNORE_CASE)
    private val BACKUP = Regex("\\b(BACKUP|ALT|B/U|RAW)\\b", RegexOption.IGNORE_CASE)

    private fun upper(s: String) = Regex("\\p{Mn}+").replace(Normalizer.normalize(s.uppercase(), Normalizer.Form.NFKD), "")

    fun isOtherLanguage(name: String): Boolean {
        val up = upper(name)
        SEP.find(up)?.let { if (it.groupValues[1] in CODES) return true }
        return up.split(Regex("[^A-Z]+")).any { it in WORDS }
    }

    private fun keepRank(c: LiveChannel, used: Set<String>): Int {
        if (c.id.toString() in used) return 100
        val backup = if (BACKUP.containsMatchIn(c.name)) -20 else 0
        return backup + when (Titles.clean(c.name).quality) { Titles.Quality.HD -> 10; null -> 9; Titles.Quality.UHD -> 6; Titles.Quality.SD -> 4 }
    }

    fun find(live: Section<LiveChannel>?, movies: Section<Movie>?, series: Section<Show>?): List<Group> {
        val lang = Group("lang", "Other languages", "", true)
        val adult = Group("adult", "Adult", "Hidden by default", true)
        val replay = Group("replay", "Replays & 24/7", "24/7 channels, PPV, event replays", false)
        val empty = Group("empty", "Nearly empty", "Categories with fewer than 3 titles", true)
        val dupes = Group("dupes", "Duplicate channels", "Extra HD, FHD and 4K copies", true)
        val favIds = Prefs.favoritesOf(Kind.LIVE).map { it.id }.toSet()
        val used = favIds + Prefs.recentChannels().map { it.id }
        fun scan(kind: Kind, cats: List<Category>, items: (String) -> List<Any>, idOf: (Any) -> Int) {
            val hidden = Prefs.hiddenCategories(kind)
            for (c in cats) {
                if (c.id in hidden) continue
                val list = items(c.id)
                if (kind == Kind.LIVE && list.any { idOf(it).toString() in favIds }) continue
                val cat = Cat(kind, c.id, c.name, list.size)
                when {
                    ADULT.containsMatchIn(c.name) -> adult.cats.add(cat)
                    isOtherLanguage(c.name) -> lang.cats.add(cat)
                    REPLAY.containsMatchIn(c.name) -> replay.cats.add(cat)
                    list.size < 3 -> empty.cats.add(cat)
                }
            }
        }
        live?.let { s -> scan(Kind.LIVE, s.categories, { s.itemsFor(it) }) { (it as LiveChannel).id } }
        movies?.let { s -> scan(Kind.MOVIE, s.categories, { s.itemsFor(it) }) { (it as Movie).id } }
        series?.let { s -> scan(Kind.SERIES, s.categories, { s.itemsFor(it) }) { (it as Show).id } }
        if (live != null) {
            val skip = (lang.cats + adult.cats).filter { it.kind == Kind.LIVE }.map { it.id }.toSet()
            val hiddenIds = Prefs.hiddenChannelIds()
            val hiddenCats = Prefs.hiddenCategories(Kind.LIVE)
            val byName = HashMap<String, MutableList<LiveChannel>>()
            for (c in live.items) {
                if (c.id.toString() in hiddenIds || c.categoryId in hiddenCats || c.categoryId in skip) continue
                // Same name and same country: "UK: Sky Sports" and "US: Sky Sports" aren't copies of each other.
                val k = (Titles.prefixTag(c.name) ?: "") + "|" + Titles.norm(BACKUP.replace(Titles.title(c.name), ""))
                if (k.substringAfter('|').length < 2) continue
                byName.getOrPut(k) { mutableListOf() }.add(c)
            }
            for (list in byName.values) {
                if (list.size < 2) continue
                val keep = list.maxByOrNull { keepRank(it, used) }
                list.filter { it !== keep && it.id.toString() !in used }.forEach { dupes.channels.add(it) }
            }
        }
        val codes = lang.cats.mapNotNull { SEP.find(upper(it.name))?.groupValues?.get(1)?.takeIf { c -> c in CODES } }.distinct()
        lang.sub = if (codes.isEmpty()) "Categories in other languages" else codes.take(5).joinToString(", ") + if (codes.size > 5) " and ${codes.size - 5} more" else ""
        return listOf(lang, adult, replay, empty, dupes).filter { it.size > 0 }
    }

    fun done(): Boolean = Prefs.tidyRecord()?.optBoolean("done") == true

    fun hasUndo(): Boolean {
        val r = Prefs.tidyRecord() ?: return false
        val cats = r.optJSONObject("cats")
        return (r.optJSONArray("channelKeys")?.length() ?: 0) > 0 || (r.optJSONArray("channels")?.length() ?: 0) > 0 ||
            (cats != null && cats.keys().asSequence().any { (cats.optJSONArray(it)?.length() ?: 0) > 0 })
    }

    fun apply(cats: List<Cat>, channels: List<LiveChannel>) {
        val prev = Prefs.tidyRecord() ?: JSONObject()
        val byKind = prev.optJSONObject("cats") ?: JSONObject()
        for (kind in listOf(Kind.LIVE, Kind.MOVIE, Kind.SERIES)) {
            val ids = cats.filter { it.kind == kind }.map { it.id }
            if (ids.isEmpty()) continue
            Prefs.setCategoriesHidden(kind, ids, true)
            val had = byKind.optJSONArray(kind.name)?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
            byKind.put(kind.name, JSONArray((had + ids).distinct()))
        }
        // Without pictures: there can be thousands, and they're kept in one record.
        val items = channels.map { SavedItem.of(it).copy(image = null) }
        if (items.isNotEmpty()) Prefs.hideChannels(items)
        // Only the keys: the channels themselves are already in the hidden list, and the record syncs.
        val keys = prev.optJSONArray("channelKeys") ?: JSONArray()
        val have = (0 until keys.length()).map { keys.optString(it) }.toHashSet()
        items.forEach { if (have.add(it.key)) keys.put(it.key) }
        val rec = JSONObject().put("at", System.currentTimeMillis()).put("done", true).put("cats", byKind).put("channelKeys", keys)
        prev.optJSONArray("channels")?.let { rec.put("channels", it) }
        Prefs.setTidyRecord(rec)
    }

    fun dismiss() {
        Prefs.setTidyRecord((Prefs.tidyRecord() ?: JSONObject()).put("at", System.currentTimeMillis()).put("done", true))
    }

    /** Puts back everything Tidy hid (anything you hid yourself stays hidden). Returns how many. */
    fun undo(): Int {
        val r = Prefs.tidyRecord() ?: return 0
        var n = 0
        r.optJSONObject("cats")?.let { cats ->
            for (k in cats.keys()) {
                val kind = try { Kind.valueOf(k) } catch (e: Exception) { continue }
                val ids = cats.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: continue
                val hidden = Prefs.hiddenCategories(kind)
                n += ids.count { it in hidden }
                Prefs.setCategoriesHidden(kind, ids, false)
            }
        }
        val keys = (r.optJSONArray("channelKeys")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()) +
            (r.optJSONArray("channels")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { o -> SavedItem.fromJson(o)?.key } } } ?: emptyList())
        if (keys.isNotEmpty()) {
            val hidden = Prefs.hiddenChannels().map { it.key }.toSet()
            n += keys.count { it in hidden }
            Prefs.unhideChannels(keys)
        }
        Prefs.setTidyRecord(JSONObject().put("at", System.currentTimeMillis()).put("done", true))
        return n
    }
}
