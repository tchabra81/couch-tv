// What's on now and next for each live channel, fetched as channels appear, a few at a time.
import { shortEpg } from "./xtream"
import { account } from "./store"
import type { EpgEntry } from "./types"

const TTL = 5 * 60_000
const cache = new Map<number, { at: number; list: EpgEntry[] }>()
const inflight = new Map<number, Promise<EpgEntry[]>>()
let running = 0
const queue: (() => void)[] = []
const listeners = new Set<(id: number) => void>()

export const nowSeconds = () => Math.floor(Date.now() / 1000)

export function cachedGuide(id: number): EpgEntry[] | undefined {
  const hit = cache.get(id)
  return hit && Date.now() - hit.at < TTL ? hit.list : undefined
}

export function onGuide(fn: (id: number) => void): () => void {
  listeners.add(fn)
  return () => listeners.delete(fn)
}

function slot(): Promise<void> {
  if (running < 4) {
    running++
    return Promise.resolve()
  }
  return new Promise((r) => queue.push(() => {
    running++
    r()
  }))
}
function release() {
  running--
  queue.shift()?.()
}

export function getGuide(id: number): Promise<EpgEntry[]> {
  const hit = cachedGuide(id)
  if (hit) return Promise.resolve(hit)
  const f = inflight.get(id)
  if (f) return f
  const acc = account.get()
  if (!acc) return Promise.resolve([])
  const job = (async () => {
    await slot()
    let list: EpgEntry[] = []
    try {
      list = await shortEpg(acc, id, 8)
    } catch {
      list = []
    } finally {
      release()
    }
    cache.set(id, { at: Date.now(), list })
    inflight.delete(id)
    listeners.forEach((l) => l(id))
    return list
  })()
  inflight.set(id, job)
  return job
}

export const current = (list: EpgEntry[] | undefined, now = nowSeconds()) => list?.find((e) => e.start <= now && e.end > now)
export function upcoming(list: EpgEntry[] | undefined, now = nowSeconds()): EpgEntry[] {
  if (!list) return []
  const cur = current(list, now)
  return list.filter((e) => e !== cur && e.end > now && e.start >= (cur?.start ?? 0))
}
export const progress = (e: EpgEntry, now = nowSeconds()) => Math.max(0, Math.min(1, (now - e.start) / Math.max(1, e.end - e.start)))

export function clock(epochSeconds: number): string {
  return new Date(epochSeconds * 1000).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" })
}
