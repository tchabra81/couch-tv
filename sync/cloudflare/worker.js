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

function mergeProfile(a = {}, b = {}) {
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
      out[f] = { t: Math.max(x.t, y.t), v: [...set].slice(-3000) }
      continue
    }
    const pick = newer(x, y)
    if (pick) out[f] = pick
  }
  return out
}

export function merge(a, b) {
  const out = { v: 1, p: {} }
  out.profiles = newer(a.profiles, b.profiles)
  const deleted = { ...(a.deleted || {}) }
  for (const [id, t] of Object.entries(b.deleted || {})) deleted[id] = Math.max(deleted[id] || 0, t)
  out.deleted = deleted
  const listed = new Set(((out.profiles && out.profiles.v) || []).map((p) => p.id))
  const profilesT = (out.profiles && out.profiles.t) || 0
  for (const id of new Set([...Object.keys(a.p || {}), ...Object.keys(b.p || {})])) {
    // A deleted profile stays gone unless it was added back after it was deleted.
    if (deleted[id] && !(listed.has(id) && profilesT > deleted[id])) continue
    out.p[id] = mergeProfile((a.p || {})[id], (b.p || {})[id])
  }
  if (out.profiles) out.profiles = { t: out.profiles.t, v: out.profiles.v.filter((p) => !(deleted[p.id] && deleted[p.id] >= out.profiles.t)) }
  return out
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
    const merged = body.state ? merge(current, body.state) : current
    const text = JSON.stringify(merged)
    // Only write when something changed; the free plan allows a limited number of writes a day.
    if (body.state && text !== storedText) await env.SYNC.put(key, text)
    return new Response(text.length ? `{"ok":true,"state":${text}}` : "{}", { headers: HEADERS })
  },
}
