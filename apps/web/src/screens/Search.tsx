import { useEffect, useMemo, useRef, useState } from "preact/hooks"
import * as S from "../data/store"
import * as A from "../data/arrange"
import * as Sp from "../data/sports"
import { runSearch, type Hit } from "../data/search"
import { clean } from "../data/titles"
import { img, movieLookup, showLookup, useArt } from "../data/tmdb"
import { cachedGuide, current } from "../data/guide"
import { savedMovie, savedShow } from "../data/types"
import { ChannelCard, ChannelLogo, Img, PosterCard, Rail, channelMenu, openSaved, playChannel, useGuides, useLibrary, useStore, vodMenu } from "../ui/common"
import { GameCard, gameMenu, useGames } from "../ui/games"
import { Icon } from "../ui/icons"
import { nav } from "../ui/nav"

let lastQuery = ""

export function Search() {
  useStore()
  const [q, setQ] = useState(lastQuery)
  const [typed, setTyped] = useState(lastQuery)
  const live = useLibrary("live")
  const movies = useLibrary("movies")
  const series = useLibrary("series")
  const { games } = useGames(Sp.LEAGUES.map((l) => l.id).filter((id) => S.leagues().includes(id) || S.myTeams().some((t) => t.key.startsWith(id + ":"))))
  const input = useRef<HTMLInputElement>(null)
  useEffect(() => input.current?.focus(), [])
  useEffect(() => {
    const t = window.setTimeout(() => {
      setQ(typed)
      lastQuery = typed
    }, 160)
    return () => window.clearTimeout(t)
  }, [typed])
  const shown = useMemo(() => (live.data?.items ?? []).filter(A.isChannelShown), [live.data, S.stamped("hiddenChannels", []).t, S.stamped("hiddenCats", {}).t])
  const r = useMemo(
    () => runSearch(q, { channels: shown, movies: movies.data?.items ?? [], shows: series.data?.items ?? [], games: (games ?? []).filter((g) => g.state !== "post") }),
    [q, shown, movies.data, series.data, games],
  )
  useGuides(r.channels.slice(0, 20).map((c) => c.id))
  const remember = () => S.addSearch(q)
  const recent = S.recentSearches()
  const nothing = q.trim() && !r.top && !r.channels.length && !r.movies.length && !r.shows.length && !r.games.length
  const pick = (text: string) => {
    setTyped(text)
    setQ(text)
    lastQuery = text
  }

  return (
    <div class="screen pad-top search-screen">
      <div class="search-box" style={{ marginTop: 10 }}>
        <Icon.search width={18} />
        <input ref={input} value={typed} onInput={(e) => setTyped(e.currentTarget.value)} placeholder="Channels, games, movies and shows" type="search" autoCapitalize="off" autoCorrect="off" spellcheck={false}
          onKeyDown={(e) => e.key === "Enter" && r.top && (remember(), playHit(r.top, r.channels))} />
        {typed && <button class="icon-btn" onClick={() => { pick(""); input.current?.focus() }} aria-label="Clear"><Icon.close /></button>}
      </div>
      {r.corrected && <div class="pad muted corrected">Showing results for <b>{r.corrected}</b></div>}
      {!q.trim() && (
        <div class="pad" style={{ marginTop: 26 }}>
          {recent.length > 0 && (
            <>
              <div class="eyebrow-sm">RECENT <button class="link" onClick={S.clearSearches}>Clear</button></div>
              <div class="pills-wrap">{recent.map((t) => <button key={t} class="pill" onClick={() => pick(t)}>{t}</button>)}</div>
            </>
          )}
          <div class="muted" style={{ marginTop: recent.length ? 22 : 4, display: "flex", gap: 10, alignItems: "center" }}>
            Try a channel name or number, a team, or a movie. Close spellings work too.
          </div>
        </div>
      )}
      {nothing && <div class="pad muted" style={{ marginTop: 30 }}>No matches for "{q}".</div>}
      {r.top && <TopResult hit={r.top} onGo={() => { remember(); playHit(r.top!, r.channels) }} onOpen={() => { remember(); openHit(r.top!) }} />}
      {r.games.length > 0 && (
        <Rail title="Games">
          {r.games.map((g) => <div key={Sp.gameKey(g)} onClickCapture={remember}><GameCard game={g} live={live.data} /></div>)}
        </Rail>
      )}
      {r.channels.length > 0 && (
        <Rail title={`Channels (${r.channels.length}${r.channels.length >= 40 ? "+" : ""})`}>
          {r.channels.map((c) => <ChannelCard key={c.id} channel={c} onClick={() => { remember(); playChannel(c, r.channels, `Search: ${q}`) }} onMenu={() => channelMenu(c)} />)}
        </Rail>
      )}
      {r.movies.length > 0 && (
        <Rail title="Movies">
          {r.movies.map((m) => { const it = savedMovie(m); return <PosterCard key={m.id} item={it} onClick={() => { remember(); openSaved(it) }} onMenu={() => vodMenu(it)} /> })}
        </Rail>
      )}
      {r.shows.length > 0 && (
        <Rail title="Shows">
          {r.shows.map((m) => { const it = savedShow(m); return <PosterCard key={m.id} item={it} onClick={() => { remember(); openSaved(it) }} onMenu={() => vodMenu(it)} /> })}
        </Rail>
      )}
    </div>
  )
}

