import { getStore } from "@netlify/blobs"
import type { Config, Context } from "@netlify/functions"
import { createHash } from "node:crypto"
import { empty, merge, valid } from "./merge.mts"

const CODE = /^[A-HJ-NP-Z2-9]{10}$/
const MAX_BYTES = 2 * 1024 * 1024

const headers = {
  "content-type": "application/json",
  "cache-control": "no-store",
  "access-control-allow-origin": "*",
  "access-control-allow-headers": "content-type",
  "access-control-allow-methods": "GET, POST, OPTIONS",
}

const reply = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers })

export default async (req: Request, _context: Context) => {
  if (req.method === "OPTIONS") return new Response(null, { status: 204, headers })
  if (req.method === "GET") return reply({ ok: true, service: "couch-tv-sync", v: 1 })
  if (req.method !== "POST") return reply({ error: "Use POST" }, 405)

  const raw = await req.text()
  if (raw.length > MAX_BYTES) return reply({ error: "Too much data" }, 413)
  let body: { code?: string; state?: unknown }
  try {
    body = JSON.parse(raw)
  } catch {
    return reply({ error: "Not JSON" }, 400)
  }
  const code = String(body.code ?? "").toUpperCase().replace(/[^A-Z0-9]/g, "")
  if (!CODE.test(code)) return reply({ error: "That sync code doesn't look right" }, 400)
  const incoming = body.state
  if (incoming !== undefined && !valid(incoming)) return reply({ error: "Bad state" }, 400)

  // The code itself is never stored, only a hash of it.
  const key = createHash("sha256").update("couch-tv:" + code).digest("hex")
  const store = getStore({ name: "couch-tv-sync", consistency: "strong" })
  const stored = (await store.get(key, { type: "json" })) as unknown
  const current = valid(stored) ? stored : empty()
  const merged = incoming ? merge(current, incoming) : current
  if (incoming) await store.setJSON(key, merged, { metadata: { updated: Date.now() } })
  return reply({ ok: true, state: merged })
}

export const config: Config = { path: "/api/sync" }
