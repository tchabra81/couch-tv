import { useEffect, useMemo, useRef, useState } from "preact/hooks"
import * as S from "../data/store"
import * as A from "../data/arrange"
import * as Sp from "../data/sports"
import { cachedGuide, clock, current, nowSeconds, progress, upcoming } from "../data/guide"
import type { LiveChannel, Section } from "../data/types"
import { ALL, savedChannel } from "../data/types"
import { streamUrl } from "../data/urls"
import { attach } from "../player"
import { Bar, ChannelLogo, Loading, Problem, channelMenu, playChannel, useCompact, useGrow, useGuides, useLibrary, useMenuGesture, useStore, useTick } from "../ui/common"
import { Icon } from "../ui/icons"
import { nav, useNav } from "../ui/nav"

const FAV = "fav"
const RECENT = "recent"
let lastPill: string | null = null

export function Live() {
  useStore()
  const { data, error, reload } = useLibrary("live")
  if (!data && error) return <Problem text={error} onRetry={reload} />
  if (!data) return <Loading text="Loading channels…" />
  return <LiveBody s={data} />
}

function LiveBody({ s }: { s: Section<LiveChannel> }) {
  const compact = useCompact()
  const favs = S.favoritesOf("LIVE")
  const cats = A.categories("LIVE", s)
  const [pill, setPill] = useState<string>(() => lastPill ?? (favs.length ? FAV : cats[0]?.id ?? ALL))
  useEffect(() => void (lastPill = pill), [pill])

  const byId = useMemo(() => new Map(s.items.map((c) => [String(c.id), c])), [s])
  const v = S.storeVersion()
  const list = useMemo<LiveChannel[]>(() => {
    if (pill === FAV) return favs.map((f) => byId.get(f.id)).filter(Boolean) as LiveChannel[]
    if (pill === RECENT) return S.recentChannels().map((f) => byId.get(f.id)).filter((c) => c && A.isChannelShown(c)) as LiveChannel[]
    return A.channels(s, pill)
  }, [pill, s, v])
  const pillName = pill === FAV ? "Favorites" : pill === RECENT ? "Recent" : pill === ALL ? "All channels" : cats.find((c) => c.id === pill)?.name ?? "Channels"

  return (
    <div class="live">
      <div class="pills">
        <button class={`pill${pill === FAV ? " on" : ""}`} onClick={() => setPill(FAV)}>★ Favorites</button>
        <button class={`pill${pill === RECENT ? " on" : ""}`} onClick={() => setPill(RECENT)}>Recent</button>
        <button class={`pill${pill === ALL ? " on" : ""}`} onClick={() => setPill(ALL)}>All</button>
        {cats.map((c) => (
          <button key={c.id} class={`pill${pill === c.id ? " on" : ""}`} onClick={() => setPill(c.id)}>{c.name}</button>
        ))}
        <button class="pill" onClick={() => nav.push({ type: "edit-categories", kind: "LIVE" })}>✎ Edit categories</button>
      </div>
      {list.length === 0 ? (
        <div style={{ position: "relative", flex: 1 }}>
          <div class="center-state"><div class="inner">
            <div style={{ fontSize: 18, color: "var(--text)", fontWeight: 700 }}>{pill === FAV ? "No favorite channels yet" : "Nothing here"}</div>
            <div>{pill === FAV ? (compact ? "Press and hold a channel to add it to Favorites." : "Right-click a channel, or pick one and press ☆ Favorite.") : "This group is empty or hidden."}</div>
          </div></div>
        </div>
      ) : pill === FAV && !compact ? (
        <FavoritesGuide list={list} s={s} />
      ) : (
        <ListLayout key={pill} list={list} s={s} groupName={pillName} compact={compact} />
      )}
    </div>
  )
}

// ---------- list + preview ----------

