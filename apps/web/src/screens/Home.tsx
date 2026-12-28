import { useMemo } from "preact/hooks"
import * as S from "../data/store"
import * as Sp from "../data/sports"
import { movieDetails, seriesDetails } from "../data/library"
import type { SavedItem } from "../data/types"
import { keyOf, savedEpisode, savedMovie, savedShow } from "../data/types"
import { isChannelShown } from "../data/arrange"
import { ChannelCard, Img, Loading, PosterCard, Problem, Rail, ResumeCard, SavedChannelCard, channelMenu, openSaved, playChannel, useAsync, useGuides, useLibrary, useStore, vodMenu } from "../ui/common"
import { GameCard, useGames } from "../ui/games"
import { Icon } from "../ui/icons"
import { nav } from "../ui/nav"

export function Home() {
  useStore()
  const live = useLibrary("live")
  const movies = useLibrary("movies")
  const series = useLibrary("series")
  const { games } = useGames(S.leagues())
  const resume = S.continueWatching()
  const favs = S.favoritesOf("LIVE")
  const hidden = S.hiddenChannelIds()
  const recent = S.recentChannels().filter((r) => !hidden.has(r.id) && !favs.some((f) => f.id === r.id))
  const mine = [...S.favoritesOf("MOVIE"), ...S.favoritesOf("SERIES")]
  const now = games ? Sp.onNow(games).slice(0, 12) : []
  useGuides([...favs, ...recent].slice(0, 30).map((f) => Number(f.id)))

  const newMovies = useMemo(() => (movies.data ? [...movies.data.items].sort((a, b) => b.added - a.added).slice(0, 30) : []), [movies.data])
  const newShows = useMemo(() => (series.data ? [...series.data.items].sort((a, b) => b.added - a.added).slice(0, 30) : []), [series.data])
  const byId = useMemo(() => new Map((live.data?.items ?? []).map((c) => [String(c.id), c])), [live.data])

  if (!live.data && live.error) return <Problem text={live.error} onRetry={live.reload} />
  if (!live.data) return <Loading text="Loading your channels…" />

  const hero: SavedItem | null = resume[0]?.item ?? (newMovies[0] ? savedMovie(newMovies[0]) : null)
  const openChannel = (item: SavedItem, queue: SavedItem[], name: string) => {
    const c = byId.get(item.id)
    const q = queue.map((x) => byId.get(x.id)).filter(Boolean) as typeof live.data.items
    if (c) playChannel(c, q.filter(isChannelShown), name)
    else nav.play({ item })
  }

  return (
    <div class="screen">
      {hero && <Hero item={hero} resume={resume[0]?.item === hero ? resume[0] : undefined} />}
      <div class={hero ? "home-rows" : ""} style={hero ? undefined : { paddingTop: 80 }}>
        {now.length > 0 && (
          <Rail title="Games on now" right={<button class="btn small" onClick={() => nav.tab("sports")}>All scores</button>}>
            {now.map((g) => <GameCard key={Sp.gameKey(g)} game={g} live={live.data} />)}
          </Rail>
        )}
        {resume.length > 0 && (
          <Rail title="Continue watching">
            {resume.slice(0, 20).map((r) => (
              <ResumeCard key={keyOf(r.item)} item={r.item} pos={r.pos} dur={r.dur} onClick={() => resumeItem(r.item, r.pos)} onMenu={() => vodMenu(r.item)} />
            ))}
          </Rail>
        )}
        {favs.length > 0 && (
          <Rail title="Favorite channels" right={<button class="btn small" onClick={() => nav.push({ type: "edit-favorites" })}>Reorder</button>}>
            {favs.map((f) => {
              const c = byId.get(f.id)
              return c ? (
                <ChannelCard key={f.id} channel={c} onClick={() => openChannel(f, favs, "Favorites")} onMenu={() => channelMenu(c)} />
              ) : (
                <SavedChannelCard key={f.id} item={f} onClick={() => nav.play({ item: f })} onMenu={() => channelMenu(f)} />
              )
            })}
          </Rail>
        )}
        {recent.length > 0 && (
          <Rail title="Recently watched channels">
            {recent.slice(0, 16).map((f) => {
              const c = byId.get(f.id)
              return c ? <ChannelCard key={f.id} channel={c} onClick={() => openChannel(f, recent, "Recent")} onMenu={() => channelMenu(c)} /> : null
            })}
          </Rail>
        )}
        {mine.length > 0 && (
          <Rail title="My List">
            {mine.map((m) => <PosterCard key={keyOf(m)} item={m} onClick={() => openSaved(m)} onMenu={() => vodMenu(m)} />)}
          </Rail>
        )}
        {newMovies.length > 0 && (
          <Rail title="Recently added movies" right={<button class="btn small" onClick={() => nav.tab("movies")}>All movies</button>}>
            {newMovies.map((m) => { const it = savedMovie(m); return <PosterCard key={m.id} item={it} onClick={() => openSaved(it)} onMenu={() => vodMenu(it)} /> })}
          </Rail>
        )}
        {newShows.length > 0 && (
          <Rail title="Recently updated shows" right={<button class="btn small" onClick={() => nav.tab("shows")}>All shows</button>}>
            {newShows.map((s) => { const it = savedShow(s); return <PosterCard key={s.id} item={it} onClick={() => openSaved(it)} onMenu={() => vodMenu(it)} /> })}
          </Rail>
        )}
        {!favs.length && !resume.length && !recent.length && (
          <div class="pad" style={{ marginTop: 30, color: "var(--mid)", lineHeight: 1.6 }}>
            Tip: open Live TV and pick a channel. Right-click a channel (or press and hold on iPhone) to add it to Favorites.
          </div>
        )}
      </div>
    </div>
  )
}

