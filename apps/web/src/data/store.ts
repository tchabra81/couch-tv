// Everything the app remembers on this device. Per-profile fields carry the time they last
// changed, so sync can keep the newest version from any device.
import type { Account, Kind, SavedItem } from "./types"
import { keyOf } from "./types"
import { isIOS } from "./platform"

/** Which kind of device this is, shown as "Continue from the TV". */
export const DEVICE = isIOS() ? "iPhone" : "PC"

/** t: when this profile was added or last renamed or recolored, for sync. */
export interface Profile { id: string; name: string; color: number; t?: number }
export interface Stamped<T> { t: number; v: T }
/** next: the episode after one that was finished, waiting to be started. dev: where it was last watched. */
export interface Progress { t: number; pos?: number; dur?: number; item?: SavedItem; del?: boolean; next?: boolean; dev?: string }

export const MAIN = "main"

const ls = window.localStorage
const read = <T>(k: string, fallback: T): T => {
  try {
    const raw = ls.getItem(k)
    return raw === null ? fallback : (JSON.parse(raw) as T)
  } catch {
    return fallback
  }
}
const write = (k: string, v: unknown) => ls.setItem(k, JSON.stringify(v))

// ---- change notifications ----

type Listener = () => void
const listeners = new Set<Listener>()
let version = 0
export const storeVersion = () => version
export function subscribe(fn: Listener): () => void {
  listeners.add(fn)
  return () => listeners.delete(fn)
}
let notifyQueued = false
/** syncable "later": a change that can wait a few minutes (a resume point while playing). */
function changed(syncable: boolean | "later" = true) {
  version++
  if (syncable) onLocalChange?.(syncable === "later")
  if (notifyQueued) return
  notifyQueued = true
  queueMicrotask(() => {
    notifyQueued = false
    listeners.forEach((l) => l())
  })
}
let onLocalChange: ((later: boolean) => void) | null = null
export function setChangeHook(fn: (later: boolean) => void) {
  onLocalChange = fn
}

// ---- account and device settings ----

export const account = {
  get: (): Account | null => read<Account | null>("acct", null),
  set: (a: Account | null) => {
    if (a) write("acct", a)
    else ls.removeItem("acct")
    changed(false)
  },
}

export interface DeviceSettings { format: "m3u8" | "ts"; preview: "sound" | "muted" | "off"; maxConnections: number }
/** A plan that allows only one stream at a time: Multiview can't work, so it's hidden. */
export const oneStream = () => settings.get().maxConnections === 1
export const settings = {
  get: (): DeviceSettings => ({ format: "m3u8", preview: "sound", maxConnections: 0, ...read<Partial<DeviceSettings>>("settings", {}) }),
  set: (patch: Partial<DeviceSettings>) => {
    write("settings", { ...settings.get(), ...patch })
    changed(false)
  },
}

// ---- profiles ----

const DEFAULT_PROFILES: Stamped<Profile[]> = { t: 0, v: [{ id: MAIN, name: "Ty", color: 0 }] }

export function profilesStamped(): Stamped<Profile[]> {
  const p = read<Stamped<Profile[]> | null>("profiles", null)
  return p && Array.isArray(p.v) && p.v.length ? p : DEFAULT_PROFILES
}
export const profiles = (): Profile[] => profilesStamped().v
export const deletedProfiles = (): Record<string, number> => read("deleted", {})

export function currentProfileId(): string {
  const id = ls.getItem("profile") ?? MAIN
  const all = profiles()
  return all.some((p) => p.id === id) ? id : all[0].id
}
export const currentProfile = (): Profile => profiles().find((p) => p.id === currentProfileId()) ?? profiles()[0]

export function switchProfile(id: string) {
  ls.setItem("profile", id)
  changed(false)
}

function saveProfiles(list: Profile[]) {
  const now = Date.now()
  const before = new Map(profiles().map((p) => [p.id, p]))
  const v = list.map((p) => {
    const old = before.get(p.id)
    const t = !old || old.name !== p.name || old.color !== p.color ? Math.max(now, (old?.t ?? 0) + 1) : old.t ?? 0
    return { ...p, t }
  })
  write("profiles", { t: Math.max(now, profilesStamped().t + 1), v })
  changed()
}

