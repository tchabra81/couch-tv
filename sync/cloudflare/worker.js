// Couch TV sync service, for Cloudflare Workers.
// Keeps profiles, favorites, My List, Continue watching and list settings the same on every
// device that uses the same sync code. Each setting carries the time it last changed; the newer
// one wins. Resume points merge one title at a time, and "watched" only ever grows.
//
// Setup: paste this file into a Worker, and bind a KV namespace to it with the variable name SYNC.
// Provider logins are never sent here. Only a hash of each sync code is stored.

const CODE = /^[A-HJ-NP-Z2-9]{10}$/
const MAX_BYTES = 2 * 1024 * 1024

const HEADERS = {
  "content-type": "application/json",
  "cache-control": "no-store",
  "access-control-allow-origin": "*",
  "access-control-allow-headers": "content-type",
  "access-control-allow-methods": "GET, POST, OPTIONS",
}

const reply = (body, status = 200) => new Response(JSON.stringify(body), { status, headers: HEADERS })

const isStamped = (x) => !!x && typeof x === "object" && typeof x.t === "number" && "v" in x

function newer(a, b) {
  if (!a) return b
  if (!b) return a
  return b.t > a.t ? b : a
}

function mergeProgress(a = {}, b = {}) {
  const out = { ...a }
  for (const [k, v] of Object.entries(b)) {
    if (!v || typeof v.t !== "number") continue
    if (!out[k] || v.t > out[k].t) out[k] = v
  }
  // Keep the 60 most recent, removals included, so the record can't grow without end.
  const keys = Object.keys(out).sort((x, y) => out[y].t - out[x].t)
  for (const k of keys.slice(60)) delete out[k]
  return out
}

// On a device's first sync with a code, lists are combined instead of the newer one replacing the other.
const itemKey = (x) => (x && typeof x === "object" ? (x.key ?? `${x.kind}:${x.id}`) : String(x))
const JOIN_UNION = new Set(["favorites", "hiddenChannels", "teams", "recent"])
function unionList(x, y) {
  const seen = new Set()
  const v = [...(Array.isArray(y.v) ? y.v : []), ...(Array.isArray(x.v) ? x.v : [])].filter((it) => !seen.has(itemKey(it)) && seen.add(itemKey(it)))
  return { t: Math.max(x.t, y.t) + 1, v }
}

function mergeProfile(a = {}, b = {}, join = false) {
  const out = {}
  for (const f of new Set([...Object.keys(a), ...Object.keys(b)])) {
    if (f === "progress") {
      out.progress = mergeProgress(a.progress, b.progress)
      continue
    }
    const x = isStamped(a[f]) ? a[f] : undefined
    const y = isStamped(b[f]) ? b[f] : undefined
    if (f === "watched" && x && y) {
      const set = new Set([...(x.v || []), ...(y.v || [])])
      out[f] = { t: Math.max(x.t, y.t), v: [...set] }
      continue
    }
    if (join && JOIN_UNION.has(f) && x && y) {
      out[f] = unionList(x, y)
      continue
    }
    const pick = newer(x, y)
    if (pick) out[f] = pick
  }
  return out
}

function mergeProfiles(a, b) {
  if (!a) return b
  if (!b) return a
  const byId = new Map()
  for (const list of [a, b]) for (const p of list.v || []) {
    const pt = typeof p.t === "number" ? p.t : list.t // older clients: fall back to the list's time
    const cur = byId.get(p.id)
    if (!cur || pt > cur.t) byId.set(p.id, { ...p, t: pt })
  }
  const order = (b.t > a.t ? [b, a] : [a, b]).flatMap((l) => (l.v || []).map((p) => p.id))
  return { t: Math.max(a.t, b.t), v: [...new Set(order)].map((id) => byId.get(id)) }
}

export function merge(a, b, join = false) {
  const out = { v: 1, p: {} }
  out.profiles = mergeProfiles(a.profiles, b.profiles)
  const deleted = { ...(a.deleted || {}) }
  for (const [id, t] of Object.entries(b.deleted || {})) deleted[id] = Math.max(deleted[id] || 0, t)
  out.deleted = deleted
  const alive = new Map(((out.profiles && out.profiles.v) || []).filter((p) => !(deleted[p.id] && deleted[p.id] >= p.t)).map((p) => [p.id, p]))
  for (const id of new Set([...Object.keys(a.p || {}), ...Object.keys(b.p || {})])) {
    // A deleted profile stays gone unless that profile itself was changed after it was deleted.
    if (deleted[id] && !alive.has(id)) continue
    out.p[id] = mergeProfile((a.p || {})[id], (b.p || {})[id], join)
  }
  if (out.profiles) out.profiles = { t: out.profiles.t, v: out.profiles.v.filter((p) => alive.has(p.id)) }
  return out
}

// A device with its clock set far ahead would otherwise win every change, forever.
function clampTimes(state, limit) {
  const fix = (o) => {
    if (o && typeof o === "object" && typeof o.t === "number" && o.t > limit) o.t = limit
  }
  fix(state.profiles)
  for (const p of (state.profiles && state.profiles.v) || []) fix(p)
  for (const id of Object.keys(state.deleted || {})) if (state.deleted[id] > limit) state.deleted[id] = limit
  for (const fields of Object.values(state.p || {})) {
    for (const [f, v] of Object.entries(fields || {})) {
      if (f === "progress") for (const e of Object.values(v || {})) fix(e)
      else fix(v)
    }
  }
  return state
}

const valid = (x) => !!x && typeof x === "object" && x.v === 1 && !!x.p && typeof x.p === "object"

async function hash(code) {
  const bytes = await crypto.subtle.digest("SHA-256", new TextEncoder().encode("couch-tv:" + code))
  return [...new Uint8Array(bytes)].map((b) => b.toString(16).padStart(2, "0")).join("")
}

export default {
  async fetch(req, env) {
    if (req.method === "OPTIONS") return new Response(null, { status: 204, headers: HEADERS })
    if (!env.SYNC) return reply({ error: "The SYNC storage isn't connected to this Worker yet" }, 500)
    if (req.method === "GET") return reply({ ok: true, service: "couch-tv-sync", v: 1 })
    if (req.method !== "POST") return reply({ error: "Use POST" }, 405)

    const raw = await req.text()
    if (raw.length > MAX_BYTES) return reply({ error: "Too much data" }, 413)
    let body
    try {
      body = JSON.parse(raw)
    } catch {
      return reply({ error: "Not JSON" }, 400)
    }
    const code = String(body.code || "").toUpperCase().replace(/[^A-Z0-9]/g, "")
    if (!CODE.test(code)) return reply({ error: "That sync code doesn't look right" }, 400)
    if (body.state !== undefined && !valid(body.state)) return reply({ error: "Bad state" }, 400)

    const key = await hash(code)
    const storedText = await env.SYNC.get(key)
    let current = { v: 1, p: {} }
    try {
      const parsed = storedText ? JSON.parse(storedText) : null
      if (valid(parsed)) current = parsed
    } catch {
      /* start over */
    }
    const merged = body.state ? merge(current, clampTimes(body.state, Date.now() + 10 * 60_000), body.join === true) : current
    const text = JSON.stringify(merged)
    // Only write when something changed; the free plan allows a limited number of writes a day.
    if (body.state && text !== storedText) {
      try {
        await env.SYNC.put(key, text)
      } catch {
        return new Response(`{"ok":true,"saved":false,"state":${text}}`, { headers: HEADERS })
      }
    }
    return new Response(text.length ? `{"ok":true,"state":${text}}` : "{}", { headers: HEADERS })
  },
}
