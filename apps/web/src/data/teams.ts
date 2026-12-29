// Every team in a league (to follow any of them), and each followed team's last and next game,
// from ESPN's public feeds.
import { get as idbGet, set as idbSet } from "idb-keyval"
import * as S from "./store"
import { LEAGUES, cachedGames, teamKey, type Game, type League } from "./sports"

export interface TeamInfo { key: string; league: League; id: string; name: string; short: string; abbr: string; logo: string | null; color: string | null }
export interface Fixture { start: number; opponent: string; home: boolean; networks: string[]; result?: string; done: boolean }
export interface TeamStatus { team: TeamInfo; live: Game | null; next: Fixture | null; last: Fixture | null; record: string | null }

const DAY = 86_400_000
const isDemo = () => S.account.get()?.server === "demo"

async function cached<T>(key: string, keepMs: number, load: () => Promise<T>): Promise<T> {
  const hit = (await idbGet(key).catch(() => undefined)) as { at: number; v: T } | undefined
  if (hit && Date.now() - hit.at < keepMs) return hit.v
  try {
    const v = await load()
    idbSet(key, { at: Date.now(), v }).catch(() => {})
    return v
  } catch (e) {
    if (hit) return hit.v
    throw e
  }
}

const DEMO_TEAMS: Record<string, [string, string, string, string][]> = {
  nfl: [["1", "Chicago Bears", "Bears", "CHI"], ["2", "Green Bay Packers", "Packers", "GB"], ["3", "Carolina Panthers", "Panthers", "CAR"], ["4", "Pittsburgh Steelers", "Steelers", "PIT"], ["5", "Dallas Cowboys", "Cowboys", "DAL"], ["6", "Philadelphia Eagles", "Eagles", "PHI"]],
  cfb: [["194", "Ohio State Buckeyes", "Ohio State", "OSU"], ["130", "Michigan Wolverines", "Michigan", "MICH"]],
  nba: [["7", "Chicago Bulls", "Bulls", "CHI"], ["8", "Boston Celtics", "Celtics", "BOS"]],
  nhl: [["11", "Chicago Blackhawks", "Blackhawks", "CHI"], ["12", "St. Louis Blues", "Blues", "STL"]],
}

export async function leagueTeams(l: League): Promise<TeamInfo[]> {
  if (isDemo()) return (DEMO_TEAMS[l.id] ?? []).map(([id, name, short, abbr]) => ({ key: `${l.id}:${id}`, league: l, id, name, short, abbr, logo: null, color: null }))
  return cached(`teams:${l.id}`, 7 * DAY, async () => {
    const q = l.id === "cfb" ? "?groups=80&limit=300" : l.id === "cbb" ? "?groups=50&limit=400" : "?limit=200"
    const res = await fetch(`https://site.api.espn.com/apis/site/v2/sports/${l.path}/teams${q}`)
    if (!res.ok) throw new Error(`Teams error ${res.status}`)
    const j = await res.json()
    const list = (j.sports?.[0]?.leagues?.[0]?.teams ?? []) as { team: Record<string, any> }[]
    return list.map(({ team: t }) => ({
      key: `${l.id}:${t.id}`, league: l, id: String(t.id), name: t.displayName ?? "", short: t.shortDisplayName || t.displayName || "",
      abbr: t.abbreviation ?? "", logo: t.logos?.[0]?.href ?? null, color: t.color ? `#${t.color}` : null,
    })).sort((a, b) => a.name.localeCompare(b.name))
  })
}

