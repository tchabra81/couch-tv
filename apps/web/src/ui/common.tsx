import type { ComponentChildren, JSX } from "preact"
import { useEffect, useMemo, useRef, useState } from "preact/hooks"
import * as S from "../data/store"
import { cachedGuide, current, getGuide, onGuide, progress } from "../data/guide"
import { library } from "../data/library"
import type { LiveChannel, Movie, SavedItem, Section, Show } from "../data/types"
import { keyOf, savedChannel, savedMovie, savedShow } from "../data/types"
import { COMPACT_QUERY, isCompact } from "../data/platform"
import { Icon } from "./icons"
import { nav } from "./nav"
import { clean } from "../data/titles"
import { img, useArt, type Lookup } from "../data/tmdb"

export const AVATAR_COLORS = ["#C9303D", "#2F6FED", "#2E8B57", "#C26A1E", "#7A4FD0", "#1F8A8A", "#B8336A", "#5B7F2B"]

// ---------- hooks ----------

/** Re-renders when anything saved on this device changes (favorites, settings, a sync). */
export function useStore(): number {
  const [v, setV] = useState(S.storeVersion())
  useEffect(() => S.subscribe(() => setV(S.storeVersion())), [])
  return v
}

export function useCompact(): boolean {
  const [c, setC] = useState(isCompact())
  useEffect(() => {
    const m = window.matchMedia(COMPACT_QUERY)
    const fn = () => setC(m.matches)
    m.addEventListener("change", fn)
    return () => m.removeEventListener("change", fn)
  }, [])
  return c
}

/** Ticks every `ms` so clocks and progress bars move. */
export function useTick(ms = 30_000): number {
  const [n, setN] = useState(0)
  useEffect(() => {
    const t = window.setInterval(() => setN((x) => x + 1), ms)
    return () => window.clearInterval(t)
  }, [ms])
  return n
}

type Lib = "live" | "movies" | "series"
type LibType = { live: Section<LiveChannel>; movies: Section<Movie>; series: Section<Show> }

export function useLibrary<K extends Lib>(name: K): { data: LibType[K] | null; error: string | null; reload: () => void } {
  const now = name === "live" ? library.liveNow : name === "movies" ? library.moviesNow : library.seriesNow
  const [data, setData] = useState<LibType[K] | null>((now as LibType[K]) ?? null)
  const [error, setError] = useState<string | null>(null)
  const [nonce, setNonce] = useState(0)
  useEffect(() => {
    let live = true
    setError(null)
    library[name](nonce > 0)
      .then((d) => live && setData(d as LibType[K]))
      .catch((e: Error) => live && setError(e.message))
    return () => {
      live = false
    }
  }, [name, nonce])
  return { data, error, reload: () => setNonce((n) => n + 1) }
}

/** Fetches what's on for these channels and re-renders as each guide arrives. */
export function useGuides(ids: number[]): number {
  const [n, setN] = useState(0)
  const key = ids.join(",")
  useEffect(() => {
    const want = new Set(ids)
    const off = onGuide((id) => want.has(id) && setN((x) => x + 1))
    ids.forEach((id) => void getGuide(id).catch(() => {}))
    return off
  }, [key])
  return n
}

export function useAsync<T>(fn: () => Promise<T>, deps: unknown[]): { data: T | null; error: string | null; loading: boolean } {
  const [st, setSt] = useState<{ data: T | null; error: string | null; loading: boolean }>({ data: null, error: null, loading: true })
  useEffect(() => {
    let live = true
    setSt((s) => ({ ...s, loading: true, error: null }))
    fn().then((data) => live && setSt({ data, error: null, loading: false })).catch((e: Error) => live && setSt({ data: null, error: e.message, loading: false }))
    return () => {
      live = false
    }
  }, deps)
  return st
}

/** Starts drawing a long list a screenful at a time. */
export function useGrow(total: number, step = 60): [number, () => void] {
  // Lists that should start over are remounted with a new key; removing one item keeps your place.
  const [n, setN] = useState(step)
  return [Math.min(n, total), () => setN((x) => x + step)]
}

