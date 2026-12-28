// Applies the profile's choices to the provider's lists.
import * as S from "./store"
import type { Category, Kind, LiveChannel, Movie, Show } from "./types"
import { ALL, Section } from "./types"

export function ordered<T>(kind: Kind, s: Section<T>): Category[] {
  const cats = s.categories.filter((c) => c.id !== ALL && s.itemsFor(c.id).length > 0)
  const order = S.categoryOrder(kind)
  if (!order.length) return cats
  const pos = new Map(order.map((id, i) => [id, i]))
  return cats.map((c, i) => ({ c, i })).sort((a, b) => (pos.get(a.c.id) ?? order.length + a.i) - (pos.get(b.c.id) ?? order.length + b.i)).map((x) => x.c)
}

export function categories<T>(kind: Kind, s: Section<T>): Category[] {
  const hidden = new Set(S.hiddenCategories(kind))
  return ordered(kind, s).filter((c) => !hidden.has(c.id))
}

export function channels(s: Section<LiveChannel>, categoryId: string): LiveChannel[] {
  const hiddenIds = S.hiddenChannelIds()
  let list = s.itemsFor(categoryId)
  if (categoryId === ALL) {
    const hc = new Set(S.hiddenCategories("LIVE"))
    if (hc.size) list = list.filter((c) => !hc.has(c.categoryId))
  }
  return hiddenIds.size ? list.filter((c) => !hiddenIds.has(String(c.id))) : list
}

let shownAt = -1
let hiddenIdsNow = new Set<string>()
let hiddenCatsNow = new Set<string>()
export function isChannelShown(c: LiveChannel): boolean {
  if (shownAt !== S.storeVersion()) {
    shownAt = S.storeVersion()
    hiddenIdsNow = S.hiddenChannelIds()
    hiddenCatsNow = new Set(S.hiddenCategories("LIVE"))
  }
  return !hiddenIdsNow.has(String(c.id)) && !hiddenCatsNow.has(c.categoryId)
}

export function visible<T>(kind: Kind, s: Section<T>, categoryOf: (t: T) => string): T[] {
  const hidden = new Set(S.hiddenCategories(kind))
  return hidden.size ? s.items.filter((x) => !hidden.has(categoryOf(x))) : s.items
}

const ratingOf = (r: string | null) => (r ? Number(r) || -1 : -1)

export function sortMovies(list: Movie[]): Movie[] {
  const out = S.hideWatched("MOVIE") ? list.filter((m) => !S.isWatched(`MOVIE:${m.id}`)) : [...list]
  switch (S.sortMode("MOVIE")) {
    case "az": return out.sort((a, b) => a.name.localeCompare(b.name))
    case "rating": return out.sort((a, b) => ratingOf(b.rating) - ratingOf(a.rating))
    case "year": return out.sort((a, b) => b.year - a.year || b.added - a.added)
    default: return out.sort((a, b) => b.added - a.added)
  }
}

export function sortShows(list: Show[]): Show[] {
  const out = [...list]
  switch (S.sortMode("SERIES")) {
    case "az": return out.sort((a, b) => a.name.localeCompare(b.name))
    case "rating": return out.sort((a, b) => ratingOf(b.rating) - ratingOf(a.rating))
    case "year": return out.sort((a, b) => Number(b.year ?? 0) - Number(a.year ?? 0) || b.added - a.added)
    default: return out.sort((a, b) => b.added - a.added)
  }
}

export const SORT_NAMES: [S.SortMode, string][] = [["added", "Recently added"], ["az", "A to Z"], ["rating", "Top rated"], ["year", "Newest first"]]
export const sortName = (m: S.SortMode) => SORT_NAMES.find((x) => x[0] === m)?.[1] ?? "Recently added"
