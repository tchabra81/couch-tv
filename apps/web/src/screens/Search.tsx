import { useEffect, useMemo, useRef, useState } from "preact/hooks"
import * as S from "../data/store"
import * as A from "../data/arrange"
import { savedMovie, savedShow } from "../data/types"
import { ChannelCard, PosterCard, Rail, channelMenu, openSaved, playChannel, useFiltered, useGuides, useLibrary, useStore, vodMenu } from "../ui/common"
import { Icon } from "../ui/icons"

let lastQuery = ""

export function Search() {
  useStore()
  const [q, setQ] = useState(lastQuery)
  const [typed, setTyped] = useState(lastQuery)
  const live = useLibrary("live")
  const movies = useLibrary("movies")
  const series = useLibrary("series")
  const input = useRef<HTMLInputElement>(null)
  useEffect(() => input.current?.focus(), [])
  useEffect(() => {
    const t = window.setTimeout(() => {
      setQ(typed)
      lastQuery = typed
    }, 220)
    return () => window.clearTimeout(t)
  }, [typed])
  const shown = useMemo(() => (live.data?.items ?? []).filter(A.isChannelShown), [live.data, S.storeVersion()])
  const chans = useFiltered(shown, q, (c) => c.name, 40)
  const ms = useFiltered(movies.data?.items ?? [], q, (m) => m.name, 60)
  const ss = useFiltered(series.data?.items ?? [], q, (s) => s.name, 60)
  useGuides(chans.slice(0, 20).map((c) => c.id))
  const nothing = q.trim() && !chans.length && !ms.length && !ss.length
  return (
    <div class="screen pad-top">
      <div class="search-box" style={{ marginTop: 10 }}>
        <input ref={input} value={typed} onInput={(e) => setTyped(e.currentTarget.value)} placeholder="Search channels, movies and shows" type="search" autoCapitalize="off" autoCorrect="off" spellcheck={false} />
      </div>
      {!q.trim() && <div class="pad muted" style={{ marginTop: 30, display: "flex", gap: 10, alignItems: "center" }}><Icon.search width={18} /> Try a channel name like "ESPN", a team, or a movie title.</div>}
      {nothing && <div class="pad muted" style={{ marginTop: 30 }}>No matches for "{q}".</div>}
      {chans.length > 0 && (
        <Rail title={`Channels (${chans.length}${chans.length === 40 ? "+" : ""})`}>
          {chans.map((c) => <ChannelCard key={c.id} channel={c} onClick={() => playChannel(c, chans, `Search: ${q}`)} onMenu={() => channelMenu(c)} />)}
        </Rail>
      )}
      {ms.length > 0 && (
        <Rail title="Movies">
          {ms.map((m) => { const it = savedMovie(m); return <PosterCard key={m.id} item={it} onClick={() => openSaved(it)} onMenu={() => vodMenu(it)} /> })}
        </Rail>
      )}
      {ss.length > 0 && (
        <Rail title="Shows">
          {ss.map((m) => { const it = savedShow(m); return <PosterCard key={m.id} item={it} onClick={() => openSaved(it)} onMenu={() => vodMenu(it)} /> })}
        </Rail>
      )}
    </div>
  )
}