export function addProfile(name: string): Profile {
  const all = profiles()
  const used = new Set(all.map((p) => p.color))
  const color = [0, 1, 2, 3, 4, 5, 6, 7].find((c) => !used.has(c)) ?? all.length % 8
  const p = { id: "p" + Date.now().toString(36), name: name.trim() || `Profile ${all.length + 1}`, color }
  saveProfiles([...all, p])
  return p
}
export const renameProfile = (id: string, name: string) =>
  saveProfiles(profiles().map((p) => (p.id === id ? { ...p, name: name.trim() || p.name } : p)))
export const recolorProfile = (id: string, color: number) => saveProfiles(profiles().map((p) => (p.id === id ? { ...p, color } : p)))

export function deleteProfile(id: string): boolean {
  const all = profiles()
  if (all.length <= 1) return false
  const del = deletedProfiles()
  del[id] = Date.now()
  write("deleted", del)
  for (let i = ls.length - 1; i >= 0; i--) {
    const k = ls.key(i)
    if (k && k.startsWith(`p.${id}.`)) ls.removeItem(k)
  }
  saveProfiles(all.filter((p) => p.id !== id))
  if (ls.getItem("profile") === id) switchProfile(profiles()[0].id)
  return true
}

// ---- per-profile fields ----

export type Field =
  | "favorites" | "recent" | "watched" | "hiddenCats" | "orderCats" | "hiddenChannels" | "sort" | "teams" | "leagues" | "searches" | "tidy"

export const FIELDS: Field[] = ["favorites", "recent", "watched", "hiddenCats", "orderCats", "hiddenChannels", "sort", "teams", "leagues", "searches", "tidy"]

const fk = (field: string, profile = currentProfileId()) => `p.${profile}.${field}`

export function stamped<T>(field: Field, fallback: T, profile = currentProfileId()): Stamped<T> {
  return read<Stamped<T>>(fk(field, profile), { t: 0, v: fallback })
}
export const getField = <T>(field: Field, fallback: T): T => stamped(field, fallback).v
export function setField<T>(field: Field, v: T) {
  // Never earlier than the last change seen, so a slow clock can't make an undo lose.
  write(fk(field), { t: Math.max(Date.now(), stamped(field, null).t + 1), v })
  changed()
}

// Used by sync: write what another device sent without re-stamping it.
export function putStamped(profile: string, field: string, value: unknown) {
  write(fk(field, profile), value)
}
export function readRaw(profile: string, field: string): unknown {
  return read(fk(field, profile), undefined)
}
export function adoptProfiles(p: Stamped<Profile[]> | undefined, deleted: Record<string, number> | undefined) {
  if (p && p.v?.length && p.t >= profilesStamped().t) write("profiles", p)
  if (deleted) {
    // Keep deletions made here while the request was out, too.
    const mine = deletedProfiles()
    const all = { ...deleted }
    for (const [id, t] of Object.entries(mine)) all[id] = Math.max(all[id] ?? 0, t)
    write("deleted", all)
  }
}
export function notifyRemote() {
  changed(false)
}

// ---- favorites ----

export const favorites = (): SavedItem[] => getField<SavedItem[]>("favorites", [])
export const favoritesOf = (kind: Kind) => favorites().filter((f) => f.kind === kind)
let favAt = -1
let favNow = new Set<string>()
/** Favorite keys, parsed once per change rather than once per card. */
export function favoriteKeys(): Set<string> {
  if (favAt !== version) {
    favNow = new Set(favorites().map(keyOf))
    favAt = version
  }
  return favNow
}
export const isFavorite = (key: string) => favoriteKeys().has(key)

/** Returns true if it's now a favorite. */
export function toggleFavorite(item: SavedItem): boolean {
  const list = favorites()
  const i = list.findIndex((f) => keyOf(f) === keyOf(item))
  if (i >= 0) list.splice(i, 1)
  else list.unshift(item)
  setField("favorites", list)
  return i < 0
}

