// "Tidy your library": finds categories you'll likely never browse (other languages, adult, replays,
// nearly empty ones) and duplicate copies of channels, and hides them in one step on every device.
// What it hid is remembered, so it can all be put back.
import * as S from "./store"
import type { Kind, LiveChannel, SavedItem, Section } from "./types"
import { keyOf, savedChannel } from "./types"
import { clean, norm } from "./titles"

export type GroupId = "lang" | "adult" | "replay" | "empty" | "dupes"
export interface TidyCat { kind: Kind; id: string; name: string; count: number }
export interface TidyGroup { id: GroupId; title: string; sub: string; on: boolean; cats: TidyCat[]; channels: LiveChannel[] }
export interface TidyRecord { at: number; done?: boolean; cats?: Partial<Record<Kind, string[]>>; channels?: SavedItem[] }

const CODES = new Set(["FR", "DE", "GER", "ES", "SP", "IT", "PT", "BR", "NL", "AR", "TR", "IN", "PK", "HI", "PL", "RU", "SE", "NO", "DK", "FI", "GR", "RO", "HU", "CZ", "SK",
  "AL", "EX", "YU", "LAT", "MX", "KR", "JP", "CN", "PH", "VN", "TH", "IL", "IR", "AF", "KU", "SO", "BG", "HR", "RS", "SI", "UA", "BE", "CH", "AT", "BD", "LK", "NP", "ARM", "CAR"])
const WORDS = new Set(["FRANCE", "FRENCH", "GERMANY", "GERMAN", "DEUTSCH", "DEUTSCHLAND", "ARABIC", "ARAB", "TURKEY", "TURKISH", "TURK", "INDIA", "INDIAN", "HINDI",
  "PUNJABI", "TAMIL", "TELUGU", "MALAYALAM", "BENGALI", "BANGLA", "GUJARATI", "MARATHI", "KANNADA", "PAKISTAN", "URDU", "SPAIN", "SPANISH", "ESPANA", "LATINO", "LATINA",
  "MEXICO", "PORTUGAL", "PORTUGUESE", "BRASIL", "BRAZIL", "ITALY", "ITALIAN", "ITALIA", "POLAND", "POLISH", "POLSKA", "RUSSIA", "RUSSIAN", "AFRICA", "AFRICAN",
  "NIGERIA", "KURDISH", "PERSIAN", "IRAN", "AFGHAN", "AFGHANISTAN", "ALBANIA", "ALBANIAN", "BALKAN", "EXYU", "GREECE", "GREEK", "ROMANIA", "ROMANIAN", "HUNGARY",
  "CZECH", "SLOVAKIA", "NETHERLANDS", "DUTCH", "BELGIUM", "SWEDEN", "SWEDISH", "NORWAY", "NORWEGIAN", "DENMARK", "DANISH", "FINLAND", "NORDIC", "SCANDINAVIA",
  "CHINA", "CHINESE", "JAPAN", "JAPANESE", "KOREA", "KOREAN", "FILIPINO", "PHILIPPINES", "PINOY", "VIETNAM", "VIETNAMESE", "THAI", "THAILAND", "ISRAEL", "SOMALI",
  "ETHIOPIA", "BANGLADESH", "NEPAL", "ARMENIA", "ARMENIAN", "UKRAINE", "BULGARIA", "CROATIA", "SERBIA", "BOSNIA", "MACEDONIA", "SLOVENIA", "QUEBEC", "MAGHREB",
  "CARAIBES", "ANTILLES", "VOSTFR", "DUBBED"])
const SEP = /^\W*(?:[[(|┃▎]\s*)?([A-Z]{2,3})\s*(?:[\])|┃▎:\-–]|\s+[|┃▎:\-–])/

export function isOtherLanguage(name: string): boolean {
  const up = name.toUpperCase().normalize("NFKD").replace(/[\u0300-\u036f]/g, "")
  const m = SEP.exec(up)
  if (m && CODES.has(m[1])) return true
  const words = up.split(/[^A-Z]+/).filter(Boolean)
  return words.some((w) => WORDS.has(w))
}
const isAdult = (name: string) => /\b(ADULTS?|XXX|PORN|EROTIC|18\s*\+|FOR\s+ADULTS)\b|18\+/i.test(name)
const isReplay = (name: string) => /24\s*\/\s*7|\b247\b|\bPPV\b|REPLAY|\bEVENTS?\b|\bRECAPS?\b/i.test(name)

// Which copy of a channel to keep: one you've used, else plain HD, else the sharpest that isn't 4K.
function keepRank(c: LiveChannel, used: Set<string>): number {
  if (used.has(String(c.id))) return 100
  const q = clean(c.name).quality
  const backup = /\b(BACKUP|ALT|B\/U|RAW)\b/i.test(c.name) ? -20 : 0
  return backup + (q === "HD" ? 10 : q === null ? 9 : q === "4K" ? 6 : 4)
}

