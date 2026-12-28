// Merge rules shared by every Couch TV device. Each field carries the time it last changed;
// the newer one wins. Resume points merge one title at a time, and "watched" only ever grows.

export type Stamped<T> = { t: number; v: T }

export type Progress = { t: number; pos?: number; dur?: number; item?: unknown; del?: boolean }

export type ProfileState = {
  [field: string]: Stamped<unknown> | Record<string, Progress> | undefined
  progress?: Record<string, Progress>
}

export type SyncState = {
  v: 1
  profiles?: Stamped<{ id: string; name: string; color: number }[]>
  deleted?: Record<string, number>
  p: Record<string, ProfileState>
}

const UNION_FIELDS = new Set(["watched"])

export function empty(): SyncState {
  return { v: 1, p: {} }
}

function isStamped(x: unknown): x is Stamped<unknown> {
  return !!x && typeof x === "object" && typeof (x as Stamped<unknown>).t === "number" && "v" in (x as object)
}

function newer<T>(a: Stamped<T> | undefined, b: Stamped<T> | undefined): Stamped<T> | undefined {
  if (!a) return b
  if (!b) return a
  return b.t > a.t ? b : a
}

function mergeProgress(a: Record<string, Progress> = {}, b: Record<string, Progress> = {}): Record<string, Progress> {
  const out: Record<string, Progress> = { ...a }
  for (const [k, v] of Object.entries(b)) {
    if (!v || typeof v.t !== "number") continue
    if (!out[k] || v.t > out[k].t) out[k] = v
  }
  // Keep the 60 most recent, tombstones included, so the record can't grow without end.
  const keys = Object.keys(out).sort((x, y) => out[y].t - out[x].t)
  for (const k of keys.slice(60)) delete out[k]
  return out
}

function mergeProfile(a: ProfileState = {}, b: ProfileState = {}): ProfileState {
  const out: ProfileState = {}
  const fields = new Set([...Object.keys(a), ...Object.keys(b)])
  for (const f of fields) {
    if (f === "progress") {
      out.progress = mergeProgress(a.progress, b.progress)
      continue
    }
    const x = a[f]
    const y = b[f]
    if (UNION_FIELDS.has(f) && isStamped(x) && isStamped(y)) {
      const set = new Set([...(x.v as string[]), ...(y.v as string[])])
      out[f] = { t: Math.max(x.t, y.t), v: [...set].slice(-3000) }
      continue
    }
    const pick = newer(isStamped(x) ? x : undefined, isStamped(y) ? y : undefined)
    if (pick) out[f] = pick
  }
  return out
}

export function merge(a: SyncState, b: SyncState): SyncState {
  const out: SyncState = { v: 1, p: {} }
  out.profiles = newer(a.profiles, b.profiles)
  const deleted: Record<string, number> = { ...(a.deleted ?? {}) }
  for (const [id, t] of Object.entries(b.deleted ?? {})) deleted[id] = Math.max(deleted[id] ?? 0, t)
  out.deleted = deleted
  const ids = new Set([...Object.keys(a.p ?? {}), ...Object.keys(b.p ?? {})])
  const listed = new Set((out.profiles?.v ?? []).map((p) => p.id))
  for (const id of ids) {
    // A deleted profile stays gone unless it was added back after it was deleted.
    if (deleted[id] && !(listed.has(id) && (out.profiles?.t ?? 0) > deleted[id])) continue
    out.p[id] = mergeProfile(a.p?.[id], b.p?.[id])
  }
  if (out.profiles) {
    out.profiles = { t: out.profiles.t, v: out.profiles.v.filter((p) => !(deleted[p.id] && deleted[p.id] >= out.profiles!.t)) }
  }
  return out
}

/** Light shape check so a broken client can't store junk. */
export function valid(x: unknown): x is SyncState {
  if (!x || typeof x !== "object") return false
  const s = x as SyncState
  return s.v === 1 && !!s.p && typeof s.p === "object"
}
