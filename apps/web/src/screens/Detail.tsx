import { useEffect, useState } from "preact/hooks"
import * as S from "../data/store"
import { movieDetails, seriesDetails } from "../data/library"
import type { Episode, SavedItem, SeriesDetails } from "../data/types"
import { episodeLabel, keyOf, savedEpisode } from "../data/types"
import { Img, Loading, Problem, useAsync, useStore } from "../ui/common"
import { Icon } from "../ui/icons"
import { nav } from "../ui/nav"

const minutesLeft = (p: { pos: number; dur: number }) => Math.max(1, Math.round((p.dur - p.pos) / 60000))

export function MovieDetail({ id, item }: { id: string; item?: SavedItem }) {
  useStore()
  const { data: d, error } = useAsync(() => movieDetails(id), [id])
  const saved: SavedItem = item ?? { kind: "MOVIE", id, title: d?.name ?? "Movie", image: d?.image ?? undefined, ext: d?.ext }
  const full: SavedItem = { ...saved, title: d?.name ?? saved.title, ext: d?.ext ?? saved.ext, image: saved.image ?? d?.image ?? undefined }
  const key = keyOf(full)
  const resume = S.progressOf(key)
  const fav = S.isFavorite(key)
  const watched = S.isWatched(key)

  return (
    <div class="page">
      <button class="btn round back" onClick={nav.pop} aria-label="Back"><Icon.back /></button>
      {!d && !error && <Loading />}
      {error && !d && <Problem text={error} />}
      {d && (
        <div class="detail-hero">
          <Img src={d.backdrop ?? d.image ?? saved.image} />
          <div class="scrim-l" />
          <div class="scrim-b" />
          <div class="info">
            <div class="eyebrow">Movie</div>
            <h1>{d.name}</h1>
            <div class="meta">{[d.year, d.duration, d.genre, d.rating ? `★ ${d.rating}` : null].filter(Boolean).join("  ·  ")}{watched ? "  ·  ✓ Watched" : ""}</div>
            {d.plot && <p>{d.plot}</p>}
            {(d.director || d.cast) && <div class="people">{[d.director && `Director: ${d.director}`, d.cast && `Cast: ${d.cast}`].filter(Boolean).join("\n")}</div>}
            {resume && (
              <div class="resume" style={{ display: "flex", alignItems: "center", gap: 10, marginTop: 16, color: "var(--mid)", fontSize: 13 }}>
                <div class="bar" style={{ width: 220 }}><i style={{ width: `${(resume.pos / resume.dur) * 100}%` }} /></div>
                {minutesLeft(resume)} min left
              </div>
            )}
            <div class="actions">
              <button class="btn primary" onClick={() => nav.play({ item: full, startAt: resume?.pos })}><Icon.play /> {resume ? "Resume" : "Play"}</button>
              {resume && <button class="btn" onClick={() => nav.play({ item: full, startAt: 0 })}><Icon.restart /> Start over</button>}
              <button class="btn" onClick={() => nav.toast(S.toggleFavorite(full) ? "Added to My List" : "Removed from My List")}>{fav ? <Icon.check /> : <Icon.plus />} My List</button>
              {!watched && <button class="btn" onClick={() => S.markWatched(key)}>Mark watched</button>}
            </div>
          </div>
        </div>
      )}
    </div>
  )
}

/** Picks what "Play" should start: the episode in progress, else the first one not watched yet. */
function nextUp(d: SeriesDetails, showId: string): { ep: Episode; resume: { pos: number; dur: number } | null } | null {
  const all = d.seasons.flatMap((s) => d.episodes[s] ?? [])
  if (!all.length) return null
  let best: { ep: Episode; t: number; resume: { pos: number; dur: number } } | null = null
  const map = S.progressMap()
  for (const ep of all) {
    const p = map[`EPISODE:${ep.id}`]
    if (p && !p.del && p.dur && (!best || p.t > best.t)) best = { ep, t: p.t, resume: { pos: p.pos ?? 0, dur: p.dur } }
  }
  if (best) return best
  const watched = new Set(S.getField<string[]>("watched", []))
  let lastWatched = -1
  all.forEach((e, i) => watched.has(`EPISODE:${e.id}`) && (lastWatched = i))
  void showId
  return { ep: all[Math.min(all.length - 1, lastWatched + 1)], resume: null }
}

