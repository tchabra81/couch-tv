// Tidies the provider's titles ("EN - Heat Wave (2024) [4K]"), works out quality badges, groups copies
// of the same movie into one card, and matches searches that are close but not exact.
import type { Movie } from "./types"

export type Quality = "4K" | "HD" | "SD"
export interface Clean { title: string; year: number; quality: Quality | null; hdr: boolean; lang: string | null }

// Tags providers put in front of titles: languages, countries, services and quality.
const TAGS = new Set([
  "EN", "ENG", "FR", "DE", "GER", "ES", "SPA", "IT", "PT", "BR", "NL", "AR", "TR", "IN", "HI", "PL", "RU", "SE", "SW", "NO", "DK", "FI", "GR",
  "RO", "HU", "CZ", "AL", "EX", "LAT", "LATINO", "MULTI", "UK", "US", "USA", "CA", "AU", "IR", "PK", "KR", "JP", "CN", "PH", "VN", "TH", "IL",
  "MX", "KU", "AF", "SO", "BG", "HR", "RS", "SI", "SK", "UA", "BE", "CH", "AT", "IE", "NZ", "ZA", "NG", "4K", "UHD", "FHD", "HD", "SD", "HEVC",
  "NF", "NETFLIX", "AMZ", "AMAZON", "DSNP", "DISNEY", "ATV", "APPLE", "HMAX", "MAX", "HULU", "PCOK", "PMTP", "VOD", "NEW", "TOP", "3D", "IMDB", "VIP",
])
const LANG_TAGS = new Set(["EN", "ENG", "FR", "DE", "GER", "ES", "SPA", "IT", "PT", "BR", "NL", "AR", "TR", "IN", "HI", "PL", "RU", "SE", "SW", "NO", "DK",
  "FI", "GR", "RO", "HU", "CZ", "AL", "EX", "LAT", "LATINO", "MULTI", "KR", "JP", "CN", "PH", "VN", "TH", "IL", "MX", "KU", "AF", "SO", "BG", "HR", "RS", "SI", "SK", "UA"])

const PREFIX = /^\s*(?:[[(|┃【]\s*)?([A-Za-z0-9+]{2,8})(?:\s*[\])|┃】])?\s*(?:[-–—:|•]\s*|(?<=[\])|┃】])\s*)/
const YEAR_END = /[\s([-]*\b((?:19[2-9]|20[0-4])\d)\b[)\]]?\s*$/
const BRACKETS = /[[(【]([^\])】]{0,30})[\])】]/g

const cache = new Map<string, Clean>()

export function clean(raw: string): Clean {
  const hit = cache.get(raw)
  if (hit) return hit
  let s = raw.replace(/\s+/g, " ").trim()
  let quality: Quality | null = null
  let hdr = false
  let lang: string | null = null
  const noteTag = (tag: string) => {
    const t = tag.toUpperCase()
    if (/^(4K|UHD|2160P)$/.test(t)) quality = "4K"
    else if (/^(FHD|HD|1080P|720P)$/.test(t)) quality = quality ?? "HD"
    else if (/^(SD|480P)$/.test(t)) quality = quality ?? "SD"
    else if (LANG_TAGS.has(t) && !lang) lang = t === "ENG" ? "EN" : t
  }
  for (let i = 0; i < 3; i++) {
    const m = PREFIX.exec(s)
    if (!m || !TAGS.has(m[1].toUpperCase()) || m[0].length >= s.length) break
    noteTag(m[1])
    s = s.slice(m[0].length)
  }
  // Bracketed notes anywhere: [4K], (MULTI-SUB), [Dubbed]...
  s = s.replace(BRACKETS, (whole, inner: string) => {
    const words = inner.toUpperCase().split(/[\s,/+-]+/).filter(Boolean)
    const notes = words.every((w) => TAGS.has(w) || /^(SUB|SUBS|DUB|DUBBED|DUAL|VOSTFR|VOST|HDR|HDR10|DV|ATMOS|REMUX|BLURAY|WEB|WEBRIP|WEB-DL|2160P|1080P|720P|480P|EXTENDED|UNRATED|IMAX)$/.test(w))
    if (/^\s*(19|20)\d\d\s*$/.test(inner)) return whole
    if (!notes) return whole
    words.forEach((w) => {
      noteTag(w)
      if (/^(HDR|HDR10|DV)$/.test(w)) hdr = true
    })
    return " "
  })
  // Loose quality words at the end: "Heat Wave 4K", "Heat Wave - FHD HDR"
  for (let i = 0; i < 4; i++) {
    const m = /[\s|-]+(4K|UHD|FHD|HD|SD|HDR10|HDR|DV|HEVC|1080p|720p|2160p|MULTI|ATMOS)\s*$/i.exec(s)
    if (!m) break
    noteTag(m[1])
    if (/^(HDR|HDR10|DV)$/i.test(m[1])) hdr = true
    s = s.slice(0, m.index)
  }
  let year = 0
  const y = YEAR_END.exec(s)
  if (y && y.index > 0) {
    year = Number(y[1])
    s = s.slice(0, y.index)
  }
  s = s.replace(/\s+[-–|:]+\s*$/, "").replace(/^[\s\-–|:]+/, "").replace(/\s+/g, " ").trim()
  const out: Clean = { title: s || raw.trim(), year, quality, hdr, lang }
  if (cache.size > 60_000) cache.clear()
  cache.set(raw, out)
  return out
}

/** "the dark knight", "The Dark Knight!" and "the-dark-knight" all give "thedarkknight". */
export function norm(s: string): string {
  return s.toLowerCase().normalize("NFKD").replace(/[\u0300-\u036f]/g, "").replace(/&/g, "and").replace(/[^a-z0-9]+/g, "")
}
export const titleKey = (title: string, year: number) => `${norm(title)}|${year || 0}`

