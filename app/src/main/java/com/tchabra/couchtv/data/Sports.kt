package com.tchabra.couchtv.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

data class League(val id: String, val name: String, val short: String, val path: String, val query: String = "")

data class TeamSide(
    val id: String,
    val name: String,
    val short: String,
    val abbr: String,
    val location: String,
    val nickname: String,
    val logo: String?,
    val score: String,
    val rank: Int?
)

data class Game(
    val league: League,
    val id: String,
    val title: String,
    /** Start time, epoch seconds. */
    val start: Long,
    /** "pre", "in" or "post". */
    val state: String,
    /** "Q3 5:12", "Final", "8:15 PM EST"... */
    val detail: String,
    val away: TeamSide,
    val home: TeamSide,
    val networks: List<String>
) {
    val key: String get() = "${league.id}:$id"
    val isLive: Boolean get() = state == "in"
    val isFinal: Boolean get() = state == "post"
    fun teamKey(t: TeamSide): String = "${league.id}:${t.id}"
    fun hasTeam(keys: Set<String>): Boolean = teamKey(away) in keys || teamKey(home) in keys
}

/** A channel that should be showing a game, best guess first. */
data class GameChannel(val channel: LiveChannel, val score: Int, val confirmed: Boolean)

/**
 * Live scores from ESPN's public scoreboard feed, and the channels in the user's list that
 * are most likely showing each game (by channel name, broadcast network and the TV guide).
 */
object Sports {
    val LEAGUES = listOf(
        League("nfl", "NFL", "NFL", "football/nfl"),
        League("cfb", "College Football", "NCAAF", "football/college-football", "groups=80&limit=200"),
        League("nba", "NBA", "NBA", "basketball/nba"),
        League("cbb", "College Basketball", "NCAAM", "basketball/mens-college-basketball", "groups=50&limit=200"),
        League("nhl", "NHL", "NHL", "hockey/nhl"),
        League("mlb", "MLB", "MLB", "baseball/mlb"),
        League("wnba", "WNBA", "WNBA", "basketball/wnba"),
        League("mls", "MLS", "MLS", "soccer/usa.1"),
        League("epl", "Premier League", "EPL", "soccer/eng.1")
    )

    fun league(id: String): League? = LEAGUES.firstOrNull { it.id == id }

    private class Board(val at: Long, val games: List<Game>)

    private val boards = HashMap<String, Board>()
    private val locks = HashMap<String, Mutex>()

    private fun lockFor(id: String): Mutex = synchronized(locks) { locks.getOrPut(id) { Mutex() } }

    fun cachedGames(): List<Game> = synchronized(boards) { boards.values.flatMap { it.games } }

    fun cachedGame(key: String): Game? = cachedGames().firstOrNull { it.key == key }

