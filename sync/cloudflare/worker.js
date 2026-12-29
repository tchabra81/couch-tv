// Couch TV sync service, for Cloudflare Workers.
// Keeps profiles, favorites, My List, Continue watching and list settings the same on every
// device that uses the same sync code. Each setting carries the time it last changed; the newer
// one wins. Resume points merge one title at a time, and "watched" only ever grows.
//
// Setup: paste this file into a Worker, and bind a KV namespace to it with the variable name SYNC.
// Provider logins are never sent here. Only a hash of each sync code is stored.
//
// Posters, descriptions and trailers: add your free TMDB key to this Worker as a secret named TMDB_KEY
// (Settings, then Variables and Secrets). Either TMDB's "API Key" or its longer "API Read Access Token"
// works. The key stays here; the apps only ever talk to this Worker.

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


// ---------------- Posters, details and trailers (TMDB) ----------------
const TMDB = "https://api.themoviedb.org/3"
const HOUR = 3600
const KINDS = new Set(["movie", "tv"])
const json = (body, maxAge = 0, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { ...HEADERS, "cache-control": maxAge ? `public, max-age=${maxAge}` : "no-store" } })

async function tmdb(env, path, params = {}) {
  const key = String(env.TMDB_KEY || "").trim()
  const url = new URL(TMDB + path)
  for (const [k, v] of Object.entries(params)) if (v !== undefined && v !== null && v !== "") url.searchParams.set(k, String(v))
  if (!url.searchParams.has("language")) url.searchParams.set("language", "en-US")
  const headers = { accept: "application/json" }
  if (key.startsWith("eyJ")) headers.authorization = "Bearer " + key
  else url.searchParams.set("api_key", key)
  const res = await fetch(url.toString(), { headers })
  if (res.status === 401) throw new Error("key")
  // Busy or down: an error, so the apps ask again later instead of keeping "no match".
  if (res.status === 429 || res.status >= 500) throw new Error("busy")
  if (!res.ok) return null
  return res.json()
}

const year = (d) => (d && /^\d{4}/.test(d) ? Number(d.slice(0, 4)) : undefined)
const one = (n) => (typeof n === "number" ? Math.round(n * 10) / 10 : undefined)
function brief(x, kind) {
  if (!x || !x.id) return null
  return {
    id: x.id,
    t: kind === "tv" ? x.name : x.title,
    y: year(kind === "tv" ? x.first_air_date : x.release_date),
    p: x.poster_path || undefined,
    b: x.backdrop_path || undefined,
    r: x.vote_count >= 20 ? one(x.vote_average) : undefined,
    n: x.vote_count || 0,
    o: x.overview || undefined,
    g: x.genre_ids || (x.genres || []).map((g) => g.id),
  }
}

const norm = (s) => String(s || "").toLowerCase().normalize("NFKD").replace(/[\u0300-\u036f]/g, "").replace(/&/g, "and").replace(/[^a-z0-9]+/g, "")

// Finds the best TMDB entry for a title from the provider's list. At most two TMDB requests a title,
// so a batch of 20 stays within the free plan's 50 subrequests.
async function matchOne(env, kind, it) {
  let tried = false
  if (it.id && /^\d+$/.test(String(it.id))) {
    const x = await tmdb(env, `/${kind}/${it.id}`)
    if (x) return brief(x, kind)
    tried = true
  }
  const q = String(it.q || "").slice(0, 120).trim()
  if (!q) return null
  const y = Number(it.y) || undefined
  const yearKey = kind === "tv" ? "first_air_date_year" : "year"
  // After a wrong provider id, one search without the year filter (the year still counts in the score).
  let res = await tmdb(env, `/search/${kind}`, { query: q, [yearKey]: tried ? undefined : y, include_adult: "false" })
  if (y && !tried && (!res || !res.results || !res.results.length)) res = await tmdb(env, `/search/${kind}`, { query: q, include_adult: "false" })
  const list = (res && res.results) || []
  if (!list.length) return null
  const want = norm(q)
  const titleOf = (x) => (kind === "tv" ? x.name : x.title)
  const origOf = (x) => (kind === "tv" ? x.original_name : x.original_title)
  const yearOf = (x) => year(kind === "tv" ? x.first_air_date : x.release_date)
  const score = (x, i) =>
    (norm(titleOf(x)) === want || norm(origOf(x)) === want ? 4 : 0) +
    (y && yearOf(x) === y ? 3 : y && yearOf(x) && Math.abs(yearOf(x) - y) === 1 ? 1 : 0) +
    Math.min(2, (x.vote_count || 0) / 500) -
    i * 0.3
  const best = list.slice(0, 8).map((x, i) => [x, score(x, i)]).sort((a, b) => b[1] - a[1])[0][0]
  return brief(best, kind)
}

