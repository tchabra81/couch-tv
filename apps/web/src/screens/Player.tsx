import { useEffect, useMemo, useRef, useState } from "preact/hooks"
import * as S from "../data/store"
import * as A from "../data/arrange"
import * as Sp from "../data/sports"
import { cachedGuide, clock, current, getGuide, nowSeconds, progress, upcoming } from "../data/guide"
import { library } from "../data/library"
import type { LiveChannel, SavedItem } from "../data/types"
import { ALL, keyOf, savedChannel } from "../data/types"
import { streamUrl } from "../data/urls"
import { attach } from "../player"
import { Bar, useCompact, useGrow, useGuides, useStore, useTick } from "../ui/common"
import { Icon } from "../ui/icons"
import { nav, type PlayRequest } from "../ui/nav"
import { ChannelRow } from "./Live"

export function Player({ req }: { req: PlayRequest }) {
  return req.item.kind === "LIVE" ? <LivePlayer req={req} /> : <VodPlayer req={req} />
}

function useAutoHide(ms = 4000): [boolean, () => void] {
  const [shown, setShown] = useState(true)
  const t = useRef<number | undefined>()
  const poke = () => {
    setShown(true)
    window.clearTimeout(t.current)
    t.current = window.setTimeout(() => setShown(false), ms)
  }
  useEffect(() => {
    poke()
    return () => window.clearTimeout(t.current)
  }, [])
  return [shown, poke]
}

function toggleFullscreen() {
  if (document.fullscreenElement) void document.exitFullscreen().catch(() => {})
  else void document.documentElement.requestFullscreen?.().catch(() => {})
}

// ---------- live ----------

interface Group { id: string; name: string; list: LiveChannel[] }

