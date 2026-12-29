export type Kind = "LIVE" | "MOVIE" | "SERIES" | "EPISODE"

export interface Account { server: string; username: string; password: string }

export interface AccountInfo {
  status: string
  expiresAt: number | null
  maxConnections: number
  activeConnections: number
}

export interface Category { id: string; name: string }

export interface LiveChannel { id: number; num: number; name: string; icon: string | null; categoryId: string; epgId: string | null }

export interface Movie { id: number; name: string; icon: string | null; categoryId: string; ext: string; rating: string | null; added: number; year: number; tmdb?: string | null }

export interface Show {
  id: number; name: string; cover: string | null; categoryId: string; rating: string | null; added: number
  plot: string | null; genre: string | null; year: string | null; backdrop: string | null; tmdb?: string | null
}

export interface Episode { id: string; season: number; number: number; title: string; ext: string; plot: string | null; image: string | null; durationSecs: number }

export interface EpgEntry { title: string; description: string; start: number; end: number }

export interface MovieDetails {
  name: string; plot: string | null; genre: string | null; year: string | null; duration: string | null; rating: string | null
  director: string | null; cast: string | null; image: string | null; backdrop: string | null; ext: string
  tmdb: string | null; trailer: string | null
}

export interface SeriesDetails {
  name: string; plot: string | null; genre: string | null; year: string | null; rating: string | null
  cover: string | null; backdrop: string | null; seasons: number[]; episodes: Record<number, Episode[]>
  tmdb: string | null; trailer: string | null
}

export const ALL = "*"
export const OTHER = "__other"

export class Section<T> {
  private byCategory = new Map<string, T[]>()
  constructor(public categories: Category[], public items: T[], categoryOf: (t: T) => string) {
    const known = new Set(categories.map((c) => c.id))
    for (const it of items) {
      // Titles in a category the provider didn't list (or none) still show up, under "Other".
      const c = known.has(categoryOf(it)) ? categoryOf(it) : OTHER
      let list = this.byCategory.get(c)
      if (!list) this.byCategory.set(c, (list = []))
      list.push(it)
    }
    const listed = categories.filter((c) => c.id !== OTHER && this.byCategory.has(c.id))
    if (this.byCategory.has(OTHER)) listed.push({ id: OTHER, name: listed.length ? "Other" : "All" })
    this.categories = listed
  }
  itemsFor(id: string): T[] {
    return id === ALL ? this.items : this.byCategory.get(id) ?? []
  }
}

/** A small, storable reference to something to favorite, resume or play. Same shape as the TV app's. */
export interface SavedItem {
  kind: Kind
  id: string
  title: string
  image?: string
  ext?: string
  parent?: string
  sub?: string
  label?: string
  /** Movies and shows: the year and TMDB id, when known, for pictures and details. */
  year?: number
  tmdb?: string
}

export const keyOf = (s: SavedItem) => `${s.kind}:${s.id}`

export const savedChannel = (c: LiveChannel): SavedItem => ({
  kind: "LIVE", id: String(c.id), title: c.name, image: c.icon ?? undefined, sub: c.num > 0 ? `Ch ${c.num}` : undefined,
})
export const savedMovie = (m: Movie): SavedItem => ({
  kind: "MOVIE", id: String(m.id), title: m.name, image: m.icon ?? undefined, ext: m.ext, parent: m.categoryId,
  year: m.year || undefined, tmdb: m.tmdb ?? undefined,
})
export const savedShow = (s: Show): SavedItem => ({
  kind: "SERIES", id: String(s.id), title: s.name, image: s.cover ?? undefined, parent: s.categoryId,
  year: Number(s.year) || undefined, tmdb: s.tmdb ?? undefined,
})

export function episodeLabel(e: Episode) {
  return e.season > 0 ? `S${e.season} E${e.number}` : `E${e.number}`
}

export const savedEpisode = (e: Episode, showId: string, showName: string, cover: string | null): SavedItem => ({
  kind: "EPISODE", id: e.id, title: e.title, image: e.image ?? cover ?? undefined, ext: e.ext, parent: showId, sub: showName, label: episodeLabel(e),
})