export async function resumeItem(item: SavedItem, pos: number) {
  if (item.kind === "EPISODE" && item.parent) {
    try {
      const d = await seriesDetails(item.parent)
      const all = d.seasons.flatMap((s) => d.episodes[s] ?? [])
      const i = all.findIndex((e) => e.id === item.id)
      if (i >= 0) {
        nav.play({ item, startAt: pos, episodes: all.slice(i).map((e) => savedEpisode(e, item.parent!, d.name, d.cover)) })
        return
      }
    } catch {
      /* fall back to the show page */
    }
    nav.push({ type: "show", id: item.parent })
    return
  }
  nav.play({ item, startAt: pos })
}

function Hero({ item, resume }: { item: SavedItem; resume?: { pos: number; dur: number } }) {
  const isMovie = item.kind === "MOVIE"
  const details = useAsync(() => (isMovie ? movieDetails(item.id) : Promise.resolve(null)), [item.id])
  const d = details.data
  const backdrop = d?.backdrop ?? d?.image ?? item.image
  const meta = d ? [d.year, d.duration, d.genre].filter(Boolean).join("  ·  ") : item.kind === "EPISODE" ? `${item.sub ?? ""} · ${item.label ?? ""}` : ""
  return (
    <div class="hero">
      <Img src={backdrop} />
      <div class="scrim-l" />
      <div class="scrim-b" />
      <div class="info">
        <div class="eyebrow">{resume ? "Continue watching" : "New on Couch TV"}</div>
        <h1>{item.kind === "EPISODE" ? item.sub ?? item.title : d?.name ?? item.title}</h1>
        {meta && <div class="meta">{meta}</div>}
        {d?.plot && <p>{d.plot}</p>}
        {resume && (
          <div class="resume">
            <div class="bar"><i style={{ width: `${(resume.pos / resume.dur) * 100}%` }} /></div>
            {Math.max(1, Math.round((resume.dur - resume.pos) / 60000))} min left
          </div>
        )}
        <div class="actions">
          <button class="btn primary" onClick={() => (resume ? resumeItem(item, resume.pos) : nav.play({ item }))}><Icon.play /> {resume ? "Resume" : "Play"}</button>
          <button class="btn" onClick={() => openSaved(item)}>Details</button>
        </div>
      </div>
    </div>
  )
}