function LivePlayer({ req }: { req: PlayRequest }) {
  useStore()
  // Keys go to the player, not the button that opened it.
  useEffect(() => (document.activeElement as HTMLElement | null)?.blur(), [])
  useTick(15_000)
  const compact = useCompact()
  const s = library.liveNow
  const byId = useMemo(() => new Map((s?.items ?? []).map((c) => [String(c.id), c])), [s])
  const start = byId.get(req.item.id)
  const [cur, setCur] = useState<SavedItem>(req.item)
  const [error, setError] = useState<string | null>(null)
  const [loading, setLoading] = useState(true)
  const [panel, setPanel] = useState(false)
  const [shown, poke] = useAutoHide()
  const [nonce, setNonce] = useState(0)
  const video = useRef<HTMLVideoElement>(null)

  const queue: LiveChannel[] = useMemo(() => {
    if (req.queue?.length) return req.queue
    const favs = S.favoritesOf("LIVE").map((f) => byId.get(f.id)).filter(Boolean) as LiveChannel[]
    if (start && favs.includes(start)) return favs
    return start && s ? A.channels(s, start.categoryId) : favs
  }, [req, byId])
  const queueName = req.queueName ?? (req.queue ? "Channels" : "Favorites")
  const curChannel = byId.get(cur.id)
  const idx = curChannel ? queue.indexOf(curChannel) : -1

  const guide = cachedGuide(Number(cur.id))
  const now = current(guide)
  const next = upcoming(guide)[0]
  const game = curChannel && s ? Sp.gameForChannel(curChannel, s) : null
  useGuides([Number(cur.id)])

  useEffect(() => {
    S.addRecentChannel(cur)
    setError(null)
    setLoading(true)
    const url = streamUrl(cur)
    if (url === "demo") {
      setLoading(false)
      setError("Demo mode — there's no real video here. Sign in with your provider to watch.")
      return
    }
    // A short pause lets the Live TV preview's stream close first, for one-stream plans.
    let h: { destroy: () => void } | null = null
    const t = window.setTimeout(() => {
      h = attach(video.current!, url, {
        live: true,
        onPlaying: () => setLoading(false),
        onError: (m) => {
          setLoading(false)
          setError(m)
        },
      })
    }, 350)
    return () => {
      window.clearTimeout(t)
      h?.destroy()
    }
  }, [cur.id, nonce])

  const step = (by: number) => {
    if (!queue.length) return
    const i = idx < 0 ? 0 : (idx + by + queue.length) % queue.length
    setCur(savedChannel(queue[i]))
    poke()
  }

  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      if ((e.target as HTMLElement).tagName === "INPUT") return
      if (e.key === "Escape" || e.key === "Backspace") {
        e.preventDefault()
        if (panel) setPanel(false)
        else nav.closePlayer()
      } else if (e.key === "ArrowUp" && !panel) { e.preventDefault(); step(-1) }
      else if (e.key === "ArrowDown" && !panel) { e.preventDefault(); step(1) }
      else if (e.key === "ArrowLeft" && !panel) { e.preventDefault(); setPanel(true) }
      else if (e.key === "ArrowRight" && panel) { e.preventDefault(); setPanel(false) }
      else if (e.key.toLowerCase() === "f") toggleFullscreen()
      else if (e.key.toLowerCase() === "m" && video.current) video.current.muted = !video.current.muted
      else poke()
    }
    window.addEventListener("keydown", key)
    return () => window.removeEventListener("keydown", key)
  }, [panel, idx, queue])

  const fav = S.isFavorite(keyOf(cur))
  return (
    <div class="player" onMouseMove={poke} onClick={() => compact && poke()}>
      <video ref={video} />
      {loading && !error && <div class="err"><div class="spinner" /></div>}
      {error && (
        <div class="err"><div>
          {error}
          <div style={{ marginTop: 14, display: "flex", gap: 8, justifyContent: "center" }}>
            <button class="btn primary small" onClick={() => setNonce((n) => n + 1)}>Try again</button>
            {queue.length > 1 && <button class="btn small" onClick={() => step(1)}>Next channel</button>}
          </div>
        </div></div>
      )}
      <button class={`btn round close${shown || panel ? "" : " hidden"}`} onClick={nav.closePlayer} aria-label="Close"><Icon.back /></button>
      <div class={`ov${shown && !panel ? "" : " off"}`} onClick={(e) => e.stopPropagation()}>
        <div class="line">
          <span class="badge">LIVE</span>
          <span>{curChannel?.num ? `Ch ${curChannel.num} · ` : ""}{cur.title}</span>
          {idx >= 0 && queue.length > 1 && <span class="muted">· {queueName} {idx + 1}/{queue.length}</span>}
        </div>
        <h2>{now?.title ?? cur.title}</h2>
        {game && <div style={{ marginTop: 10, display: "flex", gap: 10, alignItems: "center" }}><span class="score-pill">{Sp.scoreLine(game)}</span><span class="muted" style={{ fontSize: 13 }}>{game.detail}</span></div>}
        {now && (
          <div class="times">
            <span>{clock(now.start)}</span>
            <Bar value={progress(now)} />
            <span>{clock(now.end)}</span>
            <span>· {Math.max(1, Math.round((now.end - nowSeconds()) / 60))} min left</span>
          </div>
        )}
        {next && <div class="next"><b class="muted" style={{ fontSize: 11, letterSpacing: ".08em", marginRight: 6 }}>NEXT</b>{clock(next.start)}  {next.title}</div>}
        <div class="actions">
          {queue.length > 1 && <button class="btn small" onClick={() => step(-1)}><Icon.up /> Prev</button>}
          {queue.length > 1 && <button class="btn small" onClick={() => step(1)}><Icon.down /> Next</button>}
          <button class="btn small" onClick={() => setPanel(true)}><Icon.channels /> Channels</button>
          <button class="btn small" onClick={() => nav.toast(S.toggleFavorite(cur) ? "Added to Favorites" : "Removed from Favorites")}>{fav ? "★ Favorite" : "☆ Favorite"}</button>
          {!compact && <button class="btn small" onClick={() => nav.multiview([cur])}><Icon.grid /> Multiview</button>}
          {!compact && <button class="btn small" onClick={toggleFullscreen}><Icon.expand /> Full screen</button>}
        </div>
        {!compact && <div class="hint">▲▼ change channel · ◀ channel list · F full screen · M mute · Esc back</div>}
      </div>
      {panel && (
        <ChannelPanel
          queue={queue}
          queueName={queueName}
          current={cur}
          onPick={(c) => {
            setCur(savedChannel(c))
            setPanel(false)
            poke()
          }}
          onClose={() => setPanel(false)}
        />
      )}
    </div>
  )
}