async function details(env, kind, id) {
  const extra = kind === "tv" ? "aggregate_credits,videos,images,content_ratings" : "credits,videos,images,release_dates"
  const x = await tmdb(env, `/${kind}/${id}`, { append_to_response: extra, include_image_language: "en,null" })
  if (!x) return null
  const out = brief(x, kind)
  out.tag = x.tagline || undefined
  out.gen = (x.genres || []).map((g) => g.name)
  out.rt = kind === "tv" ? (x.episode_run_time || [])[0] : x.runtime || undefined
  const logos = ((x.images && x.images.logos) || []).filter((l) => l.iso_639_1 === "en" || !l.iso_639_1)
  const logo = logos.find((l) => /\.png$/.test(l.file_path)) || logos[0]
  out.logo = logo ? logo.file_path : undefined
  if (kind === "tv") {
    const us = ((x.content_ratings && x.content_ratings.results) || []).find((c) => c.iso_3166_1 === "US")
    out.cert = (us && us.rating) || undefined
    out.cast = ((x.aggregate_credits && x.aggregate_credits.cast) || []).slice(0, 10).map((c) => ({ n: c.name, c: ((c.roles || [])[0] || {}).character || "", p: c.profile_path || undefined }))
    out.by = (x.created_by || []).map((c) => c.name).slice(0, 2).join(", ") || undefined
    out.seasons = x.number_of_seasons || undefined
  } else {
    const us = ((x.release_dates && x.release_dates.results) || []).find((c) => c.iso_3166_1 === "US")
    const cert = us && (us.release_dates || []).map((d) => d.certification).find((c) => c)
    out.cert = cert || undefined
    out.cast = ((x.credits && x.credits.cast) || []).slice(0, 10).map((c) => ({ n: c.name, c: c.character || "", p: c.profile_path || undefined }))
    const dir = ((x.credits && x.credits.crew) || []).find((c) => c.job === "Director")
    out.by = dir ? dir.name : undefined
    out.col = x.belongs_to_collection ? x.belongs_to_collection.id : undefined
  }
  const vids = ((x.videos && x.videos.results) || []).filter((v) => v.site === "YouTube" && /^[A-Za-z0-9_-]{6,15}$/.test(v.key))
  const rank = (v) => (v.type === "Trailer" ? 4 : v.type === "Teaser" ? 2 : 0) + (v.official ? 1 : 0)
  const trailer = vids.sort((a, b) => rank(b) - rank(a))[0]
  out.trailer = trailer && rank(trailer) >= 2 ? trailer.key : undefined
  return out
}

const LISTS = {
  trending: (kind) => [`/trending/${kind}/week`, 5],
  top_rated: (kind) => [`/${kind}/top_rated`, 10],
  popular: (kind) => [`/${kind}/popular`, 5],
}

// Pages of a list. A wrong key, or every page failing, is an error rather than an empty list the apps would keep.
async function pagesOf(env, path, count, params = {}) {
  let failed = false
  const all = await Promise.all(Array.from({ length: count }, (_, i) => tmdb(env, path, { ...params, page: i + 1 }).catch((e) => {
    if (e && e.message === "key") throw e
    failed = true
    return null
  })))
  if (failed && all.every((r) => !r)) throw new Error("busy")
  return all
}

async function list(env, kind, name) {
  const [path, pages] = LISTS[name](kind)
  const all = await pagesOf(env, path, pages)
  const seen = new Set()
  return all.flatMap((r) => (r && r.results) || []).filter((x) => !seen.has(x.id) && seen.add(x.id)).map((x) => brief(x, kind)).map(({ o, ...rest }) => rest)
}

// "In the mood for…": popular titles of a kind, for the apps to match against the library.
const MOODS = {
  funny: { with_genres: "35" },
  edge: { with_genres: "53|28|80" },
  feelgood: { with_genres: "10751|16|10402" },
  date: { with_genres: "10749" },
  scary: { with_genres: "27" },
  short: { "with_runtime.gte": 60, "with_runtime.lte": 100 },
  big: { with_genres: "28|12|878" },
  acclaimed: { "vote_average.gte": 7.8, "vote_count.gte": 2000 },
}

async function discover(env, kind, mood) {
  const params = { sort_by: "popularity.desc", "vote_count.gte": 150, include_adult: "false", ...MOODS[mood] }
  const all = await pagesOf(env, `/discover/${kind}`, 8, params)
  const seen = new Set()
  return all.flatMap((r) => (r && r.results) || []).filter((x) => !seen.has(x.id) && seen.add(x.id)).map((x) => brief(x, kind)).map(({ o, ...rest }) => rest)
}

