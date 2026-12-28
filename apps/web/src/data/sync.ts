// Keeps profiles, favorites, My List, history and list settings the same on every device that
// shares a sync code. The service merges by "newest change wins".
import * as S from "./store"

export const SYNC_URL = "https://couch-tv-sync.ty-chabra.workers.dev/"
const ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

export interface SyncInfo { code: string | null; lastAt: number; error: string | null }

let info: SyncInfo = { code: null, lastAt: 0, error: null, ...JSON.parse(localStorage.getItem("sync") ?? "{}") }
const save = () => localStorage.setItem("sync", JSON.stringify({ code: info.code, lastAt: info.lastAt }))
const listeners = new Set<() => void>()
export const syncInfo = () => info
export const onSync = (fn: () => void) => {
  listeners.add(fn)
  return () => listeners.delete(fn)
}
const notify = () => listeners.forEach((l) => l())

export function newCode(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(10))
  return [...bytes].map((b) => ALPHABET[b % ALPHABET.length]).join("")
}

export const formatCode = (c: string) => c.replace(/(.{4})(.{4})(.{2})/, "$1-$2-$3")
export const cleanCode = (c: string) => c.toUpperCase().replace(/[^A-Z0-9]/g, "")

function snapshot() {
  const p: Record<string, Record<string, unknown>> = {}
  const ids = new Set([...S.profiles().map((x) => x.id)])
  for (const id of ids) {
    const fields: Record<string, unknown> = {}
    for (const f of S.FIELDS) {
      const v = S.readRaw(id, f)
      if (v) fields[f] = v
    }
    fields.progress = S.progressMap(id)
    p[id] = fields
  }
  return { v: 1, profiles: S.profilesStamped(), deleted: S.deletedProfiles(), p }
}

function apply(state: any) {
  if (!state || state.v !== 1) return
  S.adoptProfiles(state.profiles, state.deleted)
  for (const [id, fields] of Object.entries<Record<string, any>>(state.p ?? {})) {
    for (const f of S.FIELDS) {
      const remote = fields[f]
      if (!remote || typeof remote.t !== "number") continue
      const local = S.readRaw(id, f) as { t: number } | undefined
      if (!local || remote.t > local.t || f === "watched") S.putStamped(id, f, remote)
    }
    if (fields.progress) S.putProgressMap(id, fields.progress)
  }
  S.notifyRemote()
}

let timer: number | undefined
let busy = false
let again = false

export async function syncNow(): Promise<void> {
  if (!info.code) return
  if (busy) {
    again = true
    return
  }
  busy = true
  try {
    const res = await fetch(SYNC_URL, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ code: info.code, state: snapshot() }),
    })
    const body = await res.json().catch(() => null)
    if (!res.ok || !body?.ok) throw new Error(body?.error ?? `Sync error ${res.status}`)
    apply(body.state)
    info = { ...info, lastAt: Date.now(), error: null }
    save()
  } catch (e) {
    info = { ...info, error: (e as Error).message || "Couldn't reach the sync service" }
  } finally {
    busy = false
    notify()
    if (again) {
      again = false
      schedule(1500)
    }
  }
}

function schedule(ms = 3000) {
  window.clearTimeout(timer)
  timer = window.setTimeout(() => void syncNow(), ms)
}

export function setCode(code: string | null) {
  info = { code: code ? cleanCode(code) : null, lastAt: 0, error: null }
  save()
  notify()
  if (info.code) void syncNow()
}

export function startSync() {
  S.setChangeHook(() => schedule())
  void syncNow()
  document.addEventListener("visibilitychange", () => {
    if (document.visibilityState === "visible") void syncNow()
  })
  window.setInterval(() => {
    if (document.visibilityState === "visible") void syncNow()
  }, 120_000)
}