function fixture(e: Record<string, any>, teamId: string): Fixture | null {
  const c = e.competitions?.[0]
  if (!c) return null
  const me = (c.competitors ?? []).find((x: any) => String(x.id ?? x.team?.id) === teamId)
  const them = (c.competitors ?? []).find((x: any) => String(x.id ?? x.team?.id) !== teamId)
  if (!me || !them) return null
  const val = (s: any) => (typeof s === "object" ? s?.displayValue ?? s?.value : s)
  const done = c.status?.type?.completed === true || e.status?.type?.completed === true
  const a = Number(val(me.score)), b = Number(val(them.score))
  const nets = new Set<string>()
  for (const x of c.broadcasts ?? []) {
    if (x.media?.shortName) nets.add(x.media.shortName)
    for (const n of x.names ?? []) nets.add(n)
  }
  return {
    start: Math.floor(Date.parse(e.date) / 1000) || 0,
    opponent: them.team?.shortDisplayName ?? them.team?.displayName ?? "",
    home: me.homeAway === "home",
    networks: [...nets],
    done,
    result: done && Number.isFinite(a) && Number.isFinite(b) ? `${a > b ? "W" : a < b ? "L" : "T"} ${a}–${b}` : undefined,
  }
}

export async function teamStatus(team: TeamInfo): Promise<TeamStatus> {
  const live = cachedGames().find((g) => g.league.id === team.league.id && (teamKey(g, g.away) === team.key || teamKey(g, g.home) === team.key) && g.state !== "post") ?? null
  if (isDemo()) {
    const now = Date.now() / 1000
    return { team, live, record: null, last: { start: now - 5 * 86400, opponent: "Milwaukee", home: true, networks: [], done: true, result: "W 112–104" }, next: live ? null : { start: now + 2 * 86400, opponent: "Penn State", home: false, networks: ["FOX"], done: false } }
  }
  const sched = await cached(`sched:${team.key}`, 30 * 60_000, async () => {
    const res = await fetch(`https://site.api.espn.com/apis/site/v2/sports/${team.league.path}/teams/${team.id}/schedule`)
    if (!res.ok) throw new Error(`Schedule error ${res.status}`)
    const j = await res.json()
    const all = ((j.events ?? []) as Record<string, any>[]).map((e) => fixture(e, team.id)).filter(Boolean) as Fixture[]
    return { all, record: (j.team?.recordSummary as string) || null }
  }).catch(() => ({ all: [] as Fixture[], record: null }))
  const now = Date.now() / 1000
  const last = sched.all.filter((f) => f.done).sort((a, b) => b.start - a.start)[0] ?? null
  const next = sched.all.filter((f) => !f.done && f.start > now - 4 * 3600).sort((a, b) => a.start - b.start)[0] ?? null
  return { team, live, next, last, record: sched.record }
}

/** Followed teams as full team records (name, logo), from the stored keys. */
export async function followedTeams(): Promise<TeamInfo[]> {
  const mine = S.myTeams()
  const byLeague = new Map<string, string[]>()
  for (const t of mine) {
    const [lid] = t.key.split(":")
    byLeague.set(lid, [...(byLeague.get(lid) ?? []), t.key])
  }
  const out: TeamInfo[] = []
  for (const [lid, keys] of byLeague) {
    const l = LEAGUES.find((x) => x.id === lid)
    if (!l) continue
    const teams = await leagueTeams(l).catch(() => [] as TeamInfo[])
    for (const k of keys) {
      const t = teams.find((x) => x.key === k)
      const saved = mine.find((m) => m.key === k)!
      out.push(t ?? { key: k, league: l, id: k.split(":")[1], name: saved.name.replace(/\s*\([^)]*\)$/, ""), short: saved.name.replace(/\s*\([^)]*\)$/, ""), abbr: "", logo: null, color: null })
    }
  }
  return mine.map((m) => out.find((o) => o.key === m.key)).filter(Boolean) as TeamInfo[]
}

export function whenText(start: number): string {
  const d = new Date(start * 1000)
  const now = new Date()
  const time = d.toLocaleTimeString([], { hour: "numeric", minute: "2-digit" })
  if (d.toDateString() === now.toDateString()) return `Today ${time}`
  const tmr = new Date(now.getTime() + DAY)
  if (d.toDateString() === tmr.toDateString()) return `Tomorrow ${time}`
  return `${d.toLocaleDateString([], { weekday: "short", month: "short", day: "numeric" })} ${time}`
}
