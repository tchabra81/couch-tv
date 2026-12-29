// Live scores from ESPN's public scoreboard feed, and the channels most likely showing each game.
import { cachedGuide, current } from "./guide"
import * as S from "./store"
import { isChannelShown } from "./arrange"
import type { LiveChannel, Section } from "./types"

export interface League { id: string; name: string; short: string; path: string; query?: string }
export interface TeamSide { id: string; name: string; short: string; abbr: string; location: string; nickname: string; logo: string | null; score: string; rank: number | null }
export interface Game {
  league: League; id: string; title: string; start: number; state: "pre" | "in" | "post"; detail: string
  away: TeamSide; home: TeamSide; networks: string[]
}
export interface GameChannel { channel: LiveChannel; score: number; confirmed: boolean }

export const LEAGUES: League[] = [
  { id: "nfl", name: "NFL", short: "NFL", path: "football/nfl" },
  { id: "cfb", name: "College Football", short: "NCAAF", path: "football/college-football", query: "groups=80&limit=200" },
  { id: "nba", name: "NBA", short: "NBA", path: "basketball/nba" },
  { id: "cbb", name: "College Basketball", short: "NCAAM", path: "basketball/mens-college-basketball", query: "groups=50&limit=200" },
  { id: "nhl", name: "NHL", short: "NHL", path: "hockey/nhl" },
  { id: "mlb", name: "MLB", short: "MLB", path: "baseball/mlb" },
  { id: "wnba", name: "WNBA", short: "WNBA", path: "basketball/wnba" },
  { id: "mls", name: "MLS", short: "MLS", path: "soccer/usa.1" },
  { id: "epl", name: "Premier League", short: "EPL", path: "soccer/eng.1" },
]

export const gameKey = (g: Game) => `${g.league.id}:${g.id}`
export const teamKey = (g: Game, t: TeamSide) => `${g.league.id}:${t.id}`
export const hasTeam = (g: Game, keys: Set<string>) => keys.has(teamKey(g, g.away)) || keys.has(teamKey(g, g.home))

const boards = new Map<string, { at: number; games: Game[] }>()
const inflight = new Map<string, Promise<Game[]>>()

export const cachedGames = (): Game[] => [...boards.values()].flatMap((b) => b.games)

export async function scoreboard(l: League, force = false): Promise<Game[]> {
  const hit = boards.get(l.id)
  if (hit && !force) {
    const ttl = hit.games.some((g) => g.state === "in") ? 45_000 : 5 * 60_000
    if (Date.now() - hit.at < ttl) return hit.games
  }
  const f = inflight.get(l.id)
  if (f) return f
  const job = (async () => {
    try {
      const acc = S.account.get()
      if (acc && acc.server === "demo") {
        const games = demoGames(l)
        boards.set(l.id, { at: Date.now(), games })
        return games
      }
      const url = `https://site.api.espn.com/apis/site/v2/sports/${l.path}/scoreboard${l.query ? "?" + l.query : ""}`
      const res = await fetch(url, { headers: { Accept: "application/json" } })
      if (!res.ok) throw new Error(`Scores error ${res.status}`)
      const root = await res.json()
      const events = root.events ?? root.leagues?.[0]?.events ?? []
      const games = (events as unknown[]).map((e) => parseEvent(l, e as Record<string, any>)).filter(Boolean) as Game[]
      boards.set(l.id, { at: Date.now(), games })
      return games
    } catch (e) {
      if (hit) return hit.games
      throw e
    } finally {
      inflight.delete(l.id)
    }
  })()
  inflight.set(l.id, job)
  return job
}

export async function games(ids: Iterable<string>, force = false): Promise<Game[]> {
  const ls = [...new Set(ids)].map((id) => LEAGUES.find((l) => l.id === id)).filter(Boolean) as League[]
  const results = await Promise.all(ls.map((l) => scoreboard(l, force).catch(() => [] as Game[])))
  return results.flat()
}

export function order(list: Game[]): Game[] {
  const mine = new Set(S.myTeams().map((t) => t.key))
  const rank = (g: Game) => (g.state === "in" ? 0 : g.state === "post" ? 2 : 1)
  return [...list].sort((a, b) =>
    rank(a) - rank(b) || (hasTeam(a, mine) ? 0 : 1) - (hasTeam(b, mine) ? 0 : 1) || (a.state === "post" ? b.start - a.start : a.start - b.start))
}

