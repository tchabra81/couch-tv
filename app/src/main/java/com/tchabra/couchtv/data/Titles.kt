package com.tchabra.couchtv.data

import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/**
 * Tidies the provider's titles ("EN - Heat Wave (2024) [4K]"), works out quality badges, groups
 * copies of the same movie into one card, and matches searches that are close but not exact.
 * Same rules as the iPhone and computer app.
 */
object Titles {
    enum class Quality { UHD, HD, SD }

    data class Clean(val title: String, val year: Int, val quality: Quality?, val hdr: Boolean, val lang: String?)

    private val TAGS = setOf(
        "EN", "ENG", "FR", "DE", "GER", "ES", "SPA", "IT", "PT", "BR", "NL", "AR", "TR", "IN", "HI", "PL", "RU", "SE", "SW", "NO", "DK", "FI", "GR",
        "RO", "HU", "CZ", "AL", "EX", "LAT", "LATINO", "MULTI", "UK", "US", "USA", "CA", "AU", "IR", "PK", "KR", "JP", "CN", "PH", "VN", "TH", "IL",
        "MX", "KU", "AF", "SO", "BG", "HR", "RS", "SI", "SK", "UA", "BE", "CH", "AT", "IE", "NZ", "ZA", "NG", "4K", "UHD", "FHD", "HD", "SD", "HEVC",
        "NF", "NETFLIX", "AMZ", "AMAZON", "DSNP", "DISNEY", "ATV", "APPLE", "HMAX", "MAX", "HULU", "PCOK", "PMTP", "VOD", "NEW", "TOP", "3D", "IMDB", "VIP"
    )
    private val LANG_TAGS = setOf(
        "EN", "ENG", "FR", "DE", "GER", "ES", "SPA", "IT", "PT", "BR", "NL", "AR", "TR", "IN", "HI", "PL", "RU", "SE", "SW", "NO", "DK",
        "FI", "GR", "RO", "HU", "CZ", "AL", "EX", "LAT", "LATINO", "MULTI", "KR", "JP", "CN", "PH", "VN", "TH", "IL", "MX", "KU", "AF", "SO", "BG", "HR", "RS", "SI", "SK", "UA"
    )
    private val NOTE_WORDS = Regex("^(SUB|SUBS|DUB|DUBBED|DUAL|VOSTFR|VOST|HDR|HDR10|DV|ATMOS|REMUX|BLURAY|WEB|WEBRIP|WEB-DL|2160P|1080P|720P|480P|EXTENDED|UNRATED|IMAX)$")
    private val PREFIX = Regex("^\\s*(?:[\\[(|┃【]\\s*)?([A-Za-z0-9+]{2,8})(?:\\s*[\\])|┃】])?\\s*(?:[-–—:|•]\\s*|(?<=[\\])|┃】])\\s*)")
    private val YEAR_END = Regex("[\\s(\\[-]*\\b((?:19[2-9]|20[0-4])\\d)\\b[)\\]]?\\s*$")
    private val BRACKETS = Regex("[\\[(【]([^\\])】]{0,30})[\\])】]")
    private val TAIL = Regex("[\\s|-]+(4K|UHD|FHD|HD|SD|HDR10|HDR|DV|HEVC|1080p|720p|2160p|MULTI|ATMOS)\\s*$", RegexOption.IGNORE_CASE)

    private val cache = ConcurrentHashMap<String, Clean>()