async function similar(env, kind, id) {
  const all = await pagesOf(env, `/${kind}/${id}/recommendations`, 2)
  return all.flatMap((r) => (r && r.results) || []).map((x) => brief(x, kind)).map(({ o, ...rest }) => rest)
}

// A small page that plays a YouTube trailer. Apps open it so the video has a proper web address
// behind it, which YouTube requires, and so the TV remote can pause and skip through it.
function trailerPage(id) {
  const html = `<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="referrer" content="strict-origin-when-cross-origin"><title>Trailer</title>
<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p{position:fixed;inset:0;width:100%;height:100%;border:0}</style></head>
<body><div id="p"></div><script>
var player;function onYouTubeIframeAPIReady(){player=new YT.Player("p",{videoId:${JSON.stringify(id)},host:"https://www.youtube-nocookie.com",
playerVars:{autoplay:1,playsinline:1,rel:0,modestbranding:1,iv_load_policy:3},events:{onReady:function(e){e.target.playVideo()},
onStateChange:function(e){if(e.data===0&&window.CouchTV)window.CouchTV.ended()},
onError:function(){document.body.innerHTML='<p style="color:#ccc;font:20px sans-serif;text-align:center;margin-top:40vh">This trailer can&#39;t play here.</p>';if(window.CouchTV)window.CouchTV.failed()}}})}
function toggle(){if(!player)return;player.getPlayerState()===1?player.pauseVideo():player.playVideo()}
function skip(s){if(player)player.seekTo(Math.max(0,player.getCurrentTime()+s),true)}
</script><script src="https://www.youtube.com/iframe_api"></script></body></html>`
  return new Response(html, { headers: { "content-type": "text/html; charset=utf-8", "cache-control": "public, max-age=86400" } })
}

async function serveMedia(req, env, url) {
  if (url.pathname === "/trailer") {
    const v = url.searchParams.get("v") || ""
    return /^[A-Za-z0-9_-]{6,15}$/.test(v) ? trailerPage(v) : json({ error: "Bad video" }, 0, 400)
  }
  if (!env.TMDB_KEY) return json({ error: "nokey" }, 0, 503)
  const kind = url.searchParams.get("kind") || "movie"
  if (!KINDS.has(kind)) return json({ error: "Bad kind" }, 0, 400)
  try {
    if (url.pathname === "/tmdb/match" && req.method === "POST") {
      const body = await req.json().catch(() => ({}))
      const items = Array.isArray(body.items) ? body.items.slice(0, 20) : []
      if (body.all === true && items[0] && items[0].q) {
        // "Wrong match?": the top few choices for one title.
        const res = await tmdb(env, `/search/${kind}`, { query: String(items[0].q).slice(0, 120), include_adult: "false" })
        return json({ options: ((res && res.results) || []).slice(0, 8).map((x) => brief(x, kind)) })
      }
      // Any failure fails the batch (502), so the apps try these titles again later instead of keeping "no match".
      const results = await Promise.all(items.map((it) => matchOne(env, kind, it || {})))
      return json({ results })
    }
    const id = url.searchParams.get("id") || ""
    if (url.pathname === "/tmdb/details" && /^\d+$/.test(id)) return json((await details(env, kind, id)) || { error: "Not found" }, 7 * 24 * HOUR)
    if (url.pathname === "/tmdb/similar" && /^\d+$/.test(id)) return json({ results: await similar(env, kind, id) }, 7 * 24 * HOUR)
    const mood = url.searchParams.get("mood") || ""
    if (url.pathname === "/tmdb/discover" && Object.hasOwn(MOODS, mood)) return json({ results: await discover(env, kind, mood) }, 12 * HOUR)
    const name = url.searchParams.get("list") || ""
    if (url.pathname === "/tmdb/list" && Object.hasOwn(LISTS, name)) return json({ results: await list(env, kind, name) }, 6 * HOUR)
  } catch (e) {
    if (e && e.message === "key") return json({ error: "key" }, 0, 502)
    return json({ error: "TMDB didn't answer" }, 0, 502)
  }
  return json({ error: "Not found" }, 0, 404)
}

export default {
  async fetch(req, env) {
    if (req.method === "OPTIONS") return new Response(null, { status: 204, headers: HEADERS })
    const url = new URL(req.url)
    if (url.pathname.startsWith("/tmdb/") || url.pathname === "/trailer") return serveMedia(req, env, url)
    if (req.method === "GET") return reply({ ok: true, service: "couch-tv-sync", v: 2, sync: !!env.SYNC, tmdb: !!env.TMDB_KEY })
    if (!env.SYNC) return reply({ error: "The SYNC storage isn't connected to this Worker yet" }, 500)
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