export function ShowDetail({ id, item }: { id: string; item?: SavedItem }) {
  useStore()
  const { data: d, error } = useAsync(() => seriesDetails(id), [id])
  const [season, setSeason] = useState<number | null>(null)
  const up = d ? nextUp(d, id) : null
  useEffect(() => {
    if (d && season === null) setSeason(up?.ep.season ?? d.seasons[0] ?? 1)
  }, [d])
  const showItem: SavedItem = { kind: "SERIES", id, title: d?.name ?? item?.title ?? "Show", image: item?.image ?? d?.cover ?? undefined, parent: item?.parent }
  const fav = S.isFavorite(keyOf(showItem))
  const eps = d && season !== null ? d.episodes[season] ?? [] : []
  const cover = d?.cover ?? item?.image ?? null
  const asItems = (list: Episode[]) => list.map((e) => savedEpisode(e, id, d?.name ?? showItem.title, cover))
  const playEp = (e: Episode, startAt?: number) => {
    const seasonEps = d!.episodes[e.season] ?? []
    const later = d!.seasons.filter((s) => s > e.season).flatMap((s) => d!.episodes[s] ?? [])
    nav.play({ item: savedEpisode(e, id, d!.name, cover), episodes: asItems([...seasonEps, ...later]), startAt })
  }

  return (
    <div class="page">
      <button class="btn round back" onClick={nav.pop} aria-label="Back"><Icon.back /></button>
      {!d && !error && <Loading />}
      {error && !d && <Problem text={error} />}
      {d && (
        <>
          <div class="detail-hero" style={{ minHeight: 470 }}>
            <Img src={d.backdrop ?? d.cover ?? item?.image} />
            <div class="scrim-l" />
            <div class="scrim-b" />
            <div class="info">
              <div class="eyebrow">Show</div>
              <h1>{d.name}</h1>
              <div class="meta">{[d.year, d.genre, d.rating ? `★ ${d.rating}` : null, `${d.seasons.length} season${d.seasons.length === 1 ? "" : "s"}`].filter(Boolean).join("  ·  ")}</div>
              {d.plot && <p>{d.plot}</p>}
              <div class="actions">
                {up && (
                  <button class="btn primary" onClick={() => playEp(up.ep, up.resume?.pos)}>
                    <Icon.play /> {up.resume ? `Resume ${episodeLabel(up.ep)}` : `Play ${episodeLabel(up.ep)}`}
                  </button>
                )}
                <button class="btn" onClick={() => nav.toast(S.toggleFavorite(showItem) ? "Added to My List" : "Removed from My List")}>{fav ? <Icon.check /> : <Icon.plus />} My List</button>
              </div>
            </div>
          </div>
          {d.seasons.length > 1 && (
            <div class="pills" style={{ marginTop: 6 }}>
              {d.seasons.map((s) => (
                <button key={s} class={`pill${s === season ? " on" : ""}`} onClick={() => setSeason(s)}>{s > 0 ? `Season ${s}` : "Specials"}</button>
              ))}
            </div>
          )}
          <div class="episodes" style={{ marginTop: 12 }}>
            {eps.map((e) => {
              const p = S.progressOf(`EPISODE:${e.id}`)
              const done = S.isWatched(`EPISODE:${e.id}`)
              return (
                <div class="episode" key={e.id} onClick={() => playEp(e, p?.pos)} tabIndex={0} onKeyDown={(k) => k.key === "Enter" && playEp(e, p?.pos)}>
                  <div class="card">
                    <Img class="fill" src={e.image ?? d.backdrop ?? cover} />
                    {done && <span class="check"><Icon.check /></span>}
                    {p && <div class="progress"><i style={{ width: `${(p.pos / p.dur) * 100}%` }} /></div>}
                  </div>
                  <b>{episodeLabel(e)} · {e.title}</b>
                  <span>{e.durationSecs ? `${Math.round(e.durationSecs / 60)} min` : ""}{p ? ` · ${minutesLeft(p)} min left` : ""}</span>
                </div>
              )
            })}
            {eps.length === 0 && <div class="muted">No episodes in this season.</div>}
          </div>
        </>
      )}
    </div>
  )
}