function ChannelPanel({ queue, queueName, current: cur, onPick, onClose }: { queue: LiveChannel[]; queueName: string; current: SavedItem; onPick: (c: LiveChannel) => void; onClose: () => void }) {
  const s = library.liveNow
  const byId = useMemo(() => new Map((s?.items ?? []).map((c) => [String(c.id), c])), [s])
  const groups: Group[] = useMemo(() => {
    const out: Group[] = []
    if (queue.length) out.push({ id: "q", name: queueName, list: queue })
    const favs = S.favoritesOf("LIVE").map((f) => byId.get(f.id)).filter(Boolean) as LiveChannel[]
    if (favs.length && queueName !== "Favorites") out.push({ id: "fav", name: "Favorites", list: favs })
    const rec = S.recentChannels().map((f) => byId.get(f.id)).filter(Boolean) as LiveChannel[]
    if (rec.length) out.push({ id: "rec", name: "Recent", list: rec })
    if (s) for (const c of A.categories("LIVE", s)) out.push({ id: c.id, name: c.name, list: A.channels(s, c.id) })
    if (s) out.push({ id: ALL, name: "All channels", list: A.channels(s, ALL) })
    return out
  }, [s, queue])
  const [gi, setGi] = useState(0)
  const g = groups[gi] ?? groups[0]
  const [n, grow] = useGrow(g?.list.length ?? 0, 80)
  const [hi, setHi] = useState(() => Math.max(0, (g?.list ?? []).findIndex((c) => String(c.id) === cur.id)))
  useEffect(() => {
    if (gi > 0) setHi(0)
  }, [gi])
  // Arrow keys move through the list and Enter picks, before the player's own keys see them.
  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      if (!g) return
      if (e.key === "ArrowDown" || e.key === "ArrowUp") {
        e.preventDefault()
        e.stopImmediatePropagation()
        setHi((h) => {
          const next = Math.max(0, Math.min(g.list.length - 1, h + (e.key === "ArrowDown" ? 1 : -1)))
          if (next > n - 10) grow()
          return next
        })
      } else if (e.key === "Enter") {
        e.preventDefault()
        e.stopImmediatePropagation()
        const c = g.list[hi]
        if (c) onPick(c)
      } else if (e.key === "ArrowLeft" || e.key === "ArrowRight") {
        e.preventDefault()
        e.stopImmediatePropagation()
        if (e.key === "ArrowRight" && gi === groups.length - 1) onClose()
        else setGi((x) => (x + (e.key === "ArrowLeft" ? -1 : 1) + groups.length) % groups.length)
      }
    }
    window.addEventListener("keydown", key, true)
    return () => window.removeEventListener("keydown", key, true)
  }, [g, hi, n, gi, groups.length])
  useGuides((g?.list ?? []).slice(Math.max(0, n - 80), n).map((c) => c.id))
  useEffect(() => {
    const t = window.setTimeout(onClose, 20_000)
    return () => window.clearTimeout(t)
  }, [gi, n])
  if (!g) return null
  return (
    <div class="panel" onClick={(e) => e.stopPropagation()}>
      <div class="head">
        <button class="icon-btn" onClick={() => setGi((gi - 1 + groups.length) % groups.length)} aria-label="Previous group"><Icon.back /></button>
        <b>{g.name}</b>
        <button class="icon-btn" onClick={() => setGi((gi + 1) % groups.length)} aria-label="Next group"><Icon.next /></button>
      </div>
      <div class="sub">{g.list.length} channels · {gi + 1} of {groups.length} groups</div>
      <div class="channel-list" onScroll={(e) => {
        const el = e.currentTarget
        if (el.scrollTop + el.clientHeight > el.scrollHeight - 600) grow()
      }}>
        {g.list.slice(0, n).map((c, i) => <ChannelRow key={c.id} c={c} on={i === hi} onClick={() => onPick(c)} />)}
      </div>
    </div>
  )
}

