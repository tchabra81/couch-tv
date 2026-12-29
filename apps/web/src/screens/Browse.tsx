import { useEffect, useMemo, useState } from "preact/hooks"
import * as S from "../data/store"
import * as A from "../data/arrange"
import { cachedMovieDetails, movieDetails } from "../data/library"
import type { Movie, SavedItem, Section, Show } from "../data/types"
import { keyOf, savedMovie, savedShow } from "../data/types"
import { Img, Loading, PosterCard, Problem, Rail, ResumeCard, openSaved, useCompact, useGrow, useLibrary, useStore, vodMenu } from "../ui/common"
import { Icon } from "../ui/icons"
import { nav } from "../ui/nav"
import { resumeItem } from "./Home"
import * as T from "../data/tmdb"
import { clean, oneEach } from "../data/titles"
import { lookupOf, useAsync } from "../ui/common"

type VodKind = "MOVIE" | "SERIES"

export function Browse({ kind }: { kind: VodKind }) {
  useStore()
  const lib = useLibrary(kind === "MOVIE" ? "movies" : "series")
  if (!lib.data && lib.error) return <Problem text={lib.error} onRetry={lib.reload} />
  if (!lib.data) return <Loading text={kind === "MOVIE" ? "Loading movies…" : "Loading shows…"} />
  return <BrowseBody kind={kind} s={lib.data as Section<Movie> | Section<Show>} />
}

export const toItem = (kind: VodKind, x: Movie | Show): SavedItem => (kind === "MOVIE" ? savedMovie(x as Movie) : savedShow(x as Show))

function prepared(kind: VodKind, list: (Movie | Show)[]): (Movie | Show)[] {
  let out = kind === "MOVIE" ? oneEach(A.sortMovies(list as Movie[])) : A.sortShows(list as Show[])
  if (S.hideWatched(kind)) {
    const watched = S.watchedSet()
    out = (out as (Movie | Show)[]).filter((x) => !watched.has(`${kind}:${x.id}`)) as typeof out
  }
  return out as (Movie | Show)[]
}

export function sortSheet(kind: VodKind) {
  const mode = S.sortMode(kind)
  nav.sheet({ title: "Sort by", items: A.SORT_NAMES.map(([m, name]) => ({ label: name, checked: m === mode, run: () => S.setSortMode(kind, m) })) })
}

export function Controls({ kind }: { kind: VodKind }) {
  const hide = S.hideWatched(kind)
  return (
    <div class="controls">
      <button class="btn small" onClick={() => sortSheet(kind)}>Sort: {A.sortName(S.sortMode(kind))} <Icon.down /></button>
      {kind === "MOVIE" && <button class="btn small" onClick={() => S.setHideWatched(kind, !hide)}>{hide ? "Watched: hidden" : "Watched: shown"}</button>}
      <button class="btn small" onClick={() => nav.push({ type: "edit-categories", kind })}>✎ Edit categories</button>
    </div>
  )
}