export function setFavoriteOrder(kind: Kind, keys: string[]) {
  const list = favorites()
  const byKey = new Map(list.map((f) => [keyOf(f), f]))
  const ordered = [...keys.map((k) => byKey.get(k)).filter(Boolean) as SavedItem[], ...list.filter((f) => f.kind === kind && !keys.includes(keyOf(f)))]
  let i = 0
  setField("favorites", list.map((f) => (f.kind === kind ? ordered[i++] : f)))
}

// ---- recently watched channels ----

export const recentChannels = (): SavedItem[] => getField<SavedItem[]>("recent", [])
export function addRecentChannel(item: SavedItem) {
  const list = recentChannels().filter((r) => keyOf(r) !== keyOf(item))
  list.unshift(item)
  setField("recent", list.slice(0, 24))
}

// ---- resume points, watched ----

const progressKey = () => fk("progress")
export const progressMap = (profile = currentProfileId()): Record<string, Progress> => read(fk("progress", profile), {})
export function putProgressMap(profile: string, map: Record<string, Progress>) {
  write(fk("progress", profile), map)
}

export function progressOf(key: string): { pos: number; dur: number } | null {
  const p = progressMap()[key]
  return p && !p.del && p.dur ? { pos: p.pos ?? 0, dur: p.dur } : null
}

/** final: the save when the player closes; the ones every few seconds while playing aren't.
 *  next: for an episode, the one after it, which waits in Continue watching once this one is finished. */
export function saveProgress(item: SavedItem, pos: number, dur: number, final = false, next?: SavedItem | null) {
  if (!dur || dur <= 0) return
  const map = progressMap()
  const key = keyOf(item)
  const prev = map[key]
  const live = !!prev && !prev.del
  const nearEnd = pos >= dur * 0.95 || (dur > 600_000 && dur - pos < 90_000)
  // Paused, or barely moved: nothing worth saving or sending.
  if (!final && !nearEnd && live && !prev.next && Math.abs((prev.pos ?? 0) - pos) < 5_000) return
  // A waiting "next episode" stays put until it's actually been watched for a bit.
  if (live && prev.next && !nearEnd && pos < 20_000) return
  if (nearEnd) markWatched(key)
  const nextKey = next ? keyOf(next) : null
  const addNext = nearEnd && !!next && !!nextKey && !isWatched(nextKey) && !(map[nextKey] && !map[nextKey].del)
  if ((nearEnd || pos < 20_000) && !live && !addNext) return
  const t = Math.max(Date.now(), (prev?.t ?? 0) + 1)
  if (nearEnd || pos < 20_000) map[key] = { t, del: true }
  else map[key] = { t, pos, dur, item, dev: DEVICE }
  if (addNext) map[nextKey!] = { t: t + 1, pos: 0, dur: 0, item: next!, next: true, dev: DEVICE }
  const keys = Object.keys(map).sort((a, b) => map[b].t - map[a].t)
  keys.slice(60).forEach((k) => delete map[k])
  write(progressKey(), map)
  changed(final || nearEnd || !live ? true : "later")
}

export function removeProgress(key: string) {
  const map = progressMap()
  map[key] = { t: Math.max(Date.now(), (map[key]?.t ?? 0) + 1), del: true }
  write(progressKey(), map)
  changed()
}

export interface Resume { item: SavedItem; pos: number; dur: number; next: boolean; dev?: string; t: number }
export function continueWatching(): Resume[] {
  return Object.values(progressMap())
    .filter((p) => !p.del && p.item && (p.dur || p.next))
    .sort((a, b) => b.t - a.t)
    .map((p) => ({ item: p.item!, pos: p.next ? 0 : p.pos ?? 0, dur: p.dur ?? 0, next: !!p.next, dev: p.dev, t: p.t }))
}

let watchedAt = -1
let watchedNow = new Set<string>()
export function watchedSet(): Set<string> {
  if (watchedAt !== version) {
    watchedNow = new Set(getField<string[]>("watched", []))
    watchedAt = version
  }
  return watchedNow
}
export const isWatched = (key: string) => watchedSet().has(key)
export function markWatched(key: string) {
  const list = getField<string[]>("watched", [])
  if (list.includes(key)) return
  list.push(key)
  setField("watched", list)
}

