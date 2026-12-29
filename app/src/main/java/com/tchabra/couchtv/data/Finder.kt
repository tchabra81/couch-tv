package com.tchabra.couchtv.data

/**
 * One search across channels, games, movies and shows: forgiving about spaces, punctuation, the
 * provider's "US:" style prefixes and small typos. Same rules as the iPhone and computer app.
 */
object Finder {
    sealed class Hit(val score: Double) {
        class GameHit(val game: Game, s: Double) : Hit(s)
        class ChannelHit(val channel: LiveChannel, s: Double) : Hit(s)
        class MovieHit(val movie: Movie, s: Double) : Hit(s)
        class ShowHit(val show: Show, s: Double) : Hit(s)
    }

    class Results(val top: Hit?, val games: List<Game>, val channels: List<LiveChannel>, val movies: List<Movie>, val shows: List<Show>, val corrected: String?) {
        val isEmpty get() = top == null && games.isEmpty() && channels.isEmpty() && movies.isEmpty() && shows.isEmpty()
    }

    val EMPTY = Results(null, emptyList(), emptyList(), emptyList(), emptyList(), null)

    /** Thrown when a newer search replaced this one, so the old one stops early. */
    class Stale : kotlinx.coroutines.CancellationException("replaced by a newer search")

    private var alive: () -> Boolean = { true }

    private fun <T : Any> ranked(items: List<T>, name: (T) -> String, q: Titles.Query, typos: Boolean, limit: Int): List<Pair<T, Double>> {
        val out = ArrayList<Pair<T, Double>>()
        for ((n, it) in items.withIndex()) {
            if (n % 2000 == 0 && !alive()) throw Stale()
            val s = Titles.score(q, Titles.prepOf(it, name(it)), typos)
            if (s > 0) out.add(it to s)
        }
        return out.sortedByDescending { it.second }.take(limit)
    }

    private fun gameScore(q: Titles.Query, g: Game, typos: Boolean): Double {
        var best = 0.0
        for (t in listOf(g.away, g.home)) for (n in listOf(t.name, t.short, t.location, t.nickname, t.abbr)) {
            if (n.isBlank()) continue
            val s = Titles.score(q, Titles.prepare(n), typos && n.length > 4)
            if (s > best) best = s
        }
        return best
    }

    @Synchronized
    fun run(text: String, channels: List<LiveChannel>, movies: List<Movie>, shows: List<Show>, games: List<Game>, alive: () -> Boolean = { true }): Results {
        this.alive = alive
        try {
            return runInner(text, channels, movies, shows, games)
        } finally {
            this.alive = { true }
        }
    }

    private fun runInner(text: String, channels: List<LiveChannel>, movies: List<Movie>, shows: List<Show>, games: List<Game>): Results {
        val q = Titles.query(text)
        if (q.full.isEmpty()) return EMPTY
        fun pass(typos: Boolean): List<List<Pair<Any, Double>>> {
            val ch = if (q.digits) channels.filter { it.num.toString() == q.text }.map { it to 100.0 } + ranked(channels, { it.name }, q, false, 40)
            else ranked(channels, { it.name }, q, typos, 40)
            val mv = ranked(movies, { it.name }, q, typos, 120)
            val sh = ranked(shows, { it.name }, q, typos, 60)
            val gm = games.map { it to gameScore(q, it, typos) }.filter { it.second >= 60 }.sortedWith(compareByDescending<Pair<Game, Double>> { it.second }.thenBy { if (it.first.isLive) 0 else 1 })
            return listOf(gm, ch, mv, sh)
        }
        var r = pass(false)
        var typo = false
        if (r.sumOf { it.size } < 4 && q.full.length >= 4) {
            r = pass(true)
            typo = true
        }
        @Suppress("UNCHECKED_CAST") val gm = r[0] as List<Pair<Game, Double>>
        @Suppress("UNCHECKED_CAST") val ch = (r[1] as List<Pair<LiveChannel, Double>>).distinctBy { it.first.id }
        @Suppress("UNCHECKED_CAST") val mvRaw = r[2] as List<Pair<Movie, Double>>
        @Suppress("UNCHECKED_CAST") val sh = r[3] as List<Pair<Show, Double>>
        val mvScore = mvRaw.associate { it.first.id to it.second }
        val mv = Titles.oneEach(mvRaw.map { it.first }).take(60)
        val cands = listOfNotNull(
            gm.firstOrNull()?.let { Hit.GameHit(it.first, it.second + if (it.second >= 100) (if (it.first.isLive) 6 else 2) else 0) },
            ch.firstOrNull()?.let { Hit.ChannelHit(it.first, it.second + if (q.digits) 10 else 0) },
            mv.firstOrNull()?.let { Hit.MovieHit(it, mvScore[it.id] ?: 0.0) },
            sh.firstOrNull()?.let { Hit.ShowHit(it.first, it.second) }
        )
        val top = cands.maxByOrNull { it.score }
        val topName = when (top) {
            is Hit.ChannelHit -> top.channel.name
            is Hit.MovieHit -> top.movie.name
            is Hit.ShowHit -> top.show.name
            else -> null
        }
        return Results(
            top = top?.takeIf { it.score >= 60 || typo },
            games = gm.map { it.first }.take(8),
            channels = ch.map { it.first },
            movies = mv,
            shows = sh.map { it.first },
            corrected = if (typo && topName != null && top!!.score <= 50) Titles.title(topName) else null
        )
    }
}