    /** One league's games today. Refreshed every 45 seconds while games are live, else every 5 minutes. */
    suspend fun scoreboard(league: League, force: Boolean = false): List<Game> = lockFor(league.id).withLock {
        val now = System.currentTimeMillis()
        val cached = synchronized(boards) { boards[league.id] }
        if (cached != null && !force) {
            val ttl = if (cached.games.any { it.isLive }) 45_000L else 5 * 60_000L
            if (now - cached.at < ttl) return@withLock cached.games
        }
        val games = try {
            withContext(Dispatchers.IO) { fetch(league) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (cached != null) return@withLock cached.games
            throw e
        }
        synchronized(boards) { boards[league.id] = Board(now, games) }
        games
    }

    /** Today's games across several leagues; a league that fails to load is skipped, unless they all do. */
    suspend fun games(leagueIds: Collection<String>, force: Boolean = false): List<Game> = coroutineScope {
        val boards = leagueIds.mapNotNull { league(it) }.distinct().map { l ->
            async {
                try {
                    scoreboard(l, force)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
            }
        }.awaitAll()
        if (boards.isNotEmpty() && boards.all { it == null }) throw java.io.IOException("Couldn't get scores.")
        boards.filterNotNull().flatten()
    }

    /** Live games first, then by start time, with followed teams ahead of the rest. */
    fun order(games: List<Game>): List<Game> {
        val mine = Prefs.myTeams().map { it.first }.toSet()
        return games.sortedWith(
            compareBy<Game> { if (it.isLive) 0 else if (it.isFinal) 2 else 1 }
                .thenBy { if (it.hasTeam(mine)) 0 else 1 }
                .thenBy { if (it.isFinal) -it.start else it.start }
        )
    }

    /** A live game that's tight late on. */
    fun isClose(g: Game): Boolean {
        if (!g.isLive) return false
        val a = g.away.score.toIntOrNull() ?: return false
        val h = g.home.score.toIntOrNull() ?: return false
        val diff = kotlin.math.abs(a - h)
        val d = g.detail.uppercase()
        return when (g.league.path.substringBefore('/')) {
            "football" -> diff <= 8 && (d.contains("4TH") || d.contains("OT"))
            "basketball" -> diff <= 6 && Regex("4TH|Q4|OT|2ND HALF|H2").containsMatchIn(d) && !d.contains("Q2")
            "hockey" -> diff <= 1 && Regex("3RD|OT|SO").containsMatchIn(d)
            "baseball" -> diff <= 2 && Regex("7TH|8TH|9TH|1\\dTH").containsMatchIn(d)
            "soccer" -> diff <= 1 && Regex("[789]\\d'|2ND HALF|ET").containsMatchIn(d)
            else -> false
        }
    }

    /** What belongs in Home's "Games on now": live, or starting within the next 90 minutes (or any game of a followed team today). */
    fun onNow(games: List<Game>): List<Game> {
        val now = System.currentTimeMillis() / 1000
        val mine = Prefs.myTeams().map { it.first }.toSet()
        return order(games.filter { g ->
            g.isLive || (!g.isFinal && g.start - now < 90 * 60) || (!g.isFinal && g.hasTeam(mine))
        })
    }

    // ---- ESPN feed ----

    private fun fetch(league: League): List<Game> {
        val url = buildString {
            append("https://site.api.espn.com/apis/site/v2/sports/")
            append(league.path)
            append("/scoreboard")
            if (league.query.isNotEmpty()) append("?").append(league.query)
        }
        val req = Request.Builder().url(url).header("Accept", "application/json").build()
        val body = Xtream.http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw java.io.IOException("Scores error ${resp.code}")
            resp.body?.string().orEmpty()
        }
        val root = JSONObject(body)
        val events = root.optJSONArray("events")
            ?: root.optJSONArray("leagues")?.optJSONObject(0)?.optJSONArray("events")
            ?: JSONArray()
        val out = ArrayList<Game>()
        for (i in 0 until events.length()) {
            parseEvent(league, events.optJSONObject(i) ?: continue)?.let { out += it }
        }
        return out
    }

    private fun parseTime(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        for (pattern in listOf("yyyy-MM-dd'T'HH:mm'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")) {
            try {
                val f = SimpleDateFormat(pattern, Locale.US)
                f.timeZone = TimeZone.getTimeZone("UTC")
                return (f.parse(raw)?.time ?: continue) / 1000
            } catch (e: Exception) {
                // try the next pattern
            }
        }
        return 0L
    }

    private fun parseEvent(league: League, e: JSONObject): Game? {
        val comp = e.optJSONArray("competitions")?.optJSONObject(0) ?: return null
        val competitors = comp.optJSONArray("competitors") ?: return null
        var away: TeamSide? = null
        var home: TeamSide? = null
        for (i in 0 until competitors.length()) {
            val c = competitors.optJSONObject(i) ?: continue
            val t = c.optJSONObject("team") ?: continue
            val logo = t.optString("logo").ifBlank {
                t.optJSONArray("logos")?.optJSONObject(0)?.optString("href").orEmpty()
            }.ifBlank { null }
            val rank = c.optJSONObject("curatedRank")?.optInt("current", 99)?.takeIf { it in 1..25 }
            val side = TeamSide(
                id = t.optString("id"),
                name = t.optString("displayName"),
                short = t.optString("shortDisplayName").ifBlank { t.optString("displayName") },
                abbr = t.optString("abbreviation"),
                location = t.optString("location"),
                nickname = t.optString("name"),
                logo = logo,
                score = c.optString("score"),
                rank = rank
            )
            if (c.optString("homeAway") == "home") home = side else away = side
        }
        if (away == null || home == null) return null
        val status = (e.optJSONObject("status") ?: comp.optJSONObject("status"))?.optJSONObject("type")
        val networks = LinkedHashSet<String>()
        comp.optJSONArray("broadcasts")?.let { arr ->
            for (i in 0 until arr.length()) {
                val names = arr.optJSONObject(i)?.optJSONArray("names") ?: continue
                for (j in 0 until names.length()) names.optString(j).takeIf { it.isNotBlank() }?.let { networks += it }
            }
        }
        comp.optJSONArray("geoBroadcasts")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.optJSONObject("media")?.optString("shortName")?.takeIf { it.isNotBlank() }?.let { networks += it }
            }
        }
        return Game(
            league = league,
            id = e.optString("id"),
            title = e.optString("name"),
            start = parseTime(e.optString("date")),
            state = status?.optString("state").orEmpty().ifBlank { "pre" },
            detail = status?.optString("shortDetail").orEmpty(),
            away = away,
            home = home,
            networks = networks.toList()
        )
    }

    // ---- finding the channel ----

    private val NOISE = setOf("US", "USA", "UK", "CA", "HD", "FHD", "UHD", "4K", "SD", "HEVC", "H265", "RAW", "VIP", "BACKUP", "ALT")

    /** Words that, right after a network's name, mean it's a different channel ("FOX NEWS", "ESPN DEPORTES"). */
    private val STOP_NEXT = setOf(
        "NEWS", "BUSINESS", "DEPORTES", "SPORTS", "SOCCER", "LIFE", "NOW", "KIDS", "FAMILY", "MOVIES", "CRIME",
        "WEATHER", "ACTION", "COMEDY", "LATINO", "XTRA", "CLASSIC", "PLUS", "U", "MUNDO", "CINEMA", "CLASSICS", "COLLEGE"
    )

    /** Over-the-air networks: local channels add a number and city ("CBS 2 CHICAGO"). */
    private val BROADCAST = setOf("CBS", "NBC", "ABC", "FOX", "CW")

    /** Streaming services that providers carry as numbered event channels ("ESPN PLUS 07"). */
    private val EVENT = setOf("ESPN PLUS", "PEACOCK", "PRIME VIDEO", "NETFLIX", "PARAMOUNT PLUS", "APPLE TV", "DAZN", "FUBO")

    private val ALIASES: Map<String, List<String>> = mapOf(
        "ESPN2" to listOf("ESPN2", "ESPN 2"),
        "ESPNU" to listOf("ESPNU", "ESPN U"),
        "FS1" to listOf("FS1", "FOX SPORTS 1"),
        "FS2" to listOf("FS2", "FOX SPORTS 2"),
        "NFL NET" to listOf("NFL NETWORK", "NFL NET"),
        "NFL NETWORK" to listOf("NFL NETWORK", "NFL NET"),
        "CBSSN" to listOf("CBS SPORTS NETWORK", "CBSSN", "CBS SPORTS"),
        "BTN" to listOf("BIG TEN NETWORK", "BIG TEN", "BTN"),
        "SECN" to listOf("SEC NETWORK", "SECN"),
        "ACCN" to listOf("ACC NETWORK", "ACCN"),
        "NBA TV" to listOf("NBA TV", "NBATV"),
        "NHL NET" to listOf("NHL NETWORK"),
        "MLB NET" to listOf("MLB NETWORK"),
        "TRUTV" to listOf("TRUTV", "TRU TV"),
        "USA NET" to listOf("USA NETWORK"),
        "ESPN PLUS" to listOf("ESPN PLUS"),
        "PRIME VIDEO" to listOf("PRIME VIDEO", "AMAZON PRIME", "PRIME"),
        "PARAMOUNT PLUS" to listOf("PARAMOUNT PLUS"),
        "PEACOCK" to listOf("PEACOCK")
    )

    fun tokens(text: String): List<String> =
        text.uppercase(Locale.US)
            .replace("+", " PLUS ")
            .replace(NOT_WORD, " ")
            .trim()
            .split(' ')
            .filter { it.isNotEmpty() && it !in NOISE }

    private val NOT_WORD = Regex("[^A-Z0-9]+")
    private val SD_WORD = Regex("\\bSD\\b")

    private fun normalizeNetwork(n: String): String = tokens(n).joinToString(" ")

    private class Indexed(val channel: LiveChannel, val words: List<String>, val raw: String)

    private var indexOf: Section<LiveChannel>? = null
    private var indexVersion = -1
    private var index: List<Indexed> = emptyList()

    private fun index(s: Section<LiveChannel>): List<Indexed> = synchronized(this) {
        if (indexOf !== s || indexVersion != Prefs.arrangeVersion) {
            index = s.items.filter { Arrange.isChannelShown(it) }.map { Indexed(it, tokens(it.name), it.name.uppercase(Locale.US)) }
            indexOf = s
            indexVersion = Prefs.arrangeVersion
        }
        index
    }

    /** Where [seq] sits inside [words], or -1. */
    private fun find(words: List<String>, seq: List<String>): Int {
        if (seq.isEmpty() || seq.size > words.size) return -1
        for (i in 0..words.size - seq.size) {
            var ok = true
            for (j in seq.indices) if (words[i + j] != seq[j]) {
                ok = false
                break
            }
            if (ok) return i
        }
        return -1
    }

    private fun teamWords(g: Game, t: TeamSide): List<List<String>> {
        val college = g.league.id == "cfb" || g.league.id == "cbb"
        val out = ArrayList<List<String>>()
        if (college) {
            tokens(t.location).takeIf { it.isNotEmpty() }?.let { out += it }
            tokens(t.short).takeIf { it.isNotEmpty() }?.let { out += it }
        } else {
            tokens(t.nickname).takeIf { it.isNotEmpty() }?.let { out += it }
        }
        return out.distinct()
    }

    private fun mentionsTeam(words: List<String>, options: List<List<String>>): Boolean = options.any { find(words, it) >= 0 }

    /** True if a guide or channel title is about this game. */
    fun mentions(g: Game, text: String): Boolean {
        val w = tokens(text)
        val a = mentionsTeam(w, teamWords(g, g.away))
        val h = mentionsTeam(w, teamWords(g, g.home))
        if (a && h) return true
        return (a || h) && w.any { it == "VS" || it == "AT" || it == "V" }
    }

    /** Channels likely showing [g], best first. Uses only guide data already downloaded. */
    fun channelsFor(g: Game, s: Section<LiveChannel>): List<GameChannel> {
        val idx = index(s)
        val city = tokens(Prefs.localCity)
        val awayW = teamWords(g, g.away)
        val homeW = teamWords(g, g.home)
        val scored = HashMap<Int, GameChannel>()

        fun add(c: LiveChannel, score: Int, confirmed: Boolean) {
            val prev = scored[c.id]
            if (prev == null || prev.score < score) scored[c.id] = GameChannel(c, score, confirmed || prev?.confirmed == true)
        }

        // 1. Event channels named after the game ("NFL 05: Panthers vs Steelers").
        for (ix in idx) {
            if (mentionsTeam(ix.words, awayW) && mentionsTeam(ix.words, homeW)) add(ix.channel, 100, true)
        }

        // 2. The networks carrying it.
        val nets = g.networks.map { normalizeNetwork(it) }.filter { it.isNotEmpty() }.distinct()
        for (net in nets) {
            val forms = (ALIASES[net] ?: listOf(net)).map { tokens(it) }.filter { it.isNotEmpty() }
            val broadcast = net in BROADCAST
            val event = net in EVENT
            for (ix in idx) {
                var hit = false
                for (form in forms) {
                    val at = find(ix.words, form)
                    if (at < 0) continue
                    val next = ix.words.getOrNull(at + form.size)
                    if (next != null && next in STOP_NEXT) continue
                    if (next != null && next.all { it.isDigit() } && !broadcast && !event) continue
                    hit = true
                    break
                }
                if (!hit) continue
                var score = 40
                if (city.isNotEmpty() && find(ix.words, city) >= 0) score += 25
                if ("EAST" in ix.words) score += 4
                if (ix.words.any { it == "WEST" || it == "PACIFIC" || it == "MOUNTAIN" }) score -= 6
                if (ix.raw.contains("FHD") || ix.raw.contains(" HD") || ix.raw.endsWith("HD")) score += 3
                if (SD_WORD.containsMatchIn(ix.raw)) score -= 3
                if (ix.raw.startsWith("US") || ix.raw.contains("USA")) score += 2
                // Numbered event channels are only a guess unless the guide says so.
                if (event) score -= 25
                // Confirm with the guide when it's already downloaded.
                val list = Guide.cached(ix.channel.id)
                val now = Guide.current(list ?: emptyList())
                val confirmed = now != null && mentions(g, now.title + " " + now.description)
                if (confirmed) score += 50
                if (event && !confirmed) continue
                add(ix.channel, score, confirmed)
            }
        }
        return scored.values.sortedByDescending { it.score }.take(8)
    }

    // The game a channel is showing, for the score in the player.
    private val channelGame = HashMap<Int, String>()

    fun remember(g: Game, channels: List<GameChannel>) {
        synchronized(channelGame) {
            channels.take(3).forEach { channelGame[it.channel.id] = g.key }
        }
    }

    fun gameOnChannel(streamId: Int): Game? {
        val key = synchronized(channelGame) { channelGame[streamId] } ?: return null
        return cachedGame(key)
    }

    private val noGameAt = HashMap<Int, Long>()

    /** Works out which live game (if any) this channel is showing, from cached scores only. */
    fun findGameFor(c: LiveChannel, s: Section<LiveChannel>, alive: () -> Boolean = { true }): Game? {
        gameOnChannel(c.id)?.let { if (it.isLive) return it }
        val now = System.currentTimeMillis()
        synchronized(noGameAt) { noGameAt[c.id] }?.let { if (now - it < 60_000) return null }
        for (g in cachedGames().filter { it.isLive }) {
            if (!alive()) return null
            val matches = channelsFor(g, s)
            remember(g, matches)
            if (matches.take(3).any { it.channel.id == c.id }) return g
        }
        synchronized(noGameAt) { noGameAt[c.id] = now }
        return null
    }

    /** "CAR 14 · PIT 17" with ranks for college, in away-home order. */
    fun scoreLine(g: Game): String {
        fun side(t: TeamSide) = listOfNotNull(t.rank?.let { "#$it" }, t.abbr.ifBlank { t.short }, t.score.takeIf { g.state != "pre" })
            .joinToString(" ")
        return "${side(g.away)}  ·  ${side(g.home)}"
    }
}
