import type { ComponentChildren } from "preact"
import * as S from "../data/store"
import * as A from "../data/arrange"
import * as Sp from "../data/sports"
import type { Category, Kind, Section } from "../data/types"
import { keyOf } from "../data/types"
import { Img, Loading, useAsync, useLibrary, useStore } from "../ui/common"
import { useState } from "preact/hooks"
import { leagueTeams } from "../data/teams"
import { prepare, query, score } from "../data/titles"
import { Icon } from "../ui/icons"
import { nav } from "../ui/nav"

function EditorPage({ title, sub, right, children }: { title: string; sub?: string; right?: ComponentChildren; children: ComponentChildren }) {
  return (
    <div class="page">
      <button class="btn round back" onClick={nav.pop} aria-label="Back"><Icon.back /></button>
      <div class="editor" style={{ paddingTop: "calc(var(--safe-top) + 84px)" }}>
        <div style={{ display: "flex", alignItems: "center", gap: 12 }}>
          <h1 class="h1" style={{ flex: 1 }}>{title}</h1>
          {right}
        </div>
        {sub && <div class="muted" style={{ marginTop: 8, lineHeight: 1.5 }}>{sub}</div>}
        <div style={{ marginTop: 20 }}>{children}</div>
      </div>
    </div>
  )
}

const move = <T,>(list: T[], i: number, by: number): T[] => {
  const j = i + by
  if (j < 0 || j >= list.length) return list
  const out = [...list]
  ;[out[i], out[j]] = [out[j], out[i]]
  return out
}

const KIND_NAME: Record<string, string> = { LIVE: "Live TV", MOVIE: "Movies", SERIES: "Shows" }

export function CategoryEditor({ kind }: { kind: "LIVE" | "MOVIE" | "SERIES" }) {
  useStore()
  const lib = useLibrary(kind === "LIVE" ? "live" : kind === "MOVIE" ? "movies" : "series")
  if (!lib.data) return <EditorPage title={`${KIND_NAME[kind]} categories`}><div style={{ position: "relative", height: 200 }}><Loading /></div></EditorPage>
  const s = lib.data as Section<unknown>
  const cats: Category[] = A.ordered(kind as Kind, s)
  const hidden = new Set(S.hiddenCategories(kind))
  const shown = cats.length - cats.filter((c) => hidden.has(c.id)).length
  return (
    <EditorPage
      title={`${KIND_NAME[kind]} categories`}
      sub={`${shown} of ${cats.length} shown. Hidden ones disappear from ${KIND_NAME[kind]}, Home and Search for this profile.`}
      right={<button class="btn small" onClick={() => S.resetCategories(kind)}><Icon.restart /> Reset</button>}
    >
      {cats.map((c, i) => {
        const off = hidden.has(c.id)
        return (
          <div class={`item${off ? " hide" : ""}`} key={c.id}>
            <button class="icon-btn" onClick={() => S.setCategoryHidden(kind, c.id, !off)} aria-label={off ? "Show" : "Hide"}>{off ? <Icon.eyeOff /> : <Icon.eye />}</button>
            <b>{c.name}</b>
            <span>{s.itemsFor(c.id).length}</span>
            <button class="icon-btn" onClick={() => S.setCategoryOrder(kind, move(cats, i, -1).map((x) => x.id))} aria-label="Move up"><Icon.up /></button>
            <button class="icon-btn" onClick={() => S.setCategoryOrder(kind, move(cats, i, 1).map((x) => x.id))} aria-label="Move down"><Icon.down /></button>
          </div>
        )
      })}
    </EditorPage>
  )
}

export function FavoritesEditor() {
  useStore()
  const favs = S.favoritesOf("LIVE")
  const keys = favs.map(keyOf)
  return (
    <EditorPage title="Favorite channels" sub="This order is used on Home, in the Favorites guide, and when you flip channels with ▲▼.">
      {favs.length === 0 && <div class="muted">No favorites yet.</div>}
      {favs.map((f, i) => (
        <div class="item" key={f.id}>
          <span class="muted" style={{ width: 22 }}>{i + 1}</span>
          <b>{f.title}</b>
          <button class="icon-btn" onClick={() => S.setFavoriteOrder("LIVE", move(keys, i, -1))} aria-label="Move up"><Icon.up /></button>
          <button class="icon-btn" onClick={() => S.setFavoriteOrder("LIVE", move(keys, i, 1))} aria-label="Move down"><Icon.down /></button>
          <button class="icon-btn" onClick={() => S.toggleFavorite(f)} aria-label="Remove"><Icon.close /></button>
        </div>
      ))}
    </EditorPage>
  )
}