/** A live game that's tight late on. */
export function isClose(g: Game): boolean {
  if (g.state !== "in") return false
  const a = Number(g.away.score), h = Number(g.home.score)
  if (!Number.isFinite(a) || !Number.isFinite(h)) return false
  const diff = Math.abs(a - h)
  const d = g.detail.toUpperCase()
  const sport = g.league.path.split("/")[0]
  if (sport === "football") return diff <= 8 && /4TH|OT/.test(d)
  if (sport === "basketball") return diff <= 6 && /4TH|Q4|2ND|OT|H2/.test(d) && !/2ND QUARTER|Q2/.test(d)
  if (sport === "hockey") return diff <= 1 && /3RD|OT|SO/.test(d)
  if (sport === "baseball") return diff <= 2 && /(7TH|8TH|9TH|1\dTH)/.test(d)
  if (sport === "soccer") return diff <= 1 && /(7\d|8\d|9\d)'|2ND HALF|ET/.test(d)
  return false
}

export function onNow(list: Game[]): Game[] {
  const now = Date.now() / 1000
  const mine = new Set(S.myTeams().map((t) => t.key))
  return order(list.filter((g) => g.state === "in" || (g.state === "pre" && (g.start - now < 90 * 60 || hasTeam(g, mine)))))
}

function parseEvent(league: League, e: Record<string, any>): Game | null {
  const comp = e.competitions?.[0]
  if (!comp) return null
  let away: TeamSide | null = null
  let home: TeamSide | null = null
  for (const c of comp.competitors ?? []) {
    const t = c.team ?? {}
    const rank = c.curatedRank?.current
    const side: TeamSide = {
      id: String(t.id ?? ""), name: t.displayName ?? "", short: t.shortDisplayName || t.displayName || "", abbr: t.abbreviation ?? "",
      location: t.location ?? "", nickname: t.name ?? "", logo: t.logo || t.logos?.[0]?.href || null, score: String(c.score ?? ""),
      rank: rank >= 1 && rank <= 25 ? rank : null,
    }
    if (c.homeAway === "home") home = side
    else away = side
  }
  if (!away || !home) return null
  const type = (e.status ?? comp.status)?.type ?? {}
  const nets = new Set<string>()
  for (const b of comp.broadcasts ?? []) for (const n of b.names ?? []) if (n) nets.add(n)
  for (const b of comp.geoBroadcasts ?? []) if (b.media?.shortName) nets.add(b.media.shortName)
  return {
    league, id: String(e.id), title: e.name ?? "", start: Math.floor(Date.parse(e.date) / 1000) || 0,
    state: (type.state as Game["state"]) || "pre", detail: type.shortDetail ?? "", away, home, networks: [...nets],
  }
}

// ---- matching games to channels ----

const NOISE = new Set(["US", "USA", "UK", "CA", "HD", "FHD", "UHD", "4K", "SD", "HEVC", "H265", "RAW", "VIP", "BACKUP", "ALT"])
const STOP_NEXT = new Set(["NEWS", "BUSINESS", "DEPORTES", "SPORTS", "SOCCER", "LIFE", "NOW", "KIDS", "FAMILY", "MOVIES", "CRIME",
  "WEATHER", "ACTION", "COMEDY", "LATINO", "XTRA", "CLASSIC", "PLUS", "U", "MUNDO", "CINEMA", "CLASSICS", "COLLEGE"])