// ---------- little pieces ----------

export function Avatar({ profile, size = 34 }: { profile: S.Profile; size?: number }) {
  return (
    <span class="avatar" style={{ width: size, height: size, fontSize: size * 0.42, background: AVATAR_COLORS[profile.color % 8] }}>
      {profile.name.trim().charAt(0).toUpperCase() || "?"}
    </span>
  )
}

export function Loading({ text = "Loading…" }: { text?: string }) {
  return (
    <div class="center-state">
      <div class="inner">
        <div class="spinner" />
        <div>{text}</div>
      </div>
    </div>
  )
}

export function Problem({ text, onRetry }: { text: string; onRetry?: () => void }) {
  return (
    <div class="center-state">
      <div class="inner">
        <div style={{ fontSize: 17, color: "var(--text)", fontWeight: 700 }}>Something went wrong</div>
        <div>{text}</div>
        {onRetry && <button class="btn primary" onClick={onRetry}>Try again</button>}
      </div>
    </div>
  )
}

export function Empty({ title, text }: { title: string; text?: string }) {
  return (
    <div class="center-state">
      <div class="inner">
        <div style={{ fontSize: 18, color: "var(--text)", fontWeight: 700 }}>{title}</div>
        {text && <div>{text}</div>}
      </div>
    </div>
  )
}

export function Bar({ value }: { value: number }) {
  return (
    <div class="bar">
      <i style={{ width: `${Math.round(Math.max(0, Math.min(1, value)) * 100)}%` }} />
    </div>
  )
}

export function Rail({ title, children, right }: { title: string; children: ComponentChildren; right?: ComponentChildren }) {
  const ref = useRef<HTMLDivElement>(null)
  const scroll = (dir: number) => ref.current?.scrollBy({ left: dir * ref.current.clientWidth * 0.8, behavior: "smooth" })
  return (
    <section class="rail">
      <div style={{ display: "flex", alignItems: "center", gap: 8, paddingRight: "var(--pad)" }}>
        <h3 class="row-title" style={{ flex: 1, margin: 0 }}>{title}</h3>
        {right}
        <button class="icon-btn rail-arrow" onClick={() => scroll(-1)} aria-label="Scroll left"><Icon.back /></button>
        <button class="icon-btn rail-arrow" onClick={() => scroll(1)} aria-label="Scroll right"><Icon.next /></button>
      </div>
      <div class="rail-list" ref={ref} style={{ marginTop: 6 }}>{children}</div>
    </section>
  )
}

export const initials = (name: string) =>
  name.replace(/^[A-Z]{2,3}\s*[|:-]\s*/, "").split(/\s+/).filter(Boolean).slice(0, 2).map((w) => w[0]).join("").toUpperCase()

/** Logo for a channel, or its initials when the provider has none (or it fails to load). */
export function ChannelLogo({ name, src }: { name: string; src?: string | null }) {
  const [bad, setBad] = useState(false)
  if (!src || bad) return <span>{initials(name)}</span>
  return <img src={src} alt="" loading="lazy" onError={() => setBad(true)} />
}

/** backup: a second picture to try if the first one doesn't load. */
function Img({ src, backup, alt = "", class: cls, fallback }: { src?: string | null; backup?: string | null; alt?: string; class?: string; fallback?: ComponentChildren }) {
  const [bad, setBad] = useState<string[]>([])
  const pick = [src, backup].find((u) => u && !bad.includes(u))
  if (!pick) return <>{fallback ?? null}</>
  return <img class={cls} src={pick} alt={alt} loading="lazy" onError={() => setBad((b) => [...b, pick])} />
}
export { Img }

// ---------- cards ----------

type Click = JSX.MouseEventHandler<HTMLDivElement>

function onKeyActivate(fn: () => void) {
  return (e: KeyboardEvent) => {
    if (e.key === "Enter" || e.key === " ") {
      e.preventDefault()
      fn()
    }
  }
}

