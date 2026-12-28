import { useEffect, useState } from "preact/hooks"
import * as S from "../data/store"
import * as Sp from "../data/sports"
import { library } from "../data/library"
import { getGuide } from "../data/guide"
import type { LiveChannel, Section } from "../data/types"
import { savedChannel } from "../data/types"
import { Img } from "./common"
import { nav } from "./nav"

/** Loads scores for the chosen leagues and refreshes them while the screen is open. */
export function useGames(leagueIds: string[]): { games: Sp.Game[] | null; error: string | null } {
  const [games, setGames] = useState<Sp.Game[] | null>(() => {
    const c = Sp.cachedGames().filter((g) => leagueIds.includes(g.league.id))
    return c.length ? c : null
  })
  const [error, setError] = useState<string | null>(null)
  const key = leagueIds.join(",")
  useEffect(() => {
    let live = true
    const load = (force: boolean) =>
      Sp.games(leagueIds, force)
        .then((g) => {
          if (!live) return
          setGames(g)
          setError(null)
        })
        .catch((e: Error) => live && setError(e.message))
    void load(false)
    const t = window.setInterval(() => document.visibilityState === "visible" && void load(true), 45_000)
    return () => {
      live = false
      window.clearInterval(t)
    }
  }, [key])
  return { games, error }
}

function statusText(g: Sp.Game): string {
  if (g.state === "pre") {
    const d = new Date(g.start * 1000)
    const today = new Date().toDateString() === d.toDateString()
    const time = d.toLocaleTimeString([], { hour: "numeric", minute: "2-digit" })
    return today ? time : `${d.toLocaleDateString([], { weekday: "short" })} ${time}`
  }
  return g.detail || (g.state === "post" ? "Final" : "Live")
}

export function GameCard({ game, live }: { game: Sp.Game; live: Section<LiveChannel> | null }) {
  const mine = new Set(S.myTeams().map((t) => t.key))
  const followed = Sp.hasTeam(game, mine)
  const matches = live && game.state !== "post" ? Sp.channelsFor(game, live) : []
  const a = Number(game.away.score)
  const h = Number(game.home.score)
  const done = game.state === "post"
  const side = (t: Sp.TeamSide, lost: boolean) => (
    <div class={`team${done && lost ? " lost" : ""}`}>
      <Img src={t.logo} fallback={<span style={{ width: 24 }} />} />
      <b>{t.rank ? <span class="muted" style={{ fontSize: 12, marginRight: 4 }}>{t.rank}</span> : null}{t.short || t.name}</b>
      {game.state !== "pre" && <em>{t.score}</em>}
    </div>
  )
  return (
    <div class="card game" tabIndex={0} onClick={() => gameMenu(game, live)} onKeyDown={(e) => e.key === "Enter" && gameMenu(game, live)}>
      {side(game.away, a < h)}
      {side(game.home, h < a)}
      <div class="status">
        {game.state === "in" && <span class="badge">LIVE</span>}
        <span>{statusText(game)}</span>
        <span class="muted">· {game.league.short}</span>
        {followed && <span class="star">★</span>}
      </div>
      <div class={`chan${matches.length ? " found" : ""}`}>
        {matches.length ? `On ${matches[0].channel.name}` : game.networks.length ? game.networks.slice(0, 3).join(", ") : " "}
      </div>
    </div>
  )
}

export async function gameMenu(g: Sp.Game, liveNow: Section<LiveChannel> | null) {
  let live = liveNow
  if (!live) live = await library.live().catch(() => null)
  let matches = live ? Sp.channelsFor(g, live) : []
  // A quick look at what's on the top channels sharpens the picks.
  if (live && matches.length) {
    await Promise.race([Promise.all(matches.slice(0, 6).map((m) => getGuide(m.channel.id).catch(() => []))), new Promise((r) => setTimeout(r, 1500))])
    matches = Sp.channelsFor(g, live)
  }
  if (live) Sp.remember(g, matches)
  const queue = matches.map((m) => m.channel)
  const follow = (t: Sp.TeamSide) => ({
    label: S.isMyTeam(Sp.teamKey(g, t)) ? `Stop following ${t.short || t.name}` : `Follow ${t.short || t.name}`,
    run: () => nav.toast(S.toggleTeam(Sp.teamKey(g, t), `${t.name} (${g.league.short})`) ? `Following ${t.short || t.name}` : `Stopped following ${t.short || t.name}`),
  })
  nav.sheet({
    title: `${g.away.short} at ${g.home.short}`,
    message: matches.length
      ? undefined
      : g.state === "post"
        ? "This game is over."
        : `Couldn't find a channel for this game${g.networks.length ? ` (${g.networks.join(", ")})` : ""}. Try Search.`,
    items: [
      ...matches.slice(0, 5).map((m, i) => ({
        label: `${i === 0 ? "Watch" : "Or"} on ${m.channel.name}${m.confirmed ? "  ✓ on now" : ""}`,
        run: () => nav.play({ item: savedChannel(m.channel), queue, queueName: `${g.away.abbr || g.away.short} at ${g.home.abbr || g.home.short}` }),
      })),
      follow(g.away),
      follow(g.home),
    ],
  })
}