    // Tags that are also English words: only taken off in capitals, and never from "IT: Chapter…".
    private val WORDLIKE = setOf("IT", "IN", "NO", "AL", "MAX", "TOP", "NEW", "VIP", "UP", "ATV")
    private val THIS_YEAR = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)

    // This runs on every title in the library (100,000 on some providers), so each pattern is only tried on
    // names that could match it: a pattern costs far more than a look at a few letters.
    private val SPACES = Regex("\\s+")
    private val YEAR_ONLY = Regex("^\\s*(19|20)\\d\\d\\s*$")
    private val NOTE_SPLIT = Regex("[\\s,/+-]+")
    private val END_MARKS = Regex("\\s+[-–|:]+\\s*$")
    private val START_MARKS = Regex("^[\\s\\-–|:]+")
    private val IT_TITLES = WORDLIKE.associateWith { Regex("^\\s*${it}\\s*:\\s*(Chapter|Welcome)", RegexOption.IGNORE_CASE) }
    private const val PREFIX_ENDS = "-–—:|•])┃】"
    private const val TAIL_ENDS = "KDRVCPIS0"

    private fun oneSpace(s: String): String {
        for (i in s.indices) {
            val c = s[i]
            if (c.code in 9..13 || (c == ' ' && i + 1 < s.length && s[i + 1] == ' ')) return SPACES.replace(s, " ")
        }
        return s
    }

    private fun mayHavePrefix(s: String): Boolean {
        for (i in 1 until minOf(s.length, 18)) if (s[i] in PREFIX_ENDS) return true
        return false
    }

    fun clean(raw: String): Clean {
        cache[raw]?.let { return it }
        var s = oneSpace(raw).trim()
        var quality: Quality? = null
        var hdr = false
        var lang: String? = null
        fun note(tag: String) {
            val t = tag.uppercase()
            when {
                t == "4K" || t == "UHD" || t == "2160P" -> quality = Quality.UHD
                t == "FHD" || t == "HD" || t == "1080P" || t == "720P" -> if (quality == null) quality = Quality.HD
                t == "SD" || t == "480P" -> if (quality == null) quality = Quality.SD
                t in LANG_TAGS && lang == null -> lang = if (t == "ENG") "EN" else t
            }
            if (t == "HDR" || t == "HDR10" || t == "DV") hdr = true
        }
        for (i in 0 until 3) {
            if (!mayHavePrefix(s)) break
            val m = PREFIX.find(s) ?: break
            val tag = m.groupValues[1].uppercase()
            if (m.range.first != 0 || tag !in TAGS || m.value.length >= s.length) break
            // Word-like tags only count in capitals: "IT - ..." is Italian, "It: ..." and "Up - ..." are titles.
            if (tag in WORDLIKE && m.groupValues[1] != tag) break
            // "IT: Chapter Two" is a title, not an Italian tag.
            if (tag in WORDLIKE && IT_TITLES.getValue(tag).containsMatchIn(s)) break
            note(tag)
            s = s.substring(m.value.length)
        }
        if (s.any { it == '(' || it == '[' || it == '【' }) s = BRACKETS.replace(s) { m ->
            val inner = m.groupValues[1]
            if (YEAR_ONLY.matches(inner)) return@replace m.value
            val words = inner.uppercase().split(NOTE_SPLIT).filter { it.isNotEmpty() }
            if (words.isEmpty() || !words.all { it in TAGS || NOTE_WORDS.matches(it) }) return@replace m.value
            words.forEach { note(it) }
            " "
        }
        for (i in 0 until 4) {
            val last = s.trimEnd().lastOrNull() ?: break
            if (last.uppercaseChar() !in TAIL_ENDS) break
            val m = TAIL.find(s) ?: break
            note(m.groupValues[1])
            s = s.substring(0, m.range.first)
        }
        var year = 0
        val end = s.trimEnd().lastOrNull()
        if (end != null && (end in '0'..'9' || end == ')' || end == ']')) YEAR_END.find(s)?.let { m ->
            val y = m.groupValues[1].toInt()
            // A year in brackets is the release year; a bare one only when it isn't in the future ("Blade Runner 2049" keeps its 2049).
            val bracketed = m.value.trim().startsWith("(") || m.value.trim().startsWith("[")
            if (m.range.first > 0 && (bracketed || y <= THIS_YEAR + 1)) {
                year = y
                s = s.substring(0, m.range.first)
            }
        }
        s.trimEnd().lastOrNull()?.let { if (it == '-' || it == '–' || it == '|' || it == ':') s = END_MARKS.replace(s, "") }
        s.trimStart().firstOrNull()?.let { if (it == '-' || it == '–' || it == '|' || it == ':') s = START_MARKS.replace(s, "") }
        s = oneSpace(s).trim()
        val out = Clean(s.ifEmpty { raw.trim() }, year, quality, hdr, lang)
        if (cache.size > 200_000) cache.clear()
        cache[raw] = out
        return out
    }

    /** Just the tidy title. */
    fun title(raw: String): String = clean(raw).title

    /** The country or language tag in front of a name ("US" for "US: ESPN HD"), if there is one. */
    fun prefixTag(raw: String): String? {
        val m = PREFIX.find(raw.trim()) ?: return null
        val tag = m.groupValues[1].uppercase()
        return tag.takeIf { m.range.first == 0 && it in TAGS && it != "4K" && it != "HD" && it != "FHD" && it != "UHD" && it != "SD" }
    }

    private val MARKS = Regex("\\p{Mn}+")
    private val NON_ALNUM = Regex("[^a-z0-9]+")

    private fun fold(s: String): String = MARKS.replace(Normalizer.normalize(s.lowercase(), Normalizer.Form.NFKD), "").replace("&", " and ")

    /** "The Dark Knight!" and "the-dark-knight" both give "thedarkknight". */
    fun norm(s: String): String {
        val out = StringBuilder(s.length + 4)
        for (c in s) when {
            c in 'a'..'z' || c in '0'..'9' -> out.append(c)
            c in 'A'..'Z' -> out.append(c + 32)
            c == '&' -> out.append("and")
            // Accents and other alphabets take the slower, thorough way.
            c.code > 127 -> return NON_ALNUM.replace(fold(s), "")
        }
        return out.toString()
    }

    fun titleKey(title: String, year: Int) = "${norm(title)}|$year"

    // ---- copies of the same movie ----

    private fun qRank(q: Quality?) = when (q) { Quality.UHD -> 3; Quality.HD -> 2; Quality.SD -> 0; null -> 1 }

    /** Higher is better. The TV plays every format, so: English first, then the sharpest picture. */
    fun copyScore(m: Movie): Int {
        val c = clean(m.name)
        return (if (c.lang == null || c.lang == "EN") 10 else 0) + qRank(c.quality)
    }

    fun movieKey(m: Movie): String = m.key ?: run {
        val c = clean(m.name)
        titleKey(c.title, if (c.year > 0) c.year else m.year).also { m.key = it }
    }

    private var indexedList: List<Movie>? = null
    private var indexed: Map<String, List<Movie>> = emptyMap()

    // Kept for the library list it was built from (compared by identity: hashing 50,000 movies each time would be slow).
    @Synchronized
    private fun index(all: List<Movie>): Map<String, List<Movie>> {
        if (indexedList !== all) {
            indexed = all.groupBy { movieKey(it) }
            indexedList = all
        }
        return indexed
    }

    /** Every copy of this movie in the library, best first. */
    fun copiesOf(all: List<Movie>, m: Movie): List<Movie> =
        (index(all)[movieKey(m)] ?: listOf(m)).sortedByDescending { copyScore(it) }

    /** One card per movie: keeps the best copy, in the place of the first one. */
    fun oneEach(list: List<Movie>): List<Movie> {
        val best = HashMap<String, Movie>()
        for (m in list) {
            val k = movieKey(m)
            val cur = best[k]
            if (cur == null || copyScore(m) > copyScore(cur)) best[k] = m
        }
        if (best.size == list.size) return list
        val seen = HashSet<String>()
        val out = ArrayList<Movie>(best.size)
        for (m in list) {
            val k = movieKey(m)
            if (seen.add(k)) out.add(best[k]!!)
        }
        return out
    }

    fun badge(name: String): String? = when (clean(name).quality) { Quality.UHD -> "4K"; else -> null }

    /** Short, for a button: "4K", "FR · HD", or the file type when nothing else differs. */
    fun versionShort(m: Movie): String {
        val c = clean(m.name)
        val parts = listOfNotNull(
            c.lang?.takeIf { it != "EN" },
            when (c.quality) { Quality.UHD -> "4K"; Quality.HD -> "HD"; Quality.SD -> "SD"; null -> null },
            if (c.hdr) "HDR" else null
        )
        return parts.joinToString(" · ").ifEmpty { m.ext.uppercase().ifEmpty { "Version" } }
    }

    fun versionLabel(m: Movie): String {
        val c = clean(m.name)
        return listOfNotNull(
            c.lang?.takeIf { it != "EN" },
            when (c.quality) { Quality.UHD -> "4K"; Quality.HD -> "HD"; Quality.SD -> "SD"; null -> null },
            if (c.hdr) "HDR" else null,
            m.ext.uppercase()
        ).joinToString(" · ")
    }

    // ---- forgiving search ----

    /** Edit distance, with swapped letters counted as one; gives up past [max]. */
    fun distance(a: String, b: String, max: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > max) return max + 1
        val n = b.length
        var prev2 = IntArray(n + 1)
        var prev = IntArray(n + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(n + 1)
            cur[0] = i
            var best = i
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var v = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) v = minOf(v, prev2[j - 2] + 1)
                cur[j] = v
                if (v < best) best = v
            }
            if (best > max) return max + 1
            prev2 = prev
            prev = cur
        }
        return prev[n]
    }

    class Prepared(val full: String, val words: List<String>)

    fun prepare(name: String): Prepared {
        // The year stays searchable ("wonder woman 1984" finds "Wonder Woman 1984 (2020)").
        val c = clean(name)
        val words = fold(c.title).split(NON_ALNUM).filter { it.isNotEmpty() }
        // The year is a word too, but not part of the whole name, so an exact title still scores as exact.
        return Prepared(words.joinToString(""), if (c.year > 0) words + c.year.toString() else words)
    }

    class Query(val full: String, val words: List<String>, val digits: Boolean, val text: String)

    fun query(text: String): Query {
        val words = fold(text).split(NON_ALNUM).filter { it.isNotEmpty() }
        return Query(words.joinToString(""), words, text.trim().isNotEmpty() && text.trim().all { it.isDigit() }, text.trim())
    }

    /** 0 when it doesn't match. Exact beats starts-with beats contains beats a near miss. */
    fun score(q: Query, p: Prepared, allowTypos: Boolean): Double {
        if (q.full.isEmpty()) return 0.0
        if (p.full == q.full) return 100.0
        if (p.full.startsWith(q.full)) return 80.0 + minOf(10.0, q.full.length.toDouble() / p.full.length * 10)
        if (q.words.all { w -> p.words.any { it.startsWith(w) } }) return 70.0
        if (p.full.contains(q.full)) return 60.0
        if (!allowTypos || q.full.length < 4) return 0.0
        val max = if (q.full.length >= 8) 2 else 1
        if (distance(q.full, p.full, max) <= max) return 50.0
        for (i in p.words.indices) {
            if (i > 3) break
            val rest = p.words.subList(i, p.words.size).joinToString("")
            if (distance(q.full, rest.take(q.full.length), max) <= max) return if (i == 0) 45.0 else 40.0
        }
        return 0.0
    }

    private val prepped = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Any, Prepared>())

    fun prepOf(obj: Any, name: String): Prepared = prepped[obj] ?: prepare(name).also { prepped[obj] = it }
}