function BrowseBody({ kind, s }: { kind: VodKind; s: Section<Movie> | Section<Show> }) {
  const compact = useCompact()
  // Only what these rows depend on, so a resume point saved while playing doesn't rebuild them.
  const v = `${S.sortMode(kind)}|${S.hideWatched(kind)}|${S.hideWatched(kind) ? S.stamped("watched", []).t : 0}|${S.stamped("hiddenCats", {}).t}|${S.stamped("orderCats", {}).t}|${S.currentProfileId()}`
  const cats = useMemo(() => A.categories(kind, s as Section<Movie | Show>), [s, v])
  const [focus, setFocus] = useState<Movie | Show | null>(null)
  const [n, grow] = useGrow(cats.length, 8)
  const rows = useMemo(
    () => cats.slice(0, n).map((c) => ({ c, items: prepared(kind, (s as Section<Movie | Show>).itemsFor(c.id)) })).filter((r) => r.items.length),
    [cats, n, v],
  )
  const resume = S.continueWatching().filter((r) => (kind === "MOVIE" ? r.item.kind === "MOVIE" : r.item.kind === "EPISODE"))
  const mine = S.favoritesOf(kind)
  const head = focus ?? rows[0]?.items[0] ?? null
  const onScroll = (e: Event) => {
    const el = e.currentTarget as HTMLElement
    if (el.scrollTop + el.clientHeight > el.scrollHeight - 900) grow()
  }

  return (
    <div class="screen" onScroll={onScroll} style={compact ? { paddingTop: "calc(var(--safe-top) + 58px)" } : undefined}>
      {!compact && head && <BrowseHead kind={kind} raw={head} />}
      {compact && <div class="pad" style={{ marginTop: 6 }}><h1 class="h1 page-title">{kind === "MOVIE" ? "Movies" : "Shows"}</h1></div>}
      <div style={{ marginTop: compact ? 12 : 0 }}><Controls kind={kind} /></div>
      {resume.length > 0 && (
        <Rail title="Continue watching">
          {resume.map((r) => <ResumeCard key={keyOf(r.item)} item={r.item} pos={r.pos} dur={r.dur} next={r.next} dev={r.dev} onClick={() => resumeItem(r.item, r.pos)} onMenu={() => vodMenu(r.item)} />)}
        </Rail>
      )}
      {mine.length > 0 && (
        <Rail title="My List">
          {mine.map((m) => <PosterCard key={keyOf(m)} item={m} onClick={() => openSaved(m)} onMenu={() => vodMenu(m)} />)}
        </Rail>
      )}
      <SmartRows kind={kind} s={s} v={v} onFocus={compact ? undefined : setFocus} />
      {rows.map(({ c, items }) => (
        <Rail key={c.id} title={c.name} right={items.length > 40 ? <button class="btn small" onClick={() => nav.push({ type: "category", kind, id: c.id, name: c.name })}>See all {items.length}</button> : undefined}>
          {items.slice(0, 40).map((x) => {
            const it = toItem(kind, x)
            return (
              <div key={x.id} onMouseEnter={() => !compact && setFocus(x)} onFocusCapture={() => !compact && setFocus(x)}>
                <PosterCard item={it} onClick={() => openSaved(it)} onMenu={() => vodMenu(it)} />
              </div>
            )
          })}
        </Rail>
      ))}
      {rows.length === 0 && <div class="pad muted" style={{ marginTop: 40 }}>Nothing to show. Hidden categories and the "Watched" filter can hide everything; check ✎ Edit categories.</div>}
    </div>
  )
}

/** Popular this week, Top rated, Because you watched and New this week, made from what's in the library. */
function SmartRows({ kind, s, v, onFocus }: { kind: VodKind; s: Section<Movie> | Section<Show>; v: string; onFocus?: (x: Movie | Show) => void }) {
  T.useArtVersion()
  const tk: T.TKind = kind === "MOVIE" ? "movie" : "tv"
  const on = T.tmdbOn()
  const visible = useMemo(() => {
    const all = A.visible(kind, s as Section<Movie | Show>, (x) => x.categoryId)
    return kind === "MOVIE" ? oneEach(all as Movie[]) : all
  }, [s, v])
  const find = useMemo(() => T.libraryIndex(visible as (Movie | Show)[], (x) => (kind === "MOVIE" ? (x as Movie).year : Number((x as Show).year) || 0)), [visible])
  const trending = useAsync(() => (on ? T.list(tk, "trending") : Promise.resolve([])), [on, tk])
  const top = useAsync(() => (on ? T.list(tk, "top_rated") : Promise.resolve([])), [on, tk])
  // The most recent thing watched that TMDB knows, for "Because you watched".
  const recentKinds = kind === "MOVIE" ? ["MOVIE"] : ["EPISODE", "SERIES"]
  const lastSeen = S.continueWatching().find((r) => recentKinds.includes(r.item.kind))?.item
  const seed = lastSeen ? (lastSeen.kind === "EPISODE" ? { kind: "SERIES" as const, id: lastSeen.parent ?? "", title: lastSeen.sub ?? lastSeen.title } : lastSeen) : null
  const seedArt = seed ? T.artFor(lookupOf(seed as SavedItem) ?? { kind: tk, name: seed.title }) : null
  const like = useAsync(() => (on && seedArt ? T.similar(tk, seedArt.id) : Promise.resolve([])), [on, seedArt?.id])
  const pick = (list: T.Brief[] | null, n: number) => {
    const out: (Movie | Show)[] = []
    const seen = new Set<number>()
    for (const b of list ?? []) {
      const it = find(b)
      if (it && !seen.has(it.id)) {
        seen.add(it.id)
        out.push(it)
        if (out.length >= n) break
      }
    }
    return out
  }
  const weekAgo = Date.now() / 1000 - 7 * 86400
  const fresh = useMemo(() => [...visible].filter((x) => x.added > weekAgo).sort((a, b) => b.added - a.added).slice(0, 30), [visible])
  const popular = pick(trending.data, 10)
  const best = pick(top.data, 30)
  const similar = pick(like.data, 20).filter((x) => !seed || String(x.id) !== seed.id)
  const card = (x: Movie | Show, rank?: number) => {
    const it = toItem(kind, x)
    return (
      <div key={x.id} onMouseEnter={() => onFocus?.(x)} onFocusCapture={() => onFocus?.(x)}>
        <PosterCard item={it} rank={rank} onClick={() => openSaved(it)} onMenu={() => vodMenu(it)} />
      </div>
    )
  }
  return (
    <>
      {popular.length >= 3 && <Rail title="Popular this week · in your library">{popular.map((x, i) => card(x, i + 1))}</Rail>}
      {similar.length >= 3 && seed && <Rail title={`Because you watched ${clean(seed.title).title}`}>{similar.map((x) => card(x))}</Rail>}
      {best.length >= 3 && <Rail title="Top rated">{best.map((x) => card(x))}</Rail>}
      {fresh.length >= 3 && <Rail title="New this week">{fresh.map((x) => card(x))}</Rail>}
    </>
  )
}