// ---------- movies and episodes ----------

function VodPlayer({ req }: { req: PlayRequest }) {
  const [item, setItem] = useState<SavedItem>(req.item)
  const [startAt, setStartAt] = useState<number | undefined>(req.startAt)
  const [error, setError] = useState<string | null>(null)
  const [nearEnd, setNearEnd] = useState(false)
  const [shown, poke] = useAutoHide(3500)
  const video = useRef<HTMLVideoElement>(null)
  const eps = req.episodes ?? []
  const i = eps.findIndex((e) => e.id === item.id)
  const nextEp = i >= 0 ? eps[i + 1] : undefined

  const save = (final = false) => {
    const v = video.current
    if (v && Number.isFinite(v.duration) && v.duration > 0) S.saveProgress(item, Math.floor(v.currentTime * 1000), Math.floor(v.duration * 1000), final)
  }
  const saveFinal = () => save(true)
  const goNext = () => {
    if (!nextEp) return
    save(true)
    const p = S.progressOf(keyOf(nextEp))
    setStartAt(p?.pos)
    setItem(nextEp)
  }

  useEffect(() => {
    setError(null)
    setNearEnd(false)
    const url = streamUrl(item)
    if (url === "demo") {
      setError("Demo mode — there's no real video here. Sign in with your provider to watch.")
      return
    }
    const v = video.current!
    const h = attach(v, url, { live: false, startAt, onError: setError })
    const t = window.setInterval(() => save(), 10_000)
    const onTime = () => setNearEnd(!!nextEp && Number.isFinite(v.duration) && v.duration - v.currentTime < 60)
    const onEnded = () => {
      save(true)
      if (nextEp) goNext()
    }
    v.addEventListener("timeupdate", onTime)
    v.addEventListener("ended", onEnded)
    v.addEventListener("pause", saveFinal)
    return () => {
      save(true)
      window.clearInterval(t)
      v.removeEventListener("timeupdate", onTime)
      v.removeEventListener("ended", onEnded)
      v.removeEventListener("pause", saveFinal)
      h.destroy()
    }
  }, [item.id])

  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      const v = video.current
      if (e.key === "Escape") nav.closePlayer()
      else if (e.key.toLowerCase() === "f") toggleFullscreen()
      else if (v && e.key === " ") { e.preventDefault(); v.paused ? void v.play() : v.pause() }
      else if (v && e.key === "ArrowRight") { e.preventDefault(); v.currentTime += 10 }
      else if (v && e.key === "ArrowLeft") { e.preventDefault(); v.currentTime -= 10 }
      poke()
    }
    window.addEventListener("keydown", key)
    return () => window.removeEventListener("keydown", key)
  }, [])

  return (
    <div class="player" onMouseMove={poke}>
      <video ref={video} controls />
      {error && <div class="err"><div>{error}</div></div>}
      <div class={`${shown ? "" : "hidden"}`} style={{ position: "absolute", top: "calc(var(--safe-top) + 16px)", left: 16, right: 16, display: "flex", alignItems: "center", gap: 12, zIndex: 6, pointerEvents: "none" }}>
        <button class="btn round" style={{ background: "rgba(0,0,0,.5)", pointerEvents: "auto" }} onClick={nav.closePlayer} aria-label="Close"><Icon.back /></button>
        <div style={{ textShadow: "0 1px 8px #000" }}>
          <div style={{ fontWeight: 800, fontSize: 18 }}>{item.kind === "EPISODE" ? item.sub ?? item.title : item.title}</div>
          {item.kind === "EPISODE" && <div class="muted" style={{ fontSize: 13 }}>{item.label} · {item.title}</div>}
        </div>
      </div>
      {nextEp && (nearEnd || shown) && (
        <button class="btn primary" style={{ position: "absolute", right: 24, bottom: 90, zIndex: 6 }} onClick={goNext}>
          Next episode <Icon.next />
        </button>
      )}
    </div>
  )
}

/** Fetch the guide for the channel being opened so the overlay has something right away. */
export function warm(item: SavedItem) {
  if (item.kind === "LIVE") void getGuide(Number(item.id)).catch(() => {})
}
