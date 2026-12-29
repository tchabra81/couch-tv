import { useEffect, useState } from "preact/hooks"
import * as S from "../data/store"
import { movieDetails, seriesDetails } from "../data/library"
import type { Episode, SavedItem, SeriesDetails } from "../data/types"
import { episodeLabel, keyOf, savedEpisode } from "../data/types"
import { Img, Loading, Problem, lookupOf, useAsync, useCompact, useStore } from "../ui/common"
import * as T from "../data/tmdb"
import { clean, copiesOf, versionLabel } from "../data/titles"
import { library } from "../data/library"
import type { ComponentChildren } from "preact"
import { Icon } from "../ui/icons"
import { nav } from "../ui/nav"

const minutesLeft = (p: { pos: number; dur: number }) => Math.max(1, Math.round((p.dur - p.pos) / 60000))

const hm = (min?: number) => (min ? (min >= 60 ? `${Math.floor(min / 60)}h ${min % 60}m` : `${min}m`) : null)

/** TMDB's details for a title, when TMDB is set up and the title was matched. */
function useTmdb(kind: T.TKind, item: SavedItem | null) {
  const art = T.useArt(item ? lookupOf(item) : null)
  const det = useAsync(() => (art ? T.details(kind, art.id) : Promise.resolve(null)), [art?.id])
  return { art, td: det.data && !(det.data as { error?: string }).error ? det.data : null }
}

function wrongMatch(kind: T.TKind, item: SavedItem) {
  const l = lookupOf(item)
  if (!l) return
  const name = clean(item.title).title
  void T.search(kind, name)
    .then((opts) =>
      nav.sheet({
        title: "Which one is it?",
        message: `Pictures and details for “${name}”.`,
        items: [
          ...opts.slice(0, 7).map((o) => ({ label: `${o.t}${o.y ? ` (${o.y})` : ""}`, run: () => T.pickMatch(l, o.id) })),
          { label: "None of these: use the provider's info", run: () => T.pickMatch(l, 0) },
        ],
      }),
    )
    .catch(() => nav.toast("Couldn't reach TMDB"))
}

/** The trailer: plays on the page, with a way out to YouTube. */
export function TrailerView({ id, onClose }: { id: string; onClose: () => void }) {
  useEffect(() => {
    // Escape closes only the trailer, not the page under it.
    const key = (e: KeyboardEvent) => {
      if (e.key !== "Escape" && e.key !== "Backspace") return
      e.preventDefault()
      e.stopImmediatePropagation()
      onClose()
    }
    window.addEventListener("keydown", key, true)
    return () => window.removeEventListener("keydown", key, true)
  }, [])
  return (
    <div class="trailer" onClick={onClose}>
      <div class="frame" onClick={(e) => e.stopPropagation()}>
        <iframe src={T.trailerUrl(id)} allow="autoplay; encrypted-media; fullscreen; picture-in-picture" allowFullScreen referrerpolicy="strict-origin-when-cross-origin" title="Trailer" />
      </div>
      <div class="bar" onClick={(e) => e.stopPropagation()}>
        <a href={T.youtubeUrl(id)} target="_blank" rel="noreferrer">Open in YouTube ↗</a>
        <button class="btn small" onClick={onClose}><Icon.close /> Close</button>
      </div>
    </div>
  )
}

function Cast({ td }: { td: T.Details }) {
  if (!td.cast?.length) return null
  return (
    <div class="pad cast">
      <h3>Cast</h3>
      <div class="cast-row">
        {td.cast.slice(0, 10).map((p) => (
          <div key={p.n + p.c} class="person">
            <Img src={T.img(p.p, "w185")} fallback={<span class="tb">{p.n.split(" ").map((w) => w[0]).slice(0, 2).join("")}</span>} />
            <div><b>{p.n}</b><span>{p.c}</span></div>
          </div>
        ))}
      </div>
    </div>
  )
}