function ListLayout({ list, s, groupName, compact }: { list: LiveChannel[]; s: Section<LiveChannel>; groupName: string; compact: boolean }) {
  const [sel, setSel] = useState<LiveChannel>(list[0])
  const [n, grow] = useGrow(list.length, 80)
  useTick()
  useGuides(list.slice(Math.max(0, n - 80), n).map((c) => c.id))
  useGuides([sel.id])
  const selIdx = useRef(0)
  useEffect(() => {
    // If the picked channel goes away (hidden, unfavorited), stay at the same spot in the list.
    const i = list.indexOf(sel)
    if (i >= 0) selIdx.current = i
    else setSel(list[Math.min(selIdx.current, list.length - 1)] ?? list[0])
  }, [list, sel])

  const choose = (c: LiveChannel) => {
    if (compact || c === sel) playChannel(c, list, groupName)
    else setSel(c)
  }
  const onScroll = (e: Event) => {
    const el = e.currentTarget as HTMLElement
    if (el.scrollTop + el.clientHeight > el.scrollHeight - 800) grow()
  }

  return (
    <div class="live-body">
      <div class="channel-list" onScroll={onScroll}>
        {list.slice(0, n).map((c) => (
          <ChannelRow key={c.id} c={c} on={!compact && c === sel} onClick={() => choose(c)} onMenu={() => channelMenu(c)} />
        ))}
      </div>
      {!compact && (
        <div class="preview-side">
          <Preview channel={sel} onOpen={() => playChannel(sel, list, groupName)} />
          <InfoBlock c={sel} s={s} onWatch={() => playChannel(sel, list, groupName)} />
        </div>
      )}
    </div>
  )
}

export function ChannelRow({ c, on, onClick, onMenu }: { c: LiveChannel; on: boolean; onClick: () => void; onMenu?: () => void }) {
  const now = current(cachedGuide(c.id))
  const fav = S.isFavorite(`LIVE:${c.id}`)
  const ref = useRef<HTMLButtonElement>(null)
  useEffect(() => {
    if (on) ref.current?.scrollIntoView({ block: "nearest" })
  }, [on])
  return (
    <button ref={ref} class={`ch-row${on ? " on" : ""}`} onClick={onClick} {...useMenuGesture(onMenu)}>
      <span class="num">{c.num > 0 ? c.num : ""}</span>
      <span class="lg"><ChannelLogo name={c.name} src={c.icon} /></span>
      <span class="txt">
        <span class="name">{c.name}</span>
        <span class="now">{now ? `${now.title}` : " "}</span>
      </span>
      {fav && <span class="fav">★</span>}
      {now && <Bar value={progress(now)} />}
    </button>
  )
}

function InfoBlock({ c, s, onWatch }: { c: LiveChannel; s: Section<LiveChannel>; onWatch: () => void }) {
  const list = cachedGuide(c.id)
  const now = current(list)
  const next = upcoming(list)[0]
  const fav = S.isFavorite(`LIVE:${c.id}`)
  const game = Sp.gameForChannel(c, s)
  const compact = useCompact()
  return (
    <div class="info-block">
      <div class="ch">{c.num > 0 ? `Ch ${c.num} · ` : ""}{c.name}</div>
      <h2>{now?.title ?? c.name}</h2>
      {now && (
        <div class="times">
          <span>{clock(now.start)}</span>
          <Bar value={progress(now)} />
          <span>{clock(now.end)}</span>
          <span>· {Math.max(1, Math.round((now.end - nowSeconds()) / 60))} min left</span>
        </div>
      )}
      {game && <div style={{ marginTop: 10 }}><span class="score-pill">{Sp.scoreLine(game)}</span> <span class="muted" style={{ fontSize: 12 }}>{game.detail}</span></div>}
      {next && <div class="next"><b>NEXT</b>{clock(next.start)}  {next.title}</div>}
      {now?.description && <p>{now.description}</p>}
      <div class="actions">
        <button class="btn primary" onClick={onWatch}><Icon.play /> Watch</button>
        <button class="btn" onClick={() => nav.toast(S.toggleFavorite(savedChannel(c)) ? "Added to Favorites" : "Removed from Favorites")}>{fav ? "★ Favorite" : "☆ Favorite"}</button>
        {!compact && !S.oneStream() && <button class="btn" onClick={() => nav.multiview([savedChannel(c)])}><Icon.grid /> Multiview</button>}
        <button class="btn round" onClick={() => channelMenu(c)} aria-label="More"><Icon.more /></button>
      </div>
    </div>
  )
}

