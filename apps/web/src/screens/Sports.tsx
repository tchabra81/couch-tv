import { useState } from "preact/hooks"
import * as S from "../data/store"
import * as Sp from "../data/sports"
import { Empty, Loading, Problem, useLibrary, useStore } from "../ui/common"
import { GameCard, useGames } from "../ui/games"
import { nav } from "../ui/nav"

const ALL_IDS = Sp.LEAGUES.map((l) => l.id)
let lastPill = "all"

export function Sports() {
  useStore()
  const live = useLibrary("live")
  const [pill, setPill] = useState(lastPill)
  const { games, error } = useGames(ALL_IDS)
  const choose = (p: string) => {
    lastPill = p
    setPill(p)
  }
  const mine = new Set(S.myTeams().map((t) => t.key))
  const homeLeagues = new Set(S.leagues())
  const list = games
    ? Sp.order(
        games.filter((g) =>
          pill === "all" ? homeLeagues.has(g.league.id) || Sp.hasTeam(g, mine) : pill === "mine" ? Sp.hasTeam(g, mine) : g.league.id === pill,
        ),
      )
    : []
  const liveCount = list.filter((g) => g.state === "in").length

  return (
    <div class="screen pad-top">
      <div class="pad" style={{ display: "flex", alignItems: "baseline", gap: 14, marginTop: 10 }}>
        <h1 class="h1 page-title">Sports</h1>
        <span class="muted">{games ? (liveCount ? `${liveCount} live now` : `${list.length} games`) : ""} · Scores from ESPN</span>
      </div>
      <div class="pills" style={{ marginTop: 14 }}>
        <button class={`pill${pill === "all" ? " on" : ""}`} onClick={() => choose("all")}>All</button>
        <button class={`pill${pill === "mine" ? " on" : ""}`} onClick={() => choose("mine")}>★ My teams</button>
        {Sp.LEAGUES.map((l) => (
          <button key={l.id} class={`pill${pill === l.id ? " on" : ""}`} onClick={() => choose(l.id)}>{l.short}</button>
        ))}
        <button class="pill" onClick={() => nav.push({ type: "leagues" })}>✎ Leagues on Home</button>
      </div>
      <div style={{ position: "relative", minHeight: 300 }}>
        {!games && error && <Problem text={error} />}
        {!games && !error && <Loading text="Getting scores…" />}
        {games && list.length === 0 && (
          <Empty
            title={pill === "mine" ? "No games for your teams today" : "No games today"}
            text={pill === "mine" ? (mine.size ? "Check back on game day." : "Pick a game and choose Follow to add a team.") : "Try another league."}
          />
        )}
        {list.length > 0 && (
          <div class="games-grid" style={{ marginTop: 10 }}>
            {list.map((g) => <GameCard key={Sp.gameKey(g)} game={g} live={live.data} />)}
          </div>
        )}
      </div>
    </div>
  )
}
