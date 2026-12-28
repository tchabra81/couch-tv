// The provider's channel, movie and show lists: downloaded once, kept for 12 hours.
import { get as idbGet, set as idbSet, del as idbDel } from "idb-keyval"
import * as X from "./xtream"
import { account } from "./store"
import type { Category, LiveChannel, Movie, Show } from "./types"
import { Section } from "./types"

const TTL = 12 * 60 * 60 * 1000

type Cached<T> = { at: number; who: string; categories: Category[]; items: T[] }

const sections: { live?: Section<LiveChannel>; movies?: Section<Movie>; series?: Section<Show> } = {}
const pending: Record<string, Promise<unknown> | undefined> = {}

function who(): string {
  const a = account.get()
  return a ? `${a.server}|${a.username}` : ""
}

async function load<T>(
  name: "live" | "movies" | "series",
  fetcher: () => Promise<Section<T>>,
  categoryOf: (t: T) => string,
  force: boolean,
): Promise<Section<T>> {
  const mem = sections[name] as Section<T> | undefined
  if (mem && !force) return mem
  if (pending[name] && !force) return pending[name] as Promise<Section<T>>
  const job = (async () => {
    if (!force) {
      try {
        const c = (await idbGet(`list:${name}`)) as Cached<T> | undefined
        if (c && c.who === who() && Date.now() - c.at < TTL) {
          const s = new Section(c.categories, c.items, categoryOf)
          ;(sections as Record<string, unknown>)[name] = s
          return s
        }
      } catch {
        // No cache: download below.
      }
    }
    const s = await fetcher()
    ;(sections as Record<string, unknown>)[name] = s
    idbSet(`list:${name}`, { at: Date.now(), who: who(), categories: s.categories, items: s.items }).catch(() => {})
    return s
  })()
  pending[name] = job
  try {
    return await job
  } finally {
    pending[name] = undefined
  }
}

const acc = () => {
  const a = account.get()
  if (!a) throw new X.AuthError("You're signed out.")
  return a
}

export const library = {
  live: (force = false) => load("live", () => X.loadLive(acc()), (c: LiveChannel) => c.categoryId, force),
  movies: (force = false) => load("movies", () => X.loadMovies(acc()), (m: Movie) => m.categoryId, force),
  series: (force = false) => load("series", () => X.loadSeries(acc()), (s: Show) => s.categoryId, force),
  get liveNow() { return sections.live },
  get moviesNow() { return sections.movies },
  get seriesNow() { return sections.series },
  async clear() {
    delete sections.live
    delete sections.movies
    delete sections.series
    await Promise.all(["live", "movies", "series"].map((n) => idbDel(`list:${n}`).catch(() => {})))
  },
}

// ---- details, cached in memory ----

const movieInfo = new Map<string, Awaited<ReturnType<typeof X.movieDetails>>>()
const seriesInfo = new Map<string, Awaited<ReturnType<typeof X.seriesDetails>>>()

export async function movieDetails(id: string) {
  const hit = movieInfo.get(id)
  if (hit) return hit
  const d = await X.movieDetails(acc(), id)
  movieInfo.set(id, d)
  return d
}

export async function seriesDetails(id: string) {
  const hit = seriesInfo.get(id)
  if (hit) return hit
  const d = await X.seriesDetails(acc(), id)
  seriesInfo.set(id, d)
  return d
}

export const cachedMovieDetails = (id: string) => movieInfo.get(id)
export const cachedSeriesDetails = (id: string) => seriesInfo.get(id)