/** A small live picture of the picked channel. It stops whenever the full player opens, since plans often allow one stream. */
export function Preview({ channel, onOpen, big }: { channel: LiveChannel; onOpen: () => void; big?: boolean }) {
  const st = useNav()
  const mode = S.settings.get().preview
  const ref = useRef<HTMLVideoElement>(null)
  const [state, setState] = useState<"idle" | "loading" | "playing" | "error">("idle")
  const [msg, setMsg] = useState("")
  const blocked = !!st.player || !!st.multiview || st.pages.length > 0 || mode === "off" || document.visibilityState === "hidden"
  useEffect(() => {
    if (blocked || !ref.current) return setState("idle")
    let handle: { destroy: () => void } | null = null
    setState("loading")
    const t = window.setTimeout(() => {
      const url = streamUrl(savedChannel(channel))
      if (url === "demo") return setState("idle")
      handle = attach(ref.current!, url, {
        live: true,
        muted: mode === "muted",
        onPlaying: () => setState("playing"),
        onError: (m) => {
          setState("error")
          setMsg(m)
        },
      })
    }, 650)
    return () => {
      window.clearTimeout(t)
      handle?.destroy()
    }
  }, [channel.id, blocked, mode])

  return (
    <div class="preview" style={big ? { maxHeight: "none" } : undefined} onDblClick={onOpen}>
      <video ref={ref} />
      {state !== "playing" && (
        <div class="art">
          <ChannelLogo name={channel.name} src={channel.icon} />
        </div>
      )}
      <span class="badge">LIVE</span>
      {state === "loading" && <span class="msg">Tuning in…</span>}
      {state === "error" && <span class="msg">{msg}</span>}
      {state === "playing" && mode === "muted" && <span class="tag"><Icon.mute /> Muted preview</span>}
      <button class="btn round small expand" style={{ width: 34, background: "rgba(0,0,0,.55)" }} onClick={onOpen} aria-label="Full screen"><Icon.expand /></button>
    </div>
  )
}

// ---------- favorites guide ----------

const WINDOW = 3 * 3600

function FavoritesGuide({ list, s }: { list: LiveChannel[]; s: Section<LiveChannel> }) {
  const [sel, setSel] = useState<LiveChannel>(list[0])
  useTick()
  useGuides(list.map((c) => c.id))
  const selIdx = useRef(0)
  useEffect(() => {
    // If the picked channel goes away (hidden, unfavorited), stay at the same spot in the list.
    const i = list.indexOf(sel)
    if (i >= 0) selIdx.current = i
    else setSel(list[Math.min(selIdx.current, list.length - 1)] ?? list[0])
  }, [list, sel])
  const now = nowSeconds()
  const start = Math.floor(now / 1800) * 1800
  const end = start + WINDOW
  const pct = (t: number) => ((Math.max(start, Math.min(end, t)) - start) / WINDOW) * 100
  const marks = [0, 1, 2, 3, 4, 5].map((i) => start + i * 1800)
  const watch = (c: LiveChannel) => playChannel(c, list, "Favorites")
  const pick = (c: LiveChannel) => (c === sel ? watch(c) : setSel(c))

  return (
    <>
      <div class="guide-top">
        <Preview channel={sel} onOpen={() => watch(sel)} />
        <InfoBlock c={sel} s={s} onWatch={() => watch(sel)} />
      </div>
      <div class="guide">
        <div class="guide-head">
          <div style={{ position: "absolute", left: 208, right: 0, top: 0, bottom: 0 }}>
            {marks.map((m) => <span key={m} style={{ left: `${pct(m)}%` }}>{clock(m)}</span>)}
          </div>
        </div>
        <div style={{ position: "relative" }}>
          <div style={{ position: "absolute", left: 208, right: 0, top: -24, bottom: 0, pointerEvents: "none" }}>
            <div class="now-line" style={{ left: `${pct(now)}%` }} />
          </div>
          {list.map((c) => {
            const entries = (cachedGuide(c.id) ?? []).filter((e) => e.end > start && e.start < end)
            return (
              <div class={`guide-row${c === sel ? " on" : ""}`} key={c.id}>
                <div class="who" onClick={() => pick(c)} onContextMenu={(e) => (e.preventDefault(), channelMenu(c))}>
                  <span class="num">{c.num > 0 ? c.num : ""}</span>
                  <span class="lg"><ChannelLogo name={c.name} src={c.icon} /></span>
                  <b>{c.name}</b>
                </div>
                <div class="cells">
                  {entries.length === 0 ? (
                    <div class={`cell${c === sel ? " sel" : ""}`} style={{ left: 0, right: 0 }} onClick={() => pick(c)}><span>{c.name}</span></div>
                  ) : (
                    entries.map((e) => {
                      const isNow = e.start <= now && e.end > now
                      return (
                        <div key={e.start} class={`cell${isNow ? " now" : ""}${isNow && c === sel ? " sel" : ""}`} title={`${clock(e.start)}–${clock(e.end)}  ${e.title}`}
                          style={{ left: `calc(${pct(e.start)}% + 2px)`, width: `calc(${pct(e.end) - pct(e.start)}% - 4px)` }} onClick={() => pick(c)}>
                          <span>{e.title}</span>
                        </div>
                      )
                    })
                  )}
                </div>
              </div>
            )
          })}
        </div>
      </div>
    </>
  )
}