const BROADCAST = new Set(["CBS", "NBC", "ABC", "FOX", "CW"])
const EVENT = new Set(["ESPN PLUS", "PEACOCK", "PRIME VIDEO", "NETFLIX", "PARAMOUNT PLUS", "APPLE TV", "DAZN", "FUBO"])
const ALIASES: Record<string, string[]> = {
  ESPN2: ["ESPN2", "ESPN 2"], ESPNU: ["ESPNU", "ESPN U"], FS1: ["FS1", "FOX SPORTS 1"], FS2: ["FS2", "FOX SPORTS 2"],
  "NFL NET": ["NFL NETWORK", "NFL NET"], "NFL NETWORK": ["NFL NETWORK", "NFL NET"], CBSSN: ["CBS SPORTS NETWORK", "CBSSN", "CBS SPORTS"],
  BTN: ["BIG TEN NETWORK", "BIG TEN", "BTN"], SECN: ["SEC NETWORK", "SECN"], ACCN: ["ACC NETWORK", "ACCN"], "NBA TV": ["NBA TV", "NBATV"],
  "NHL NET": ["NHL NETWORK"], "MLB NET": ["MLB NETWORK"], TRUTV: ["TRUTV", "TRU TV"], "USA NET": ["USA NETWORK"],
  "ESPN PLUS": ["ESPN PLUS"], "PRIME VIDEO": ["PRIME VIDEO", "AMAZON PRIME", "PRIME"], "PARAMOUNT PLUS": ["PARAMOUNT PLUS"], PEACOCK: ["PEACOCK"],
}

export function tokens(text: string): string[] {
  return text.toUpperCase().replace(/\+/g, " PLUS ").replace(/[^A-Z0-9]+/g, " ").trim().split(" ").filter((w) => w && !NOISE.has(w))
}

function find(words: string[], seq: string[]): number {
  if (!seq.length || seq.length > words.length) return -1
  outer: for (let i = 0; i <= words.length - seq.length; i++) {
    for (let j = 0; j < seq.length; j++) if (words[i + j] !== seq[j]) continue outer
    return i
  }
  return -1
}

function teamWords(g: Game, t: TeamSide): string[][] {
  const college = g.league.id === "cfb" || g.league.id === "cbb"
  const out = college ? [tokens(t.location), tokens(t.short)] : [tokens(t.nickname)]
  return out.filter((w) => w.length).filter((w, i, a) => a.findIndex((x) => x.join(" ") === w.join(" ")) === i)
}

const mentionsTeam = (words: string[], opts: string[][]) => opts.some((o) => find(words, o) >= 0)

export function mentions(g: Game, text: string): boolean {
  const w = tokens(text)
  const a = mentionsTeam(w, teamWords(g, g.away))
  const h = mentionsTeam(w, teamWords(g, g.home))
  return (a && h) || ((a || h) && w.some((x) => x === "VS" || x === "AT" || x === "V"))
}

let indexFor: Section<LiveChannel> | null = null
let indexVersion = -1
let index: { c: LiveChannel; words: string[]; raw: string }[] = []

function channelIndex(s: Section<LiveChannel>) {
  if (indexFor !== s || indexVersion !== S.storeVersion()) {
    index = s.items.filter(isChannelShown).map((c) => ({ c, words: tokens(c.name), raw: c.name.toUpperCase() }))
    indexFor = s
    indexVersion = S.storeVersion()
  }
  return index
}

export function channelsFor(g: Game, s: Section<LiveChannel>): GameChannel[] {
  const idx = channelIndex(s)
  const city = tokens(S.localCity())
  const awayW = teamWords(g, g.away)
  const homeW = teamWords(g, g.home)
  const scored = new Map<number, GameChannel>()
  const add = (c: LiveChannel, score: number, confirmed: boolean) => {
    const prev = scored.get(c.id)
    if (!prev || prev.score < score) scored.set(c.id, { channel: c, score, confirmed: confirmed || !!prev?.confirmed })
  }
  for (const ix of idx) if (mentionsTeam(ix.words, awayW) && mentionsTeam(ix.words, homeW)) add(ix.c, 100, true)

  for (const net of [...new Set(g.networks.map((n) => tokens(n).join(" ")).filter(Boolean))]) {
    const forms = (ALIASES[net] ?? [net]).map(tokens).filter((f) => f.length)
    const broadcast = BROADCAST.has(net)
    const event = EVENT.has(net)
    for (const ix of idx) {
      let hit = false
      for (const form of forms) {
        const at = find(ix.words, form)
        if (at < 0) continue
        const next = ix.words[at + form.length]
        if (next && STOP_NEXT.has(next)) continue
        if (next && /^\d+$/.test(next) && !broadcast && !event) continue
        hit = true
        break
      }
      if (!hit) continue
      let score = 40
      if (city.length && find(ix.words, city) >= 0) score += 25
      if (ix.words.includes("EAST")) score += 4
      if (ix.words.some((w) => w === "WEST" || w === "PACIFIC" || w === "MOUNTAIN")) score -= 6
      if (/FHD| HD|HD$/.test(ix.raw)) score += 3
      if (/\bSD\b/.test(ix.raw)) score -= 3
      if (ix.raw.startsWith("US") || ix.raw.includes("USA")) score += 2
      if (event) score -= 25
      const now = current(cachedGuide(ix.c.id))
      const confirmed = !!now && mentions(g, now.title + " " + now.description)
      if (confirmed) score += 50
      if (event && !confirmed) continue
      add(ix.c, score, confirmed)
    }
  }
  return [...scored.values()].sort((a, b) => b.score - a.score).slice(0, 8)
}