export function findTidy(src: { live: Section<LiveChannel> | null; movies: Section<{ id: number }> | null; series: Section<{ id: number }> | null }): TidyGroup[] {
  const groups: Record<GroupId, TidyGroup> = {
    lang: { id: "lang", title: "Other languages", sub: "", on: true, cats: [], channels: [] },
    adult: { id: "adult", title: "Adult", sub: "Hidden by default", on: true, cats: [], channels: [] },
    replay: { id: "replay", title: "Replays & 24/7", sub: "24/7 channels, PPV, event replays", on: false, cats: [], channels: [] },
    empty: { id: "empty", title: "Nearly empty", sub: "Categories with fewer than 3 titles", on: true, cats: [], channels: [] },
    dupes: { id: "dupes", title: "Duplicate channels", sub: "", on: true, cats: [], channels: [] },
  }
  const favIds = new Set(S.favoritesOf("LIVE").map((f) => f.id))
  const used = new Set([...favIds, ...S.recentChannels().map((r) => r.id)])
  const sections: [Kind, Section<{ id: number }> | null][] = [["LIVE", src.live as Section<{ id: number }> | null], ["MOVIE", src.movies], ["SERIES", src.series]]
  for (const [kind, s] of sections) {
    if (!s) continue
    const hidden = new Set(S.hiddenCategories(kind))
    for (const c of s.categories) {
      if (hidden.has(c.id)) continue
      const items = s.itemsFor(c.id)
      // Never suggest hiding a category that holds one of your favorite channels.
      if (kind === "LIVE" && items.some((it) => favIds.has(String(it.id)))) continue
      const cat = { kind, id: c.id, name: c.name, count: items.length }
      if (isAdult(c.name)) groups.adult.cats.push(cat)
      else if (isOtherLanguage(c.name)) groups.lang.cats.push(cat)
      else if (isReplay(c.name)) groups.replay.cats.push(cat)
      else if (items.length < 3) groups.empty.cats.push(cat)
    }
  }
  // Duplicate channels: the same name apart from HD/FHD/4K and the provider's country prefix.
  if (src.live) {
    const skipCats = new Set([...groups.lang.cats, ...groups.adult.cats].filter((c) => c.kind === "LIVE").map((c) => c.id))
    const hiddenIds = S.hiddenChannelIds()
    const hiddenCats = new Set(S.hiddenCategories("LIVE"))
    const byName = new Map<string, LiveChannel[]>()
    for (const c of src.live.items) {
      if (hiddenIds.has(String(c.id)) || hiddenCats.has(c.categoryId) || skipCats.has(c.categoryId)) continue
      const k = norm(clean(c.name).title.replace(/\b(BACKUP|ALT|RAW|B\/U)\b/gi, ""))
      if (k.length < 2) continue
      const list = byName.get(k)
      if (list) list.push(c)
      else byName.set(k, [c])
    }
    for (const list of byName.values()) {
      if (list.length < 2) continue
      const keep = [...list].sort((a, b) => keepRank(b, used) - keepRank(a, used))[0]
      for (const c of list) if (c !== keep && !used.has(String(c.id))) groups.dupes.channels.push(c)
    }
  }
  const codes = [...new Set(groups.lang.cats.map((c) => (SEP.exec(c.name.toUpperCase())?.[1] ?? "")).filter((x) => CODES.has(x)))]
  groups.lang.sub = codes.length ? `${codes.slice(0, 5).join(", ")}${codes.length > 5 ? ` and ${codes.length - 5} more` : ""}` : "Categories in other languages"
  groups.dupes.sub = "Extra HD / FHD / 4K copies of the same channel; your favorites stay"
  return Object.values(groups).filter((g) => g.cats.length || g.channels.length)
}

export const tidyRecord = (): TidyRecord | null => S.getField<TidyRecord | null>("tidy", null)

/** Hides the chosen categories and channels everywhere, and remembers them for Undo. */
export function applyTidy(cats: TidyCat[], channels: LiveChannel[]) {
  const prev = tidyRecord()
  const byKind: Partial<Record<Kind, string[]>> = { ...(prev?.cats ?? {}) }
  for (const k of ["LIVE", "MOVIE", "SERIES"] as Kind[]) {
    const ids = cats.filter((c) => c.kind === k).map((c) => c.id)
    if (!ids.length) continue
    const hiddenNow = S.getField<Partial<Record<Kind, string[]>>>("hiddenCats", {})
    S.setField("hiddenCats", { ...hiddenNow, [k]: [...new Set([...(hiddenNow[k] ?? []), ...ids])] })
    byKind[k] = [...new Set([...(byKind[k] ?? []), ...ids])]
  }
  const items = channels.map(savedChannel)
  if (items.length) {
    const have = new Set(S.hiddenChannels().map(keyOf))
    S.setField("hiddenChannels", [...S.hiddenChannels(), ...items.filter((i) => !have.has(keyOf(i)))])
  }
  S.setField("tidy", { at: Date.now(), done: true, cats: byKind, channels: [...(prev?.channels ?? []), ...items] } satisfies TidyRecord)
}

export function dismissTidy() {
  S.setField("tidy", { ...(tidyRecord() ?? {}), at: Date.now(), done: true } satisfies TidyRecord)
}

/** Puts back everything Tidy hid (anything you hid yourself stays hidden). */
export function undoTidy(): number {
  const r = tidyRecord()
  if (!r) return 0
  let n = 0
  const hiddenNow = S.getField<Partial<Record<Kind, string[]>>>("hiddenCats", {})
  const next: Partial<Record<Kind, string[]>> = { ...hiddenNow }
  for (const [k, ids] of Object.entries(r.cats ?? {}) as [Kind, string[]][]) {
    const drop = new Set(ids)
    n += (next[k] ?? []).filter((id) => drop.has(id)).length
    next[k] = (next[k] ?? []).filter((id) => !drop.has(id))
  }
  S.setField("hiddenCats", next)
  const drop = new Set((r.channels ?? []).map(keyOf))
  n += S.hiddenChannels().filter((c) => drop.has(keyOf(c))).length
  S.setField("hiddenChannels", S.hiddenChannels().filter((c) => !drop.has(keyOf(c))))
  S.setField("tidy", { at: Date.now(), done: true } satisfies TidyRecord)
  return n
}