function playHit(h: Hit, channels: import("../data/types").LiveChannel[]) {
  if (h.kind === "channel") playChannel(h.channel, channels, "Search")
  else if (h.kind === "movie") nav.play({ item: savedMovie(h.movie) })
  else if (h.kind === "show") openSaved(savedShow(h.show))
  else void gameMenu(h.game, null)
}

function openHit(h: Hit) {
  if (h.kind === "movie") openSaved(savedMovie(h.movie))
  else if (h.kind === "show") openSaved(savedShow(h.show))
  else if (h.kind === "channel") channelMenu(h.channel)
  else void gameMenu(h.game, null)
}

function TopResult({ hit, onGo, onOpen }: { hit: Hit; onGo: () => void; onOpen: () => void }) {
  const art = useArt(hit.kind === "movie" ? movieLookup(hit.movie) : hit.kind === "show" ? showLookup(hit.show) : null)
  let pic, title: string, meta: string
  if (hit.kind === "game") {
    const g = hit.game
    pic = <div class="top-teams"><Img src={g.away.logo} fallback={<span class="tb">{g.away.abbr}</span>} /><Img src={g.home.logo} fallback={<span class="tb">{g.home.abbr}</span>} /></div>
    title = `${g.away.short} ${g.state !== "pre" ? g.away.score : ""} · ${g.home.short} ${g.state !== "pre" ? g.home.score : ""}`
    meta = `${g.state === "in" ? "Live · " : ""}${g.detail} · ${g.league.short}`
  } else if (hit.kind === "channel") {
    const c = hit.channel
    pic = <div class="top-logo"><ChannelLogo name={c.name} src={c.icon} /></div>
    title = c.name
    meta = [c.num > 0 ? `Ch ${c.num}` : null, current(cachedGuide(c.id))?.title].filter(Boolean).join(" · ")
  } else {
    const name = hit.kind === "movie" ? hit.movie.name : hit.show.name
    const c = clean(name)
    const year = c.year || (hit.kind === "movie" ? hit.movie.year : Number(hit.show.year)) || null
    pic = <Img class="top-poster" src={img(art?.p, "w185") ?? (hit.kind === "movie" ? hit.movie.icon : hit.show.cover)} fallback={<div class="top-poster" />} />
    title = c.title
    meta = [hit.kind === "movie" ? "Movie" : "Show", year, art?.r ? `★ ${art.r}` : null, c.quality === "4K" ? "4K" : null].filter(Boolean).join(" · ")
  }
  return (
    <div class="pad">
      <div class="top-result" tabIndex={0} onClick={onOpen} onKeyDown={(e) => e.key === "Enter" && onGo()}>
        {pic}
        <div class="txt">
          <div class="eyebrow-sm">TOP RESULT</div>
          <b>{title}</b>
          <span>{meta}</span>
        </div>
        <button class="play-round" onClick={(e) => { e.stopPropagation(); onGo() }} aria-label={hit.kind === "show" ? "Open" : "Play"}><Icon.play /></button>
      </div>
    </div>
  )
}