/** Right-click (computer) or long-press (phone) opens the item's menu. */
export function useMenuGesture(open?: () => void) {
  const timer = useRef<number | undefined>()
  if (!open) return {}
  return {
    onContextMenu: (e: MouseEvent) => {
      e.preventDefault()
      open()
    },
    onTouchStart: () => {
      timer.current = window.setTimeout(() => {
        timer.current = undefined
        open()
      }, 550)
    },
    onTouchEnd: (e: TouchEvent) => {
      if (timer.current === undefined) e.preventDefault()
      window.clearTimeout(timer.current)
    },
    onTouchMove: () => window.clearTimeout(timer.current),
  }
}

export function ChannelCard({ channel, onClick, onMenu }: { channel: LiveChannel; onClick: () => void; onMenu?: () => void }) {
  const now = current(cachedGuide(channel.id))
  const fav = S.isFavorite(`LIVE:${channel.id}`)
  return (
    <div class="card wide" tabIndex={0} onClick={onClick as unknown as Click} onKeyDown={onKeyActivate(onClick)} {...useMenuGesture(onMenu)}>
      <div class="logo-box"><ChannelLogo name={channel.name} src={channel.icon} /></div>
      <div class="caption">
        <b>{fav ? "★ " : ""}{channel.name}</b>
        <span>{now ? now.title : channel.num > 0 ? `Ch ${channel.num}` : "Live"}</span>
      </div>
      {now && <div class="progress"><i style={{ width: `${progress(now) * 100}%` }} /></div>}
    </div>
  )
}

export function SavedChannelCard({ item, onClick, onMenu }: { item: SavedItem; onClick: () => void; onMenu?: () => void }) {
  const id = Number(item.id)
  const now = current(cachedGuide(id))
  return (
    <div class="card wide" tabIndex={0} onClick={onClick as unknown as Click} onKeyDown={onKeyActivate(onClick)} {...useMenuGesture(onMenu)}>
      <div class="logo-box"><ChannelLogo name={item.title} src={item.image} /></div>
      <div class="caption">
        <b>{item.title}</b>
        <span>{now ? now.title : item.sub ?? "Live"}</span>
      </div>
      {now && <div class="progress"><i style={{ width: `${progress(now) * 100}%` }} /></div>}
    </div>
  )
}

/** The TMDB lookup for a saved movie or show. */
export function lookupOf(item: SavedItem): Lookup | null {
  if (item.kind === "MOVIE") return { kind: "movie", name: item.title, year: item.year, tmdb: item.tmdb }
  if (item.kind === "SERIES") return { kind: "tv", name: item.title, year: item.year, tmdb: item.tmdb }
  return null
}

export function PosterCard({ item, small, onClick, onMenu, rank }: { item: SavedItem; small?: boolean; onClick: () => void; onMenu?: () => void; rank?: number }) {
  const watched = S.isWatched(keyOf(item))
  const art = useArt(lookupOf(item))
  const c = clean(item.title)
  const card = (
    <div class={`card poster${small ? " small" : ""}`} tabIndex={0} onClick={onClick as unknown as Click} onKeyDown={onKeyActivate(onClick)} title={c.title} {...useMenuGesture(onMenu)}>
      <Img class="fill" src={img(art?.p) ?? item.image} backup={art?.p ? item.image : null} fallback={<div class="poster-title">{c.title}</div>} />
      {c.quality === "4K" && <span class="q-badge">4K</span>}
      {watched && <span class="check"><Icon.check /></span>}
    </div>
  )
  return (
    <div class={rank ? "ranked" : undefined}>
      {rank ? <div class="rank-wrap"><span class="rank-num" aria-hidden="true">{rank}</span>{card}</div> : card}
      {!small && <div class="poster-cap">{c.title}</div>}
    </div>
  )
}

