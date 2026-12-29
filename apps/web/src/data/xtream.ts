import type { Account, AccountInfo, Category, EpgEntry, Episode, LiveChannel, Movie, MovieDetails, SeriesDetails, Show } from "./types"
import { Section } from "./types"
import { demoFetch, isDemo } from "./demo"

export class AuthError extends Error {}

export function normalizeServer(input: string): string {
  let s = input.trim()
  if (!s) return s
  if (!/^https?:\/\//i.test(s)) s = "http://" + s
  s = s.replace(/\/+$/, "")
  s = s.replace(/\/(player_api\.php|get\.php).*$/i, "")
  return s
}

const enc = encodeURIComponent

function apiUrl(acc: Account, action?: string, params: Record<string, string | number> = {}): string {
  let u = `${acc.server}/player_api.php?username=${enc(acc.username)}&password=${enc(acc.password)}`
  if (action) u += `&action=${action}`
  for (const [k, v] of Object.entries(params)) u += `&${k}=${enc(String(v))}`
  return u
}

async function getJson(acc: Account, url: string, timeoutMs = 45_000): Promise<unknown> {
  if (isDemo(acc)) return demoFetch(url)
  const ctrl = new AbortController()
  const timer = setTimeout(() => ctrl.abort(), timeoutMs)
  try {
    const res = await fetch(url, { signal: ctrl.signal, headers: { Accept: "application/json" } })
    if (res.status === 401 || res.status === 403) throw new AuthError("The provider turned down this username or password.")
    if (!res.ok) throw new Error(`The provider answered with an error (${res.status}).`)
    const text = await res.text()
    if (!text.trim()) return null
    return JSON.parse(text)
  } catch (e) {
    if ((e as Error).name === "AbortError") throw new Error("The provider took too long to answer.")
    if (e instanceof AuthError) throw e
    if (e instanceof SyntaxError) throw new Error("The provider sent something that isn't a channel list.")
    if ((e as Error).message?.startsWith("The provider")) throw e
    throw new Error("Couldn't reach the provider. Check the server address and your internet connection.")
  } finally {
    clearTimeout(timer)
  }
}

const str = (v: unknown): string | null => {
  if (v === null || v === undefined) return null
  const s = String(v).trim()
  return s === "" || s === "null" ? null : s
}

const num = (v: unknown): number => {
  const n = Number(v)
  return Number.isFinite(n) ? n : 0
}

const http = (v: unknown): string | null => {
  const s = str(v)
  return s && (/^https?:\/\//.test(s) || s.startsWith("data:image")) ? s : null
}

const tmdbId = (v: unknown): string | null => {
  const s = str(v)
  return s && /^\d{1,9}$/.test(s) && s !== "0" ? s : null
}
const rating = (v: unknown): string | null => {
  const s = str(v)
  return s && s !== "0" && s !== "0.0" ? s : null
}

export async function login(acc: Account): Promise<AccountInfo> {
  const data = (await getJson(acc, apiUrl(acc), 20_000)) as Record<string, unknown> | null
  const u = (data?.user_info ?? null) as Record<string, unknown> | null
  if (!u || String(u.auth) === "0") throw new AuthError("The provider turned down this username or password.")
  const status = str(u.status) ?? "Active"
  if (/expired|banned|disabled/i.test(status)) throw new AuthError(`This account is ${status.toLowerCase()}.`)
  return {
    status,
    expiresAt: num(u.exp_date) || null,
    maxConnections: num(u.max_connections),
    activeConnections: num(u.active_cons),
  }
}

function categories(raw: unknown): Category[] {
  return Array.isArray(raw)
    ? raw.map((c) => ({ id: String(c.category_id ?? ""), name: (str(c.category_name) ?? "Untitled") }))
    : []
}

export async function loadLive(acc: Account): Promise<Section<LiveChannel>> {
  const [cats, streams] = await Promise.all([
    getJson(acc, apiUrl(acc, "get_live_categories")),
    getJson(acc, apiUrl(acc, "get_live_streams"), 120_000),
  ])
  const items: LiveChannel[] = Array.isArray(streams)
    ? streams.map((m) => ({
        id: num(m.stream_id), num: num(m.num), name: str(m.name) ?? `Channel ${m.stream_id}`, icon: http(m.stream_icon),
        categoryId: String(m.category_id ?? ""), epgId: str(m.epg_channel_id),
      })).filter((c) => c.id > 0)
    : []
  return new Section(categories(cats), items, (c) => c.categoryId)
}

const YEAR_IN_NAME = /[(\[ -](19[3-9]\d|20[0-4]\d)[)\]]?\s*$/

function yearOf(y: unknown, date: unknown, name: string): number {
  const a = Number(String(y ?? "").slice(0, 4))
  if (a >= 1900 && a <= 2100) return a
  const b = Number(String(date ?? "").slice(0, 4))
  if (b >= 1900 && b <= 2100) return b
  const m = YEAR_IN_NAME.exec(name)
  return m ? Number(m[1]) : 0
}

export async function loadMovies(acc: Account): Promise<Section<Movie>> {
  const [cats, streams] = await Promise.all([
    getJson(acc, apiUrl(acc, "get_vod_categories")),
    getJson(acc, apiUrl(acc, "get_vod_streams"), 120_000),
  ])
  const items: Movie[] = Array.isArray(streams)
    ? streams.map((m) => {
        const name = str(m.name) ?? `Movie ${m.stream_id}`
        return {
          id: num(m.stream_id), name, icon: http(m.stream_icon), categoryId: String(m.category_id ?? ""),
          ext: str(m.container_extension) ?? "mp4", rating: rating(m.rating), added: num(m.added),
          year: yearOf(m.year, m.releaseDate ?? m.release_date, name),
          tmdb: tmdbId(m.tmdb ?? m.tmdb_id),
        }
      }).filter((m) => m.id > 0)
    : []
  return new Section(categories(cats), items, (m) => m.categoryId)
}

export async function loadSeries(acc: Account): Promise<Section<Show>> {
  const [cats, list] = await Promise.all([
    getJson(acc, apiUrl(acc, "get_series_categories")),
    getJson(acc, apiUrl(acc, "get_series"), 120_000),
  ])
  const items: Show[] = Array.isArray(list)
    ? list.map((m) => {
        const backdrop = Array.isArray(m.backdrop_path) ? m.backdrop_path[0] : m.backdrop_path
        return {
          id: num(m.series_id), name: str(m.name) ?? `Show ${m.series_id}`, cover: http(m.cover), categoryId: String(m.category_id ?? ""),
          rating: rating(m.rating), added: num(m.last_modified), plot: str(m.plot), genre: str(m.genre),
          year: (str(m.releaseDate ?? m.release_date) ?? "").slice(0, 4) || null, backdrop: http(backdrop),
          tmdb: tmdbId(m.tmdb ?? m.tmdb_id),
        }
      }).filter((s) => s.id > 0)
    : []
  return new Section(categories(cats), items, (s) => s.categoryId)
}

function b64(s: unknown): string {
  const v = str(s)
  if (!v) return ""
  if (!/^[A-Za-z0-9+/=\s]+$/.test(v) || v.length % 4 !== 0) return v
  try {
    const bin = atob(v)
    const bytes = Uint8Array.from(bin, (c) => c.charCodeAt(0))
    return new TextDecoder().decode(bytes)
  } catch {
    return v
  }
}

function epgTime(ts: unknown, text: unknown): number {
  const n = num(ts)
  if (n > 0) return n
  const s = str(text)
  if (!s) return 0
  const t = Date.parse(s.replace(" ", "T") + "Z")
  return Number.isFinite(t) ? Math.floor(t / 1000) : 0
}

export async function shortEpg(acc: Account, streamId: number, limit = 8): Promise<EpgEntry[]> {
  const data = (await getJson(acc, apiUrl(acc, "get_short_epg", { stream_id: streamId, limit }), 20_000)) as { epg_listings?: unknown[] } | null
  const list = Array.isArray(data?.epg_listings) ? data!.epg_listings : []
  return list
    .map((e) => {
      const o = e as Record<string, unknown>
      return {
        title: b64(o.title) || "Untitled",
        description: b64(o.description),
        start: epgTime(o.start_timestamp, o.start),
        end: epgTime(o.stop_timestamp, o.end ?? o.stop),
      }
    })
    .filter((e) => e.end > e.start)
    .sort((a, b) => a.start - b.start)
}

export async function movieDetails(acc: Account, id: string): Promise<MovieDetails> {
  const data = (await getJson(acc, apiUrl(acc, "get_vod_info", { vod_id: id }))) as Record<string, any> | null
  const info = (data?.info ?? {}) as Record<string, unknown>
  const md = (data?.movie_data ?? {}) as Record<string, unknown>
  const backdrops = info.backdrop_path
  const backdrop = Array.isArray(backdrops) ? backdrops[0] : backdrops
  return {
    name: str(md.name) ?? str(info.name) ?? "",
    plot: str(info.plot) ?? str(info.description),
    genre: str(info.genre),
    year: (str(info.releasedate) ?? str(info.release_date) ?? "").slice(0, 4) || null,
    duration: str(info.duration),
    rating: rating(info.rating),
    director: str(info.director),
    cast: str(info.cast) ?? str(info.actors),
    image: http(info.movie_image) ?? http(info.cover_big),
    backdrop: http(backdrop),
    ext: str(md.container_extension) ?? "mp4",
    tmdb: tmdbId(info.tmdb_id ?? info.tmdb),
    trailer: str(info.youtube_trailer) ?? str(info.trailer),
  }
}

export async function seriesDetails(acc: Account, id: string): Promise<SeriesDetails> {
  const data = (await getJson(acc, apiUrl(acc, "get_series_info", { series_id: id }))) as Record<string, any> | null
  const info = (data?.info ?? {}) as Record<string, unknown>
  const episodes: Record<number, Episode[]> = {}
  const add = (o: Record<string, any>, seasonHint: number) => {
    const season = num(o.season) || seasonHint
    const ep: Episode = {
      id: String(o.id ?? ""),
      season,
      number: num(o.episode_num),
      title: str(o.title) ?? `Episode ${o.episode_num}`,
      ext: str(o.container_extension) ?? "mp4",
      plot: str(o.info?.plot),
      image: http(o.info?.movie_image),
      durationSecs: num(o.info?.duration_secs),
    }
    if (!ep.id) return
    ;(episodes[season] ??= []).push(ep)
  }
  const raw = data?.episodes
  if (Array.isArray(raw)) {
    raw.forEach((list, i) => Array.isArray(list) && list.forEach((o) => add(o, i + 1)))
  } else if (raw && typeof raw === "object") {
    for (const [season, list] of Object.entries(raw)) if (Array.isArray(list)) list.forEach((o) => add(o, Number(season) || 0))
  }
  for (const list of Object.values(episodes)) list.sort((a, b) => a.number - b.number)
  const backdrops = info.backdrop_path
  return {
    name: str(info.name) ?? "",
    plot: str(info.plot),
    genre: str(info.genre),
    year: (str(info.releaseDate) ?? str(info.release_date) ?? "").slice(0, 4) || null,
    rating: rating(info.rating),
    cover: http(info.cover),
    backdrop: http(Array.isArray(backdrops) ? backdrops[0] : backdrops),
    seasons: Object.keys(episodes).map(Number).sort((a, b) => a - b),
    episodes,
    tmdb: tmdbId(info.tmdb ?? info.tmdb_id),
    trailer: str(info.youtube_trailer) ?? str(info.trailer),
  }
}

export const liveUrl = (acc: Account, id: number | string, ext: string) => `${acc.server}/live/${enc(acc.username)}/${enc(acc.password)}/${id}.${ext}`
export const movieUrl = (acc: Account, id: string, ext: string) => `${acc.server}/movie/${enc(acc.username)}/${enc(acc.password)}/${id}.${ext}`
export const episodeUrl = (acc: Account, id: string, ext: string) => `${acc.server}/series/${enc(acc.username)}/${enc(acc.password)}/${id}.${ext}`

export const isDemoAccount = isDemo