// ---------- copies of the same movie ----------

// Browsers (iPhone, and the Windows app's built-in Chrome) play these reliably; MKV copies are often
// HEVC with surround audio, which they can't. The TV plays everything.
const PLAYS_HERE = new Set(["mp4", "m4v", "mov", "m3u8", "webm"])
const qRank = (q: Quality | null) => (q === "4K" ? 3 : q === "HD" ? 2 : q === "SD" ? 0 : 1)

/** Higher is better: what plays here, then English, then the sharpest picture. */
export function copyScore(m: Movie): number {
  const c = clean(m.name)
  const plays = PLAYS_HERE.has(m.ext.toLowerCase())
  return (plays ? 100 : 0) + (!c.lang || c.lang === "EN" ? 10 : 0) + qRank(c.quality)
}

export const movieKey = (m: Movie) => {
  const c = clean(m.name)
  return titleKey(c.title, c.year || m.year)
}

const indexes = new WeakMap<object, Map<string, Movie[]>>()
function copyIndex(all: Movie[]): Map<string, Movie[]> {
  let ix = indexes.get(all)
  if (!ix) {
    ix = new Map()
    for (const m of all) {
      const k = movieKey(m)
      const list = ix.get(k)
      if (list) list.push(m)
      else ix.set(k, [m])
    }
    indexes.set(all, ix)
  }
  return ix
}

/** Every copy of this movie in the library, best first. */
export function copiesOf(all: Movie[], m: Movie): Movie[] {
  const list = copyIndex(all).get(movieKey(m)) ?? [m]
  return [...list].sort((a, b) => copyScore(b) - copyScore(a))
}

/** One card per movie: keeps the best copy, in the place of the first one. */
export function oneEach(list: Movie[]): Movie[] {
  const best = new Map<string, Movie>()
  for (const m of list) {
    const k = movieKey(m)
    const cur = best.get(k)
    if (!cur || copyScore(m) > copyScore(cur)) best.set(k, m)
  }
  if (best.size === list.length) return list
  const seen = new Set<string>()
  const out: Movie[] = []
  for (const m of list) {
    const k = movieKey(m)
    if (seen.has(k)) continue
    seen.add(k)
    out.push(best.get(k)!)
  }
  return out
}

export function versionLabel(m: Movie): string {
  const c = clean(m.name)
  return [c.lang && c.lang !== "EN" ? c.lang : null, c.quality === "4K" ? "4K" : c.quality === "HD" ? "HD" : c.quality === "SD" ? "SD" : null, c.hdr ? "HDR" : null, m.ext.toUpperCase()]
    .filter(Boolean).join(" · ")
}

// ---------- forgiving search ----------

/** Edit distance with swapped letters counted as one, giving up past max. */
export function distance(a: string, b: string, max: number): number {
  if (Math.abs(a.length - b.length) > max) return max + 1
  const n = b.length
  let prev2: number[] = []
  let prev = Array.from({ length: n + 1 }, (_, j) => j)
  for (let i = 1; i <= a.length; i++) {
    const cur = [i]
    let best = i
    for (let j = 1; j <= n; j++) {
      const cost = a[i - 1] === b[j - 1] ? 0 : 1
      let v = Math.min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
      if (i > 1 && j > 1 && a[i - 1] === b[j - 2] && a[i - 2] === b[j - 1]) v = Math.min(v, prev2[j - 2] + 1)
      cur.push(v)
      if (v < best) best = v
    }
    if (best > max) return max + 1
    prev2 = prev
    prev = cur
  }
  return prev[n]
}

export interface Prepared { full: string; words: string[] }
export function prepare(name: string): Prepared {
  const t = clean(name).title
  const words = t.toLowerCase().normalize("NFKD").replace(/[\u0300-\u036f]/g, "").replace(/&/g, " and ").split(/[^a-z0-9]+/).filter(Boolean)
  return { full: words.join(""), words }
}

export interface Query { full: string; words: string[]; digits: boolean }
export function query(text: string): Query {
  const words = text.toLowerCase().normalize("NFKD").replace(/[\u0300-\u036f]/g, "").replace(/&/g, " and ").split(/[^a-z0-9]+/).filter(Boolean)
  return { full: words.join(""), words, digits: /^\d+$/.test(text.trim()) }
}

/** 0 when it doesn't match. Exact beats starts-with beats contains beats a near miss. */
export function score(q: Query, p: Prepared, allowTypos: boolean): number {
  if (!q.full) return 0
  if (p.full === q.full) return 100
  if (p.full.startsWith(q.full)) return 80 + Math.min(10, (q.full.length / p.full.length) * 10)
  if (q.words.every((w) => p.words.some((pw) => pw.startsWith(w)))) return 70
  if (p.full.includes(q.full)) return 60
  if (!allowTypos || q.full.length < 4) return 0
  const max = q.full.length >= 8 ? 2 : 1
  // Close to the whole title, or to the start of it, or to the run of words starting at any word.
  if (distance(q.full, p.full, max) <= max) return 50
  for (let i = 0; i < p.words.length; i++) {
    const rest = p.words.slice(i).join("")
    if (distance(q.full, rest.slice(0, q.full.length), max) <= max) return i === 0 ? 45 : 40
    if (i > 3) break
  }
  return 0
}

const prepped = new WeakMap<object, Prepared>()
export function prepOf(obj: object, name: string): Prepared {
  let p = prepped.get(obj)
  if (!p) prepped.set(obj, (p = prepare(name)))
  return p
}
