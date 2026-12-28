import { useEffect, useRef, useState } from "preact/hooks"
import * as S from "../data/store"
import { cachedGuide, current } from "../data/guide"
import type { SavedItem } from "../data/types"
import { keyOf } from "../data/types"
import { streamUrl } from "../data/urls"
import { attach } from "../player"
import { useGuides, useStore } from "../ui/common"
import { Icon } from "../ui/icons"
import { nav } from "../ui/nav"

export function Multiview({ start }: { start: SavedItem[] }) {
  useStore()
  const [items, setItems] = useState<SavedItem[]>(start.slice(0, 4))
  const [audio, setAudio] = useState(0)
  const [layout, setLayout] = useState<"grid" | "main">("grid")
  const limit = S.settings.get().maxConnections
  useGuides(items.map((i) => Number(i.id)))

  const add = () => {
    const have = new Set(items.map(keyOf))
    const pool = [...S.favoritesOf("LIVE"), ...S.recentChannels()].filter((c, i, a) => !have.has(keyOf(c)) && a.findIndex((x) => x.id === c.id) === i)
    if (!pool.length) return nav.toast("Add some favorite channels first, or watch a few channels.")
    nav.sheet({ title: "Add a channel", items: pool.slice(0, 30).map((c) => ({ label: c.title, run: () => setItems((l) => [...l, c].slice(0, 4)) })) })
  }
  const remove = (i: number) => {
    setItems((l) => l.filter((_, j) => j !== i))
    setAudio((a) => (a === i ? 0 : a > i ? a - 1 : a))
  }
  const toMain = (i: number) => {
    setItems((l) => [l[i], ...l.filter((_, j) => j !== i)])
    setAudio(0)
    setLayout("main")
  }

  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        if (nav.get().sheet) nav.sheet(null)
        else nav.multiview(null)
      }
      else if (/^[1-4]$/.test(e.key) && Number(e.key) <= items.length) setAudio(Number(e.key) - 1)
    }
    window.addEventListener("keydown", key)
    return () => window.removeEventListener("keydown", key)
  }, [items.length])

  const tiles = items.length < 4 ? [...items, null] : items
  return (
    <>
      <div class={`mv ${layout === "main" && items.length > 1 ? "main" : "grid"}`}>
        {tiles.map((it, i) =>
          it ? (
            <Tile key={keyOf(it)} item={it} sound={i === audio} onSound={() => setAudio(i)} onRemove={() => remove(i)} onMain={() => toMain(i)}
              onFull={() => nav.play({ item: it })} />
          ) : (
            <div class="tile add" key="add" onClick={add}><div class="plus"><i>+</i>Add a channel</div></div>
          ),
        )}
      </div>
      <div class="mv-bar">
        <button class="btn small" onClick={() => nav.multiview(null)}><Icon.back /> Exit</button>
        <button class={`btn small${layout === "grid" ? " primary" : ""}`} onClick={() => setLayout("grid")}><Icon.grid /> Grid</button>
        <button class={`btn small${layout === "main" ? " primary" : ""}`} onClick={() => setLayout("main")}><Icon.pip /> Main + side</button>
        {limit > 0 && items.length > limit && <span class="muted" style={{ alignSelf: "center", fontSize: 12, padding: "0 8px" }}>Your plan allows {limit} stream{limit === 1 ? "" : "s"} at once</span>}
      </div>
    </>
  )
}

function Tile({ item, sound, onSound, onRemove, onMain, onFull }: { item: SavedItem; sound: boolean; onSound: () => void; onRemove: () => void; onMain: () => void; onFull: () => void }) {
  const ref = useRef<HTMLVideoElement>(null)
  const [msg, setMsg] = useState<string | null>("Tuning in…")
  useEffect(() => {
    const url = streamUrl(item)
    if (url === "demo") return setMsg("Demo channel")
    // A short pause lets the player's or preview's stream close first, for one-stream plans.
    let h: { destroy: () => void } | null = null
    const t = window.setTimeout(() => {
      h = attach(ref.current!, url, { live: true, muted: true, onPlaying: () => setMsg(null), onError: setMsg })
    }, 350)
    return () => {
      window.clearTimeout(t)
      h?.destroy()
    }
  }, [item.id])
  useEffect(() => {
    if (ref.current) ref.current.muted = !sound
  }, [sound])
  const now = current(cachedGuide(Number(item.id)))
  return (
    <div class="tile" onClick={onSound}>
      <video ref={ref} muted />
      {msg && <div class="msg">{msg}</div>}
      {sound && <div class="ring" />}
      <div class={`snd${sound ? " on" : ""}`}>{sound ? <Icon.sound /> : <Icon.mute />}</div>
      <div class="tools" onClick={(e) => e.stopPropagation()}>
        <button class="btn small" onClick={onFull}><Icon.expand /></button>
        <button class="btn small" onClick={onMain}>Make main</button>
        <button class="btn small" onClick={onRemove}><Icon.close /></button>
      </div>
      <div class="lbl"><span>{item.title}</span><b>{now?.title ?? ""}</b></div>
    </div>
  )
}
