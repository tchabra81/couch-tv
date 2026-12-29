// One search across channels, games, movies and shows: forgiving about spaces, punctuation, the
// provider's "US:" style prefixes and small typos ("heatwave", "spiderman", "glass onoin").
import type { Game } from "./sports"
import type { LiveChannel, Movie, Show } from "./types"
import { oneEach, prepOf, prepare, query, score, clean } from "./titles"

export type Hit =
  | { kind: "game"; game: Game; score: number }
  | { kind: "channel"; channel: LiveChannel; score: number }
  | { kind: "movie"; movie: Movie; score: number }
  | { kind: "show"; show: Show; score: number }

export interface Results { top: Hit | null; games: Game[]; channels: LiveChannel[]; movies: Movie[]; shows: Show[]; corrected: string | null }

const EMPTY: Results = { top: null, games: [], channels: [], movies: [], shows: [], corrected: null }

function ranked<T extends object>(items: T[], name: (t: T) => string, q: ReturnType<typeof query>, typos: boolean, limit: number): { it: T; s: number }[] {
  const out: { it: T; s: number }[] = []
  for (const it of items) {
    const s = score(q, prepOf(it, name(it)), typos)
    if (s > 0) out.push({ it, s })
  }
  return out.sort((a, b) => b.s - a.s).slice(0, limit)
}

function gameScore(q: ReturnType<typeof query>, g: Game, typos: boolean): number {
  let best = 0
  for (const t of [g.away, g.home]) {
    for (const n of [t.name, t.short, t.location, t.nickname, t.abbr]) {
      if (!n) continue
      const s = score(q, prepare(n), typos && n.length > 4)
      if (s > best) best = s
    }
  }
  return best
}

export function runSearch(text: string, src: { channels: LiveChannel[]; movies: Movie[]; shows: Show[]; games: Game[] }): Results {
  const q = query(text)
  if (!q.full) return EMPTY
  const pass = (typos: boolean) => {
    const channels = q.digits
      ? src.channels.filter((c) => String(c.num) === text.trim()).map((it) => ({ it, s: 100 })).concat(ranked(src.channels, (c) => c.name, q, false, 40))
      : ranked(src.channels, (c) => c.name, q, typos, 40)
    const movies = ranked(src.movies, (m) => m.name, q, typos, 120)
    const shows = ranked(src.shows, (s) => s.name, q, typos, 60)
    const games = src.games.map((g) => ({ it: g, s: gameScore(q, g, typos) })).filter((x) => x.s >= 60).sort((a, b) => b.s - a.s || (a.it.state === "in" ? -1 : 1))
    return { channels, movies, shows, games }
  }
  let r = pass(false)
  let typo = false
  if (r.channels.length + r.movies.length + r.shows.length + r.games.length < 4 && q.full.length >= 4) {
    r = pass(true)
    typo = true
  }
  const seen = new Set<number>()
  const channels = r.channels.filter((x) => !seen.has(x.it.id) && seen.add(x.it.id))
  const movieHits = new Map(r.movies.map((x) => [x.it, x.s]))
  const movies = oneEach(r.movies.map((x) => x.it)).slice(0, 60)

  const candidates: Hit[] = []
  if (r.games[0]) candidates.push({ kind: "game", game: r.games[0].it, score: r.games[0].s + (r.games[0].it.state === "in" ? 6 : 2) })
  if (channels[0]) candidates.push({ kind: "channel", channel: channels[0].it, score: channels[0].s + (q.digits ? 10 : 0) })
  if (movies[0]) candidates.push({ kind: "movie", movie: movies[0], score: movieHits.get(movies[0]) ?? 0 })
  if (r.shows[0]) candidates.push({ kind: "show", show: r.shows[0].it, score: r.shows[0].s })
  const top = candidates.sort((a, b) => b.score - a.score)[0] ?? null
  const topName = !top ? null : top.kind === "game" ? null : top.kind === "channel" ? top.channel.name : top.kind === "movie" ? top.movie.name : top.show.name
  return {
    top: top && top.score >= 60 ? top : top && typo ? top : null,
    games: r.games.map((x) => x.it).slice(0, 8),
    channels: channels.map((x) => x.it),
    movies,
    shows: r.shows.map((x) => x.it),
    corrected: typo && topName && top!.score <= 50 ? clean(topName).title : null,
  }
}
