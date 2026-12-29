// Posters, backdrops, cast, ratings and trailers from TMDB, through the Couch TV service (which holds
// the key). Lookups are batched and kept on this device, so each title is looked up once.
import { useEffect, useState } from "preact/hooks"
import { get as idbGet, set as idbSet } from "idb-keyval"
import { SYNC_URL } from "./sync"
import { clean, norm, titleKey } from "./titles"
import type { Movie, Show } from "./types"

export type TKind = "movie" | "tv"
export interface Brief { id: number; t: string; y?: number; p?: string; b?: string; r?: number; n?: number; o?: string; g?: number[] }
export interface Person { n: string; c: string; p?: string }
export interface Details extends Brief {
  tag?: string; gen?: string[]; rt?: number; logo?: string; cert?: string; cast?: Person[]; by?: string; col?: number; trailer?: string; seasons?: number
}

const BASE = SYNC_URL.replace(/\/$/, "")
const DAY = 86_400_000
export const img = (path: string | undefined, size = "w342") => (path ? `https://image.tmdb.org/t/p/${size}${path}` : undefined)

let version = 0
const listeners = new Set<() => void>()
const bump = () => {
  version++
  listeners.forEach((l) => l())
}

/** Re-renders when pictures arrive. */
export function useArtVersion(): number {
  const [, force] = useState(0)
  useEffect(() => {
    const l = () => force((n) => n + 1)
    listeners.add(l)
    return () => void listeners.delete(l)
  }, [])
  return version
}

// ---------- is TMDB set up? ----------

let enabled: boolean = (() => {
  try {
    return JSON.parse(localStorage.getItem("tmdb.ok") ?? "null")?.ok === true
  } catch {
    return false
  }
})()
export const tmdbOn = () => enabled

export async function checkTmdb(force = false): Promise<boolean> {
  let saved: { at: number; ok: boolean } | null = null
  try {
    saved = JSON.parse(localStorage.getItem("tmdb.ok") ?? "null")
  } catch {
    /* ask again */
  }
  if (!force && saved && Date.now() - saved.at < 6 * 3600_000) return (enabled = saved.ok)
  try {
    const r = await fetch(BASE + "/", { cache: "no-store" })
    const j = await r.json()
    enabled = j.tmdb === true
    localStorage.setItem("tmdb.ok", JSON.stringify({ at: Date.now(), ok: enabled }))
  } catch {
    enabled = saved?.ok ?? false
  }
  bump()
  return enabled
}

// ---------- matching titles to TMDB, in batches ----------

interface Entry { at: number; v: Brief | 0 }
const art = new Map<string, Entry>()
let loaded = false
const ready = idbGet("tmdb:art")
  .then((saved: Record<string, Entry> | undefined) => {
    if (saved) for (const [k, e] of Object.entries(saved)) if (!art.has(k)) art.set(k, e)
  })
  .catch(() => {})
  .finally(() => {
    loaded = true
    bump()
  })

let saveTimer: number | undefined
function persist() {
  window.clearTimeout(saveTimer)
  saveTimer = window.setTimeout(() => {
    const keep = [...art.entries()].sort((a, b) => b[1].at - a[1].at).slice(0, 9000)
    idbSet("tmdb:art", Object.fromEntries(keep)).catch(() => {})
  }, 3000)
}

// Titles the person picked by hand ("Wrong match?"), or turned off: kept on this device.
const picks: Record<string, number | 0> = (() => {
  try {
    return JSON.parse(localStorage.getItem("tmdb.picks") ?? "{}")
  } catch {
    return {}
  }
})()

export interface Lookup { kind: TKind; name: string; year?: number; tmdb?: string | null }

export function lookupKey(l: Lookup): string {
  const c = clean(l.name)
  return `${l.kind}|${titleKey(c.title, c.year || l.year || 0)}`
}

const queue = new Map<string, { kind: TKind; q: string; y?: number; id?: string }>()
let flushTimer: number | undefined
let running = 0

function schedule() {
  if (flushTimer !== undefined) return
  flushTimer = window.setTimeout(() => {
    flushTimer = undefined
    void flush()
  }, 120)
}

async function flush() {
  if (running >= 2 || !queue.size) return
  const first = queue.values().next().value!
  const batch = [...queue.entries()].filter(([, v]) => v.kind === first.kind).slice(0, 20)
  batch.forEach(([k]) => queue.delete(k))
  running++
  try {
    const res = await fetch(`${BASE}/tmdb/match?kind=${first.kind}`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ items: batch.map(([, v]) => ({ q: v.q, y: v.y, id: v.id })) }),
    })
    if (res.status === 503 || res.status === 502) {
      // The key was removed or is wrong: stop asking until the next check.
      const j = await res.json().catch(() => ({}))
      if (j.error === "nokey" || j.error === "key") {
        enabled = false
        localStorage.setItem("tmdb.ok", JSON.stringify({ at: Date.now(), ok: false }))
      }
      return
    }
    const j = (await res.json()) as { results?: (Brief | null)[] }
    const now = Date.now()
    batch.forEach(([k], i) => art.set(k, { at: now, v: j.results?.[i] ?? 0 }))
    persist()
    bump()
  } catch {
    // Offline: try these again later.
  } finally {
    running--
    if (queue.size) schedule()
  }
}

