import { useMemo, useState } from "preact/hooks"
import * as S from "../data/store"
import { applyTidy, dismissTidy, findTidy, tidyRecord, type GroupId, type TidyGroup } from "../data/tidy"
import { useLibrary, useStore } from "../ui/common"
import { Icon } from "../ui/icons"
import { nav } from "../ui/nav"

function useTidyGroups(): TidyGroup[] | null {
  const live = useLibrary("live")
  const movies = useLibrary("movies")
  const series = useLibrary("series")
  const v = `${S.stamped("hiddenCats", {}).t}|${S.stamped("hiddenChannels", []).t}|${S.currentProfileId()}`
  return useMemo(
    () => (live.data && movies.data && series.data ? findTidy({ live: live.data, movies: movies.data, series: series.data }) : null),
    [live.data, movies.data, series.data, v],
  )
}

const count = (g: TidyGroup) => g.cats.length + g.channels.length

/** A one-time suggestion on Home. */
export function TidyCard() {
  useStore()
  const groups = useTidyGroups()
  if (tidyRecord()?.done || !groups) return null
  const n = groups.filter((g) => g.on).reduce((a, g) => a + count(g), 0)
  if (n < 5) return null
  return (
    <div class="pad">
      <div class="tidy-card">
        <div style={{ flex: 1 }}>
          <b>Tidy your library?</b>
          <span>Hide {n} categories and duplicate channels you'll likely never browse, on every device. You can undo it.</span>
        </div>
        <button class="btn primary small" onClick={() => nav.push({ type: "tidy" })}>Review</button>
        <button class="btn small" onClick={dismissTidy}>Not now</button>
      </div>
    </div>
  )
}

export function TidyPage() {
  useStore()
  const groups = useTidyGroups()
  const [off, setOff] = useState<Set<string>>(new Set())
  const [groupOn, setGroupOn] = useState<Partial<Record<GroupId, boolean>>>({})
  const [open, setOpen] = useState<GroupId | null>(null)
  if (!groups) return <div class="page"><div class="pad muted" style={{ paddingTop: 120 }}>Loading your library…</div></div>
  const isOn = (g: TidyGroup) => groupOn[g.id] ?? g.on
  const picked = groups.filter(isOn)
  const cats = picked.flatMap((g) => g.cats.filter((c) => !off.has(`${c.kind}:${c.id}`)))
  const chans = picked.flatMap((g) => g.channels.filter((c) => !off.has(`ch:${c.id}`)))
  const toggle = (k: string) => setOff((s) => { const n = new Set(s); n.has(k) ? n.delete(k) : n.add(k); return n })
  const total = cats.length + chans.length
  const done = () => {
    applyTidy(cats, chans)
    nav.pop()
    nav.toast(`Hid ${total}. Undo anytime in Settings.`)
  }
  return (
    <div class="page">
      <button class="btn round back" onClick={nav.pop} aria-label="Back"><Icon.back /></button>
      <div class="pad tidy-page">
        <h1 class="h1">Tidy your library</h1>
        <p class="muted">Hide categories you'll never browse. Applies to every device. Change it anytime in Settings.</p>
        {groups.length === 0 && <p>Nothing to tidy. Your library already looks neat.</p>}
        <div class="tidy-groups">
          {groups.map((g) => (
            <div key={g.id} class="tidy-group">
              <div class="row">
                <button class={`check-box${isOn(g) ? " on" : ""}`} onClick={() => setGroupOn((s) => ({ ...s, [g.id]: !isOn(g) }))} aria-label={`Include ${g.title}`}>{isOn(g) ? "✓" : ""}</button>
                <div class="txt" onClick={() => setOpen(open === g.id ? null : g.id)}>
                  <div><b>{g.title}</b><span class="count">{count(g)}</span></div>
                  <span>{g.sub}</span>
                </div>
                <button class="icon-btn" onClick={() => setOpen(open === g.id ? null : g.id)} aria-label="Show the list">{open === g.id ? <Icon.up /> : <Icon.down />}</button>
              </div>
              {open === g.id && (
                <div class="tidy-items">
                  {g.cats.map((c) => {
                    const k = `${c.kind}:${c.id}`
                    return (
                      <label key={k}><input type="checkbox" checked={isOn(g) && !off.has(k)} disabled={!isOn(g)} onChange={() => toggle(k)} />
                        <span>{c.name}</span><em>{c.kind === "LIVE" ? "Live" : c.kind === "MOVIE" ? "Movies" : "Shows"} · {c.count}</em></label>
                    )
                  })}
                  {g.channels.slice(0, 400).map((c) => {
                    const k = `ch:${c.id}`
                    return <label key={k}><input type="checkbox" checked={isOn(g) && !off.has(k)} disabled={!isOn(g)} onChange={() => toggle(k)} /><span>{c.name}</span><em>Channel</em></label>
                  })}
                </div>
              )}
            </div>
          ))}
        </div>
        {groups.length > 0 && (
          <div class="tidy-actions">
            <button class="btn primary" disabled={!total} onClick={done}>Hide {total} {total === 1 ? "item" : "items"}</button>
            <button class="btn" onClick={() => { dismissTidy(); nav.pop() }}>Not now</button>
          </div>
        )}
      </div>
    </div>
  )
}
