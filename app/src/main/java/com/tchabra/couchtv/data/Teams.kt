package com.tchabra.couchtv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Every team in a league (to follow any of them), and each followed team's last and next game, from ESPN. */
object Teams {
    data class Team(val key: String, val league: League, val id: String, val name: String, val short: String, val abbr: String, val logo: String?, val color: String?)
    data class Fixture(val start: Long, val opponent: String, val home: Boolean, val networks: List<String>, val done: Boolean, val result: String?)
    data class Status(val team: Team, val live: Game?, val next: Fixture?, val last: Fixture?)

    private lateinit var dir: File
    fun init(cacheDir: File) {
        dir = File(cacheDir, "teams").apply { mkdirs() }
    }

    private suspend fun cachedText(name: String, keepMs: Long, url: String): String? = withContext(Dispatchers.IO) {
        val f = File(dir, "$name.json")
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < keepMs) return@withContext f.readText()
        try {
            Xtream.http.newCall(Request.Builder().url(url).build()).execute().use { res ->
                if (!res.isSuccessful) return@use if (f.exists()) f.readText() else null
                res.body?.string()?.also { f.writeText(it) }
            }
        } catch (e: Exception) {
            if (f.exists()) f.readText() else null
        }
    }

    private val demoTeams = mapOf(
        "nfl" to listOf(listOf("1", "Chicago Bears", "Bears", "CHI"), listOf("2", "Green Bay Packers", "Packers", "GB"), listOf("3", "Carolina Panthers", "Panthers", "CAR"), listOf("4", "Pittsburgh Steelers", "Steelers", "PIT")),
        "nba" to listOf(listOf("7", "Chicago Bulls", "Bulls", "CHI"), listOf("8", "Boston Celtics", "Celtics", "BOS")),
        "cfb" to listOf(listOf("194", "Ohio State Buckeyes", "Ohio State", "OSU"), listOf("130", "Michigan Wolverines", "Michigan", "MICH"))
    )

    private fun isDemo() = Prefs.account?.server == "demo"

    suspend fun leagueTeams(l: League): List<Team> {
        if (isDemo()) return demoTeams[l.id].orEmpty().map { Team("${l.id}:${it[0]}", l, it[0], it[1], it[2], it[3], null, null) }
        val q = when (l.id) { "cfb" -> "?groups=80&limit=300"; "cbb" -> "?groups=50&limit=400"; else -> "?limit=200" }
        val text = cachedText("teams_${l.id}", 7 * 86_400_000L, "https://site.api.espn.com/apis/site/v2/sports/${l.path}/teams$q") ?: return emptyList()
        return try {
            val arr = JSONObject(text).optJSONArray("sports")?.optJSONObject(0)?.optJSONArray("leagues")?.optJSONObject(0)?.optJSONArray("teams") ?: JSONArray()
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optJSONObject("team") }.map { t ->
                val id = t.optString("id")
                Team("${l.id}:$id", l, id, t.optString("displayName"), t.optString("shortDisplayName").ifBlank { t.optString("displayName") },
                    t.optString("abbreviation"), t.optJSONArray("logos")?.optJSONObject(0)?.optString("href")?.ifBlank { null },
                    t.optString("color").ifBlank { null }?.let { "#$it" })
            }.sortedBy { it.name }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Followed teams with names and logos, in the order they were followed. */
    suspend fun followed(): List<Team> {
        val mine = Prefs.myTeams()
        val byLeague = mine.groupBy { it.first.substringBefore(':') }
        val found = HashMap<String, Team>()
        for ((lid, list) in byLeague) {
            val l = Sports.league(lid) ?: continue
            val teams = leagueTeams(l)
            for ((key, name) in list) {
                val clean = name.replace(Regex("\\s*\\([^)]*\\)$"), "")
                found[key] = teams.firstOrNull { it.key == key } ?: Team(key, l, key.substringAfter(':'), clean, clean, "", null, null)
            }
        }
        return mine.mapNotNull { found[it.first] }
    }

    private fun fixture(e: JSONObject, teamId: String): Fixture? {
        val c = e.optJSONArray("competitions")?.optJSONObject(0) ?: return null
        val comps = c.optJSONArray("competitors") ?: return null
        val list = (0 until comps.length()).mapNotNull { comps.optJSONObject(it) }
        fun idOf(o: JSONObject) = o.optString("id").ifBlank { o.optJSONObject("team")?.optString("id").orEmpty() }
        val me = list.firstOrNull { idOf(it) == teamId } ?: return null
        val them = list.firstOrNull { idOf(it) != teamId } ?: return null
        fun score(o: JSONObject): Int? = o.optJSONObject("score")?.let { s -> s.optString("displayValue").toIntOrNull() ?: s.optDouble("value").takeIf { !it.isNaN() }?.toInt() } ?: o.optString("score").toIntOrNull()
        val done = c.optJSONObject("status")?.optJSONObject("type")?.optBoolean("completed") == true
        val a = score(me)
        val b = score(them)
        val nets = LinkedHashSet<String>()
        c.optJSONArray("broadcasts")?.let { arr ->
            for (i in 0 until arr.length()) {
                val x = arr.optJSONObject(i) ?: continue
                x.optJSONObject("media")?.optString("shortName")?.takeIf { it.isNotBlank() }?.let { nets.add(it) }
                x.optJSONArray("names")?.let { n -> for (j in 0 until n.length()) n.optString(j).takeIf { it.isNotBlank() }?.let { nets.add(it) } }
            }
        }
        val start = try {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm'Z'", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(e.optString("date"))?.time?.div(1000) ?: 0L
        } catch (x: Exception) {
            try { SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(e.optString("date"))?.time?.div(1000) ?: 0L } catch (y: Exception) { 0L }
        }
        val opp = them.optJSONObject("team")
        return Fixture(start, opp?.optString("shortDisplayName")?.ifBlank { opp.optString("displayName") }.orEmpty(), me.optString("homeAway") == "home", nets.toList(), done,
            if (done && a != null && b != null) "${if (a > b) "W" else if (a < b) "L" else "T"} $a–$b" else null)
    }

    suspend fun status(team: Team): Status {
        val live = Sports.cachedGames().firstOrNull { g -> g.league.id == team.league.id && (g.teamKey(g.away) == team.key || g.teamKey(g.home) == team.key) && !g.isFinal }
        val now = System.currentTimeMillis() / 1000
        if (isDemo()) return Status(team, live, if (live == null) Fixture(now + 2 * 86400, "Penn State", false, listOf("FOX"), false, null) else null, Fixture(now - 5 * 86400, "Milwaukee", true, emptyList(), true, "W 112–104"))
        val text = cachedText("sched_${team.key.replace(':', '_')}", 30 * 60_000L, "https://site.api.espn.com/apis/site/v2/sports/${team.league.path}/teams/${team.id}/schedule")
        val all = try {
            val arr = text?.let { JSONObject(it).optJSONArray("events") } ?: JSONArray()
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { e -> fixture(e, team.id) } }
        } catch (e: Exception) {
            emptyList()
        }
        return Status(team, live, all.filter { !it.done && it.start > now - 4 * 3600 }.minByOrNull { it.start }, all.filter { it.done }.maxByOrNull { it.start })
    }

    fun whenText(start: Long): String {
        val d = Date(start * 1000)
        val time = SimpleDateFormat("h:mm a", Locale.US).format(d)
        val cal = Calendar.getInstance()
        val today = cal.get(Calendar.DAY_OF_YEAR) to cal.get(Calendar.YEAR)
        cal.time = d
        val day = cal.get(Calendar.DAY_OF_YEAR) to cal.get(Calendar.YEAR)
        val tomorrow = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1) }.let { it.get(Calendar.DAY_OF_YEAR) to it.get(Calendar.YEAR) }
        return when (day) {
            today -> "Today $time"
            tomorrow -> "Tomorrow $time"
            else -> SimpleDateFormat("EEE MMM d", Locale.US).format(d) + " $time"
        }
    }
}