/** The TMDB match for a title, or null while it's being looked up (or when there isn't one). */
export function artFor(l: Lookup): Brief | null {
  if (!enabled) return null
  const k = lookupKey(l)
  if (k in picks && picks[k] === 0) return null
  const hit = art.get(k)
  if (hit && (hit.v || Date.now() - hit.at < 7 * DAY)) return hit.v || null
  if (!loaded) {
    void ready.then(() => !art.has(k) && artFor(l))
    return null
  }
  if (!queue.has(k)) {
    const c = clean(l.name)
    const pick = picks[k]
    queue.set(k, { kind: l.kind, q: c.title, y: c.year || l.year || undefined, id: pick ? String(pick) : l.tmdb ?? undefined })
    schedule()
  }
  return null
}

export const movieLookup = (m: Movie): Lookup => ({ kind: "movie", name: m.name, year: m.year, tmdb: m.tmdb })
export const showLookup = (s: Show): Lookup => ({ kind: "tv", name: s.name, year: Number(s.year) || 0, tmdb: s.tmdb })

/** React: the match for a title, re-rendering when it arrives. */
export function useArt(l: Lookup | null): Brief | null {
  useArtVersion()
  return l ? artFor(l) : null
}

/** "Wrong match?": use this TMDB entry for the title from now on, or 0 for none. */
export function pickMatch(l: Lookup, id: number | 0) {
  const k = lookupKey(l)
  picks[k] = id
  localStorage.setItem("tmdb.picks", JSON.stringify(picks))
  art.delete(k)
  persist()
  bump()
}

// ---------- details, lists ----------

const mem = new Map<string, Promise<unknown>>()
async function getJson<T>(path: string, keepMs: number): Promise<T> {
  const hit = mem.get(path)
  if (hit) return hit as Promise<T>
  const job = (async () => {
    const stored = (await idbGet(`tmdb:${path}`).catch(() => undefined)) as { at: number; v: T } | undefined
    if (stored && Date.now() - stored.at < keepMs) return stored.v
    try {
      const res = await fetch(BASE + path)
      if (!res.ok) throw new Error(String(res.status))
      const v = (await res.json()) as T
      idbSet(`tmdb:${path}`, { at: Date.now(), v }).catch(() => {})
      return v
    } catch (e) {
      if (stored) return stored.v
      throw e
    }
  })()
  mem.set(path, job)
  job.catch(() => mem.delete(path))
  return job
}

export const details = (kind: TKind, id: number) => getJson<Details>(`/tmdb/details?kind=${kind}&id=${id}`, 14 * DAY)
export const list = (kind: TKind, name: "trending" | "top_rated" | "popular") =>
  getJson<{ results: Brief[] }>(`/tmdb/list?kind=${kind}&list=${name}`, name === "trending" ? 12 * 3600_000 : 3 * DAY).then((r) => r.results ?? [])
export const similar = (kind: TKind, id: number) => getJson<{ results: Brief[] }>(`/tmdb/similar?kind=${kind}&id=${id}`, 14 * DAY).then((r) => r.results ?? [])
export const search = (kind: TKind, q: string) =>
  fetch(`${BASE}/tmdb/match?kind=${kind}`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ items: [{ q }], all: true }) })
    .then((r) => r.json())
    .then((j) => (j.options ?? j.results ?? []).filter(Boolean) as Brief[])

export const trailerUrl = (youtubeId: string) => `${BASE}/trailer?v=${encodeURIComponent(youtubeId)}`
export const youtubeUrl = (youtubeId: string) => `https://www.youtube.com/watch?v=${encodeURIComponent(youtubeId)}`

/** The YouTube video id in whatever the provider put in its trailer field. */
export function youtubeId(v: string | null | undefined): string | null {
  if (!v) return null
  const s = v.trim()
  if (/^[A-Za-z0-9_-]{11}$/.test(s)) return s
  const m = /(?:v=|youtu\.be\/|embed\/|shorts\/)([A-Za-z0-9_-]{11})/.exec(s)
  return m ? m[1] : null
}

// ---------- matching TMDB lists to what's in the library ----------

export function libraryIndex<T extends { name: string; tmdb?: string | null }>(items: T[], yearOf: (t: T) => number) {
  const byId = new Map<string, T>()
  const byTitle = new Map<string, T[]>()
  for (const it of items) {
    if (it.tmdb) byId.set(it.tmdb, it)
    const c = clean(it.name)
    const k = norm(c.title)
    const list = byTitle.get(k)
    if (list) list.push(it)
    else byTitle.set(k, [it])
  }
  return (b: Brief): T | null => {
    const hit = byId.get(String(b.id))
    if (hit) return hit
    const list = byTitle.get(norm(b.t))
    if (!list) return null
    const y = b.y ?? 0
    return list.find((it) => {
      const iy = clean(it.name).year || yearOf(it)
      return !y || !iy || Math.abs(iy - y) <= 1
    }) ?? null
  }
}