const channelGame = new Map<number, string>()
export function remember(g: Game, list: GameChannel[]) {
  list.slice(0, 3).forEach((m) => channelGame.set(m.channel.id, gameKey(g)))
}

let mapKey = ""
let mapFor: Section<LiveChannel> | null = null
let chanToGame = new Map<number, Game>()
export function gameForChannel(c: LiveChannel, s: Section<LiveChannel>): Game | null {
  const live = cachedGames().filter((x) => x.state === "in")
  // Rebuild at most every 30 s, or when games, the channel list or the profile's choices change.
  const key = `${S.storeVersion()}|${Math.floor(Date.now() / 30_000)}|${live.map(gameKey).join(",")}`
  if (mapFor !== s || key !== mapKey) {
    chanToGame = new Map()
    for (const g of live) {
      const m = channelsFor(g, s)
      remember(g, m)
      for (const x of m.slice(0, 3)) if (!chanToGame.has(x.channel.id)) chanToGame.set(x.channel.id, g)
    }
    mapFor = s
    mapKey = key
  }
  return chanToGame.get(c.id) ?? null
}

export function scoreLine(g: Game): string {
  const side = (t: TeamSide) => [t.rank ? `#${t.rank}` : "", t.abbr || t.short, g.state !== "pre" ? t.score : ""].filter(Boolean).join(" ")
  return `${side(g.away)}  ·  ${side(g.home)}`
}

function demoGames(l: League): Game[] {
  const t = (id: string, location: string, nickname: string, abbr: string, score: string): TeamSide =>
    ({ id, name: `${location} ${nickname}`, short: l.id === "cfb" ? location : nickname, abbr, location, nickname, logo: null, score, rank: null })
  const now = Math.floor(Date.now() / 1000)
  const g = (id: string, away: TeamSide, home: TeamSide, state: Game["state"], detail: string, nets: string[], start = now - 3600): Game =>
    ({ league: l, id, title: `${away.name} at ${home.name}`, start, state, detail, away, home, networks: nets })
  if (l.id === "nfl") return [
    g("1", t("1", "Chicago", "Bears", "CHI", "17"), t("2", "Green Bay", "Packers", "GB", "21"), "in", "4th 6:12", ["FOX"]),
    g("2", t("3", "Carolina", "Panthers", "CAR", "10"), t("4", "Pittsburgh", "Steelers", "PIT", "13"), "in", "3rd 2:40", ["CBS"]),
    g("3", t("5", "Dallas", "Cowboys", "DAL", ""), t("6", "Philadelphia", "Eagles", "PHI", ""), "pre", "", ["NBC"], now + 3 * 3600),
  ]
  if (l.id === "nba") return [
    g("4", t("7", "Chicago", "Bulls", "CHI", "88"), t("8", "Boston", "Celtics", "BOS", "92"), "in", "Q4 3:05", ["ESPN"]),
    g("5", t("9", "Los Angeles", "Lakers", "LAL", "110"), t("10", "Denver", "Nuggets", "DEN", "104"), "post", "Final", ["ESPN"], now - 4 * 3600),
  ]
  if (l.id === "nhl") return [g("6", t("11", "Chicago", "Blackhawks", "CHI", ""), t("12", "St. Louis", "Blues", "STL", ""), "pre", "", ["ESPN+"], now + 40 * 60)]
  return []
}