export function HiddenChannels() {
  useStore()
  const list = S.hiddenChannels()
  return (
    <EditorPage title="Hidden channels" right={list.length > 1 ? <button class="btn small" onClick={() => S.unhideChannels(list.map(keyOf))}>Unhide all</button> : undefined}>
      {list.length === 0 && <div class="muted">No hidden channels. Hide one from its menu (right-click, or press and hold).</div>}
      {list.map((c) => (
        <div class="item" key={c.id}>
          <b>{c.title}</b>
          <button class="btn small" onClick={() => S.unhideChannels([keyOf(c)])}>Unhide</button>
        </div>
      ))}
    </EditorPage>
  )
}

export function LeaguesEditor() {
  useStore()
  const on = new Set(S.leagues())
  return (
    <EditorPage title="Leagues on Home" sub="These leagues fill “Games on now” on Home and the All tab in Sports. Teams you follow always show.">
      {Sp.LEAGUES.map((l) => (
        <button class="item" key={l.id} style={{ width: "100%" }} onClick={() => S.setLeagues(on.has(l.id) ? [...on].filter((x) => x !== l.id) : [...on, l.id])}>
          <b style={{ textAlign: "left" }}>{l.name}</b>
          <span style={{ color: on.has(l.id) ? "#fff" : "var(--dim)" }}>{on.has(l.id) ? <Icon.check width={20} /> : "Off"}</span>
        </button>
      ))}
    </EditorPage>
  )
}

export function TeamsEditor() {
  useStore()
  const mine = S.myTeams()
  const [league, setLeague] = useState(Sp.LEAGUES[0].id)
  const [q, setQ] = useState("")
  const l = Sp.LEAGUES.find((x) => x.id === league)!
  const all = useAsync(() => leagueTeams(l), [league])
  const qq = query(q)
  const list = (all.data ?? []).filter((t) => !qq.full || [t.name, t.short, t.abbr].some((n) => score(qq, prepare(n), true) > 0))
  return (
    <EditorPage title="My teams" sub="Follow any team: when they're playing, the game leads Home, with the channel it's on. Their games also go first in Sports.">
      {mine.length > 0 && (
        <div class="pills-wrap" style={{ marginBottom: 18 }}>
          {mine.map((t) => <button key={t.key} class="pill on" onClick={() => S.toggleTeam(t.key, t.name)} title="Unfollow">★ {t.name} ✕</button>)}
        </div>
      )}
      <div class="pills-wrap">{Sp.LEAGUES.map((x) => <button key={x.id} class={`pill${x.id === league ? " on" : ""}`} onClick={() => setLeague(x.id)}>{x.short}</button>)}</div>
      <div class="search-box" style={{ padding: 0, margin: "14px 0" }}>
        <input value={q} onInput={(e) => setQ(e.currentTarget.value)} placeholder={`Find a team in ${l.name}`} type="search" autoCapitalize="off" autoCorrect="off" spellcheck={false} />
      </div>
      {all.loading && <div class="muted">Loading teams…</div>}
      {all.error && <div class="muted">Couldn't load teams: {all.error}</div>}
      {list.map((t) => {
        const on = mine.some((m) => m.key === t.key)
        return (
          <button class="item team-item" key={t.key} style={{ width: "100%" }} onClick={() => nav.toast(S.toggleTeam(t.key, `${t.name} (${l.short})`) ? `Following ${t.short}` : `Stopped following ${t.short}`)}>
            <Img src={t.logo} fallback={<span class="tb" style={{ width: 30, height: 30 }}>{t.abbr}</span>} />
            <b style={{ textAlign: "left", flex: 1 }}>{t.name}</b>
            <span style={{ color: on ? "#F5C518" : "var(--dim)" }}>{on ? "★ Following" : "Follow"}</span>
          </button>
        )
      })}
    </EditorPage>
  )
}