export function ResumeCard({ item, pos, dur, next, dev, onClick, onMenu }: { item: SavedItem; pos: number; dur: number; next?: boolean; dev?: string; onClick: () => void; onMenu?: () => void }) {
  const left = Math.max(0, Math.round((dur - pos) / 60000))
  const art = useArt(item.kind === "MOVIE" ? lookupOf(item) : null)
  const where = dev && dev !== S.DEVICE ? ` · on ${dev === "TV" ? "TV" : dev}` : ""
  return (
    <div class="card wide" tabIndex={0} onClick={onClick as unknown as Click} onKeyDown={onKeyActivate(onClick)} {...useMenuGesture(onMenu)}>
      <Img class="fill" src={img(art?.b, "w780") ?? item.image} backup={art?.b ? item.image : null} fallback={<div class="logo-box"><span class="initials">{initials(item.sub ?? item.title)}</span></div>} />
      <div class="scrim" />
      {next && <span class="next-chip">NEXT</span>}
      <div class="caption">
        <b>{item.kind === "EPISODE" ? item.sub ?? item.title : clean(item.title).title}</b>
        <span>{item.kind === "EPISODE" ? `${item.label ?? ""} · ` : ""}{next ? item.title : left > 0 ? `${left} min left${where}` : "Almost done"}</span>
      </div>
      {!next && <div class="progress"><i style={{ width: `${(pos / Math.max(1, dur)) * 100}%` }} /></div>}
    </div>
  )
}

// ---------- actions shared by many screens ----------

export function channelMenu(c: LiveChannel | SavedItem, extra: { label: string; run: () => void }[] = []) {
  const item = "kind" in c ? c : savedChannel(c)
  const fav = S.isFavorite(keyOf(item))
  nav.sheet({
    title: item.title,
    items: [
      ...extra,
      { label: fav ? "Remove from Favorites" : "Add to Favorites", run: () => nav.toast(S.toggleFavorite(item) ? "Added to Favorites" : "Removed from Favorites") },
      ...(fav ? [{ label: "Reorder Favorites", run: () => nav.push({ type: "edit-favorites" }) }] : []),
      ...(!isCompact() && !S.oneStream() ? [{ label: "Watch in Multiview", run: () => nav.multiview([item]) }] : []),
      {
        label: "Hide this channel",
        run: () => {
          S.hideChannel(item)
          nav.toast("Hidden. Bring it back in Settings → Hidden channels.")
        },
      },
    ],
  })
}

export function vodMenu(item: SavedItem) {
  const key = keyOf(item)
  const fav = S.isFavorite(key)
  const watched = S.isWatched(key)
  const resume = S.progressOf(key)
  nav.sheet({
    title: item.title,
    items: [
      { label: fav ? "Remove from My List" : "Add to My List", run: () => nav.toast(S.toggleFavorite(item) ? "Added to My List" : "Removed from My List") },
      ...(item.kind === "MOVIE" && !watched ? [{ label: "Mark as watched", run: () => S.markWatched(key) }] : []),
      ...(resume ? [{ label: "Remove from Continue watching", run: () => S.removeProgress(key) }] : []),
    ],
  })
}

export function playChannel(c: LiveChannel, queue?: LiveChannel[], queueName?: string) {
  nav.play({ item: savedChannel(c), queue, queueName })
}

export function openSaved(item: SavedItem) {
  if (item.kind === "LIVE") nav.play({ item })
  else if (item.kind === "MOVIE") nav.push({ type: "movie", id: item.id, item })
  else if (item.kind === "SERIES") nav.push({ type: "show", id: item.id, item })
  else if (item.kind === "EPISODE" && item.parent) nav.push({ type: "show", id: item.parent })
}

export const movieItem = savedMovie
export const showItem = savedShow

export function useFiltered<T>(list: T[], query: string, name: (t: T) => string, limit = 60): T[] {
  return useMemo(() => {
    const q = query.trim().toLowerCase()
    if (!q) return []
    const words = q.split(/\s+/)
    const out: T[] = []
    for (const t of list) {
      const n = name(t).toLowerCase()
      if (words.every((w) => n.includes(w))) {
        out.push(t)
        if (out.length >= limit) break
      }
    }
    return out
  }, [list, query])
}