function Credit({ kind, item, on }: { kind: T.TKind; item: SavedItem; on: boolean }) {
  if (!T.tmdbOn()) return null
  return (
    <div class="pad credit">
      {on ? "Info and pictures from TMDB · " : "Not matched on TMDB · "}
      <button class="link" onClick={() => wrongMatch(kind, item)}>{on ? "Wrong match?" : "Find it"}</button>
    </div>
  )
}

function Title({ td, name }: { td: T.Details | null; name: string }): ComponentChildren {
  const [bad, setBad] = useState(false)
  if (td?.logo && !bad) return <img class="title-art" src={T.img(td.logo, "w500")} alt={name} onError={() => setBad(true)} />
  return <h1>{name}</h1>
}

export function MovieDetail({ id, item }: { id: string; item?: SavedItem }) {
  useStore()
  const compact = useCompact()
  const all = library.moviesNow?.items ?? []
  const movie = all.find((m) => String(m.id) === id)
  const copies = movie ? copiesOf(all, movie) : []
  const [pickId, setPickId] = useState(id)
  const { data: d, error } = useAsync(() => movieDetails(pickId), [pickId])
  const base: SavedItem = item ?? { kind: "MOVIE", id, title: d?.name ?? "Movie", image: d?.image ?? undefined, ext: d?.ext }
  const picked = copies.find((m) => String(m.id) === pickId)
  const saved: SavedItem = picked ? { ...base, id: pickId, ext: picked.ext, title: picked.name } : base
  const full: SavedItem = { ...saved, title: saved.title || d?.name || "Movie", ext: d?.ext ?? saved.ext, image: saved.image ?? d?.image ?? undefined }
  const { art, td } = useTmdb("movie", base)
  const [trailer, setTrailer] = useState<string | null>(null)
  const key = keyOf(full)
  const resume = S.progressOf(key)
  const fav = S.isFavorite(keyOf(base))
  const watched = S.isWatched(key)
  const c = clean(full.title)
  const trailerId = T.youtubeId(d?.trailer) ?? td?.trailer ?? null
  const year = td?.y ?? (c.year || d?.year)
  const meta = [year, td?.cert, hm(td?.rt) ?? d?.duration, (td?.gen ?? []).slice(0, 3).join(", ") || d?.genre, (td?.r ?? d?.rating) ? `★ ${td?.r ?? d?.rating}` : null].filter(Boolean)
  const backdrop = T.img(td?.b ?? art?.b, compact ? "w780" : "w1280") ?? d?.backdrop ?? d?.image ?? saved.image

  return (
    <div class="page">
      <button class="btn round back" onClick={nav.pop} aria-label="Back"><Icon.back /></button>
      {!d && !error && <Loading />}
      {error && !d && <Problem text={error} />}
      {d && (
        <>
          <div class="detail-hero">
            <Img src={backdrop} backup={td?.b ? d.backdrop ?? d.image : null} />
            <div class="scrim-l" />
            <div class="scrim-b" />
            <div class="info">
              <div class="eyebrow">Movie</div>
              <Title td={td} name={c.title} />
              <div class="meta badges">
                {meta.map((m, i) => <span key={i}>{m}</span>)}
                {c.quality && <span class="qtag">{c.quality}</span>}
                {c.hdr && <span class="qtag">HDR</span>}
                {watched && <span>✓ Watched</span>}
              </div>
              {td?.tag && <div class="tagline">{td.tag}</div>}
              {(td?.o ?? art?.o ?? d.plot) && <p>{td?.o ?? art?.o ?? d.plot}</p>}
              {!td && (d.director || d.cast) && <div class="people">{[d.director && `Director: ${d.director}`, d.cast && `Cast: ${d.cast}`].filter(Boolean).join("\n")}</div>}
              {td?.by && <div class="people">Director: {td.by}</div>}
              {resume && (
                <div class="resume" style={{ display: "flex", alignItems: "center", gap: 10, marginTop: 16, color: "var(--mid)", fontSize: 13 }}>
                  <div class="bar" style={{ width: 220 }}><i style={{ width: `${(resume.pos / resume.dur) * 100}%` }} /></div>
                  {minutesLeft(resume)} min left
                </div>
              )}
              <div class="actions">
                <button class="btn primary" onClick={() => nav.play({ item: full, startAt: resume?.pos })}><Icon.play /> {resume ? "Resume" : "Play"}</button>
                {resume && <button class="btn" onClick={() => nav.play({ item: full, startAt: 0 })}><Icon.restart /> Start over</button>}
                {trailerId && <button class="btn" onClick={() => setTrailer(trailerId)}><Icon.film /> Trailer</button>}
                <button class="btn" onClick={() => nav.toast(S.toggleFavorite(base) ? "Added to My List" : "Removed from My List")}>{fav ? <Icon.check /> : <Icon.plus />} My List</button>
                {!watched && <button class="btn" onClick={() => S.markWatched(key)}>Mark watched</button>}
              </div>
              {copies.length > 1 && (
                <div class="versions">
                  <span class="eyebrow-sm">VERSIONS · {copies.length}</span>
                  <div class="pills-wrap">
                    {copies.map((m) => <button key={m.id} class={`pill${String(m.id) === pickId ? " on" : ""}`} onClick={() => setPickId(String(m.id))}>{versionLabel(m)}</button>)}
                  </div>
                </div>
              )}
            </div>
          </div>
          {td && <Cast td={td} />}
          <Credit kind="movie" item={base} on={!!art} />
        </>
      )}
      {trailer && <TrailerView id={trailer} onClose={() => setTrailer(null)} />}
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
  const showItem: SavedItem = { kind: "SERIES", id, title: item?.title ?? d?.name ?? "Show", image: item?.image ?? d?.cover ?? undefined, parent: item?.parent, year: item?.year, tmdb: item?.tmdb ?? d?.tmdb ?? undefined }
  const { art, td } = useTmdb("tv", d || item ? showItem : null)
  const [trailer, setTrailer] = useState<string | null>(null)
  const trailerId = T.youtubeId(d?.trailer) ?? td?.trailer ?? null
  const c = clean(d?.name || showItem.title)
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
            <Img src={T.img(td?.b ?? art?.b, "w1280") ?? d.backdrop ?? d.cover ?? item?.image} backup={td?.b ? d.backdrop ?? d.cover : null} />
            <div class="scrim-l" />
            <div class="scrim-b" />
            <div class="info">
              <div class="eyebrow">Show</div>
              <Title td={td} name={c.title} />
              <div class="meta">{[td?.y ?? d.year, td?.cert, (td?.gen ?? []).slice(0, 3).join(", ") || d.genre, (td?.r ?? d.rating) ? `★ ${td?.r ?? d.rating}` : null, `${d.seasons.length} season${d.seasons.length === 1 ? "" : "s"}`].filter(Boolean).join("  ·  ")}</div>
              {td?.tag && <div class="tagline">{td.tag}</div>}
              {(td?.o ?? art?.o ?? d.plot) && <p>{td?.o ?? art?.o ?? d.plot}</p>}
              {td?.by && <div class="people">Created by {td.by}</div>}
              <div class="actions">
                {up && (
                  <button class="btn primary" onClick={() => playEp(up.ep, up.resume?.pos)}>
                    <Icon.play /> {up.resume ? `Resume ${episodeLabel(up.ep)}` : `Play ${episodeLabel(up.ep)}`}
                  </button>
                )}
                {trailerId && <button class="btn" onClick={() => setTrailer(trailerId)}><Icon.film /> Trailer</button>}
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
          {td && <Cast td={td} />}
          <Credit kind="tv" item={showItem} on={!!art} />
        </>
      )}
      {trailer && <TrailerView id={trailer} onClose={() => setTrailer(null)} />}
    </div>
  )
}