function BrowseHead({ kind, raw }: { kind: VodKind; raw: Movie | Show }) {
  const [, setN] = useState(0)
  const item = toItem(kind, raw)
  const art = T.useArt(lookupOf(item))
  const show = kind === "SERIES" ? (raw as Show) : null
  const d = kind === "MOVIE" ? cachedMovieDetails(item.id) : null
  useEffect(() => {
    if (kind !== "MOVIE" || cachedMovieDetails(item.id)) return
    const t = window.setTimeout(() => void movieDetails(item.id).then(() => setN((x) => x + 1)).catch(() => {}), 250)
    return () => window.clearTimeout(t)
  }, [item.id])
  const c = clean(item.title)
  const rating = art?.r ?? (d?.rating ? Number(d.rating) : show?.rating ? Number(show.rating) : null)
  const meta = (d ? [c.year || d.year, d.duration, d.genre] : show ? [show.year, show.genre] : [c.year || null])
    .concat([rating ? `★ ${rating}` : null, c.quality === "4K" ? "4K" : null]).filter(Boolean).join("  ·  ")
  const plot = art?.o ?? d?.plot ?? show?.plot
  return (
    <div class="browse-head">
      <Img src={T.img(art?.b, "w1280") ?? d?.backdrop ?? show?.backdrop ?? item.image} backup={art?.b ? d?.backdrop ?? show?.backdrop ?? item.image : null} key={item.id + (art?.b ?? "")} />
      <div class="scrim-l" />
      <div class="scrim-b" />
      <div class="info">
        <div class="eyebrow">{kind === "MOVIE" ? "Movies" : "Shows"}</div>
        <h2>{c.title}</h2>
        {meta && <div class="meta">{meta}</div>}
        {plot && <p>{plot}</p>}
      </div>
    </div>
  )
}

/** Every title in one category, as a grid. */
export function CategoryPage({ kind, id, name }: { kind: VodKind; id: string; name: string }) {
  useStore()
  const lib = useLibrary(kind === "MOVIE" ? "movies" : "series")
  const items = useMemo(() => (lib.data ? prepared(kind, (lib.data as Section<Movie | Show>).itemsFor(id)) : []),
    [lib.data, S.sortMode(kind), S.hideWatched(kind), S.hideWatched(kind) ? S.stamped("watched", []).t : 0])
  const [n, grow] = useGrow(items.length, 120)
  const onScroll = (e: Event) => {
    const el = e.currentTarget as HTMLElement
    if (el.scrollTop + el.clientHeight > el.scrollHeight - 900) grow()
  }
  return (
    <div class="page" onScroll={onScroll}>
      <button class="btn round back" onClick={nav.pop} aria-label="Back"><Icon.back /></button>
      <div class="pad" style={{ paddingTop: "calc(var(--safe-top) + 80px)", display: "flex", alignItems: "baseline", gap: 12 }}>
        <h1 class="h1">{name}</h1>
        <span class="muted">{items.length} titles</span>
      </div>
      <div style={{ marginTop: 14 }}><Controls kind={kind} /></div>
      <div class="pad" style={{ display: "grid", gridTemplateColumns: "repeat(auto-fill, minmax(140px, 1fr))", gap: 18, marginTop: 20, paddingBottom: 40 }}>
        {items.slice(0, n).map((x) => {
          const it = toItem(kind, x)
          return <PosterCard key={x.id} item={it} onClick={() => openSaved(it)} onMenu={() => vodMenu(it)} />
        })}
      </div>
    </div>
  )
}