export function clearHistory() {
  const map = progressMap()
  for (const k of Object.keys(map)) map[k] = { t: Math.max(Date.now(), map[k].t + 1), del: true }
  write(progressKey(), map)
  setField("recent", [])
}

// ---- hidden and reordered categories, hidden channels ----

type PerKind = Partial<Record<Kind, string[]>>

export const hiddenCategories = (kind: Kind): string[] => getField<PerKind>("hiddenCats", {})[kind] ?? []
export function setCategoryHidden(kind: Kind, id: string, hidden: boolean) {
  const all = getField<PerKind>("hiddenCats", {})
  const set = new Set(all[kind] ?? [])
  if (hidden) set.add(id)
  else set.delete(id)
  all[kind] = [...set]
  setField("hiddenCats", all)
}
export const categoryOrder = (kind: Kind): string[] => getField<PerKind>("orderCats", {})[kind] ?? []
export function setCategoryOrder(kind: Kind, ids: string[]) {
  const all = getField<PerKind>("orderCats", {})
  all[kind] = ids
  setField("orderCats", all)
}
export function resetCategories(kind: Kind) {
  const h = getField<PerKind>("hiddenCats", {})
  delete h[kind]
  const o = getField<PerKind>("orderCats", {})
  delete o[kind]
  write(fk("hiddenCats"), { t: Date.now(), v: h })
  setField("orderCats", o)
}

export const hiddenChannels = (): SavedItem[] => getField<SavedItem[]>("hiddenChannels", [])
export const hiddenChannelIds = (): Set<string> => new Set(hiddenChannels().map((c) => c.id))
export function hideChannel(item: SavedItem) {
  const list = hiddenChannels().filter((c) => keyOf(c) !== keyOf(item))
  list.unshift(item)
  setField("hiddenChannels", list)
  if (isFavorite(keyOf(item))) toggleFavorite(item)
}
export const unhideChannels = (keys: string[]) => setField("hiddenChannels", hiddenChannels().filter((c) => !keys.includes(keyOf(c))))

// ---- sorting ----

export type SortMode = "added" | "az" | "rating" | "year"
type SortPrefs = Partial<Record<string, string | boolean>>
export const sortMode = (kind: Kind): SortMode => (getField<SortPrefs>("sort", {})[kind] as SortMode) ?? "added"
export function setSortMode(kind: Kind, mode: SortMode) {
  setField("sort", { ...getField<SortPrefs>("sort", {}), [kind]: mode })
}
export const hideWatched = (kind: Kind): boolean => getField<SortPrefs>("sort", {})[`hideWatched${kind}`] === true
export function setHideWatched(kind: Kind, hide: boolean) {
  setField("sort", { ...getField<SortPrefs>("sort", {}), [`hideWatched${kind}`]: hide })
}

// ---- sports ----

// ---- recent searches (synced) ----
export const recentSearches = (): string[] => getField<string[]>("searches", [])
export function addSearch(text: string) {
  const t = text.trim()
  if (t.length < 2) return
  const list = recentSearches().filter((x) => x.toLowerCase() !== t.toLowerCase())
  setField("searches", [t, ...list].slice(0, 8))
}
export const clearSearches = () => setField("searches", [])

export const DEFAULT_LEAGUES = ["nfl", "cfb", "nba", "cbb", "nhl", "mlb"]
export const leagues = (): string[] => getField<string[] | null>("leagues", null) ?? DEFAULT_LEAGUES
export const setLeagues = (ids: string[]) => setField("leagues", ids)
export interface Team { key: string; name: string }
export const myTeams = (): Team[] => getField<Team[]>("teams", [])
export const isMyTeam = (key: string) => myTeams().some((t) => t.key === key)
export function toggleTeam(key: string, name: string): boolean {
  const list = myTeams()
  const has = list.some((t) => t.key === key)
  setField("teams", has ? list.filter((t) => t.key !== key) : [...list, { key, name }])
  return !has
}
export const localCity = (): string => ls.getItem("localCity") ?? "Chicago"
export function setLocalCity(city: string) {
  ls.setItem("localCity", city.trim())
  changed(false)
}
