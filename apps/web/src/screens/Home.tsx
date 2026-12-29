import { useMemo } from "preact/hooks"
import * as S from "../data/store"
import * as Sp from "../data/sports"
import { library, movieDetails, seriesDetails } from "../data/library"
import type { SavedItem } from "../data/types"
import { keyOf, savedChannel, savedEpisode, savedMovie, savedShow } from "../data/types"
import { isChannelShown } from "../data/arrange"
import { ChannelCard, Img, Loading, PosterCard, Problem, Rail, ResumeCard, SavedChannelCard, channelMenu, openSaved, playChannel, useAsync, useGuides, useLibrary, useStore, vodMenu } from "../ui/common"
import { GameCard, gameMenu, useGames } from "../ui/games"
import { followedTeams, teamStatus, whenText, type TeamInfo } from "../data/teams"
import { clean } from "../data/titles"
import { img, useArt } from "../data/tmdb"
import { lookupOf } from "../ui/common"
import { TidyCard } from "./Tidy"
import { Icon } from "../ui/icons"
import { nav } from "../ui/nav"

export function Home() {
  useStore()
  const live = useLibrary("live")
  const movies = useLibrary("movies")
  const series = useLibrary("series")
  const followLeagues = [...new Set(S.myTeams().map((t) => t.key.split(":")[0]))]
  const { games } = useGames([...new Set([...S.leagues(), ...followLeagues])])
  const mineKeys = new Set(S.myTeams().map((t) => t.key))
  const teamGame = games ? Sp.order(games.filter((g) => Sp.hasTeam(g, mineKeys) && g.state === "in"))[0] ?? null : null
  const resume = S.continueWatching()
  const favs = S.favoritesOf("LIVE")
  const hidden = S.hiddenChannelIds()
  const recent = S.recentChannels().filter((r) => !hidden.has(r.id) && !favs.some((f) => f.id === r.id))
  const mine = [...S.favoritesOf("MOVIE"), ...S.favoritesOf("SERIES")]
  const now = games ? Sp.onNow(games).slice(0, 12) : []
  useGuides([...favs, ...recent].slice(0, 30).map((f) => Number(f.id)))

  const newMovies = useMemo(() => (movies.data ? [...movies.data.items].sort((a, b) => b.added - a.added).slice(0, 30) : []), [movies.data])
  const newShows = useMemo(() => (series.data ? [...series.data.items].sort((a, b) => b.added - a.added).slice(0, 30) : []), [series.data])
  const byId = useMemo(() => new Map((live.data?.items ?? []).map((c) => [String(c.id), c])), [live.data])

  if (!live.data && live.error) return <Problem text={live.error} onRetry={live.reload} />
  if (!live.data) return <Loading text="Loading your channels…" />

  const hero: SavedItem | null = resume[0]?.item ?? (newMovies[0] ? savedMovie(newMovies[0]) : null)
  const heroResume = resume[0]?.item === hero ? resume[0] : undefined
  const openChannel = (item: SavedItem, queue: SavedItem[], name: string) => {
    const c = byId.get(item.id)
    const q = queue.map((x) => byId.get(x.id)).filter(Boolean) as typeof live.data.items
    if (c) playChannel(c, q.filter(isChannelShown), name)
    else nav.play({ item })
  }

  return (
    <div class="screen">
      {teamGame ? <TeamHero game={teamGame} /> : hero && <Hero item={hero} resume={heroResume} />}
      <div class={hero || teamGame ? "home-rows" : ""} style={hero || teamGame ? undefined : { paddingTop: 80 }}>
        <TidyCard />
        {S.myTeams().length > 0 && <MyTeams />}
        {now.length > 0 && (
          <Rail title="Games on now" right={<button class="btn small" onClick={() => nav.tab("sports")}>All scores</button>}>
            {now.map((g) => <GameCard key={Sp.gameKey(g)} game={g} live={live.data} />)}
          </Rail>
        )}
        {resume.length > 0 && (
          <Rail title="Continue watching">
            {resume.slice(0, 20).map((r) => (
              <ResumeCard key={keyOf(r.item) + (r.next ? ":next" : "")} item={r.item} pos={r.pos} dur={r.dur} next={r.next} dev={r.dev} onClick={() => resumeItem(r.item, r.pos)} onMenu={() => vodMenu(r.item)} />
            ))}
          </Rail>
        )}
        {favs.length > 0 && (
          <Rail title="Favorite channels" right={<button class="btn small" onClick={() => nav.push({ type: "edit-favorites" })}>Reorder</button>}>
            {favs.map((f) => {
              const c = byId.get(f.id)
              return c ? (
                <ChannelCard key={f.id} channel={c} onClick={() => openChannel(f, favs, "Favorites")} onMenu={() => channelMenu(c)} />
              ) : (
                <SavedChannelCard key={f.id} item={f} onClick={() => nav.play({ item: f })} onMenu={() => channelMenu(f)} />
              )
            })}
          </Rail>
        )}
        {recent.length > 0 && (
          <Rail title="Recently watched channels">
            {recent.slice(0, 16).map((f) => {
              const c = byId.get(f.id)
              return c ? <ChannelCard key={f.id} channel={c} onClick={() => openChannel(f, recent, "Recent")} onMenu={() => channelMenu(c)} /> : null
            })}
          </Rail>
        )}
        {mine.length > 0 && (
          <Rail title="My List">
            {mine.map((m) => <PosterCard key={keyOf(m)} item={m} onClick={() => openSaved(m)} onMenu={() => vodMenu(m)} />)}
          </Rail>
        )}
        {newMovies.length > 0 && (
          <Rail title="Recently added movies" right={<button class="btn small" onClick={() => nav.tab("movies")}>All movies</button>}>
            {newMovies.map((m) => { const it = savedMovie(m); return <PosterCard key={m.id} item={it} onClick={() => openSaved(it)} onMenu={() => vodMenu(it)} /> })}
          </Rail>
        )}
        {newShows.length > 0 && (
          <Rail title="Recently updated shows" right={<button class="btn small" onClick={() => nav.tab("shows")}>All shows</button>}>
            {newShows.map((s) => { const it = savedShow(s); return <PosterCard key={s.id} item={it} onClick={() => openSaved(it)} onMenu={() => vodMenu(it)} /> })}
          </Rail>
        )}
        {!favs.length && !resume.length && !recent.length && (
          <div class="pad" style={{ marginTop: 30, color: "var(--mid)", lineHeight: 1.6 }}>
            Tip: open Live TV and pick a channel. Right-click a channel (or press and hold on iPhone) to add it to Favorites.
          </div>
        )}
      </div>
    </div>
  )
}

export async function resumeItem(item: SavedItem, pos: number) {
  if (item.kind === "EPISODE" && item.parent) {
    try {
      const d = await seriesDetails(item.parent)
      const all = d.seasons.flatMap((s) => d.episodes[s] ?? [])
      const i = all.findIndex((e) => e.id === item.id)
      if (i >= 0) {
        nav.play({ item, startAt: pos, episodes: all.slice(i).map((e) => savedEpisode(e, item.parent!, d.name, d.cover)) })
        return
      }
    } catch {
      /* fall back to the show page */
    }
    nav.push({ type: "show", id: item.parent })
    return
  }
  nav.play({ item, startAt: pos })
}

function ago(t: number): string {
  const m = Math.round((Date.now() - t) / 60000)
  if (m < 2) return "just now"
  if (m < 60) return `${m} min ago`
  const h = Math.round(m / 60)
  return h < 24 ? `${h}h ago` : `${Math.round(h / 24)}d ago`
}

function Hero({ item, resume }: { item: SavedItem; resume?: S.Resume }) {
  const isMovie = item.kind === "MOVIE"
  const details = useAsync(() => (isMovie ? movieDetails(item.id) : Promise.resolve(null)), [item.id])
  const d = details.data
  const art = useArt(lookupOf(item))
  const backdrop = img(art?.b, "w1280") ?? d?.backdrop ?? d?.image ?? item.image
  const elsewhere = resume?.dev && resume.dev !== S.DEVICE ? resume.dev : null
  const eyebrow = resume ? (elsewhere ? `Continue from the ${elsewhere === "PC" ? "computer" : elsewhere} · ${ago(resume.t)}` : resume.next ? "Up next" : "Continue watching") : "New on Couch TV"
  const meta = d ? [d.year, d.duration, d.genre].filter(Boolean).join("  ·  ") : item.kind === "EPISODE" ? `${item.sub ?? ""} · ${item.label ?? ""}` : ""
  return (
    <div class="hero">
      <Img src={backdrop} />
      <div class="scrim-l" />
      <div class="scrim-b" />
      <div class="info">
        <div class="eyebrow">{eyebrow}</div>
        <h1>{item.kind === "EPISODE" ? item.sub ?? item.title : clean(d?.name || item.title).title}</h1>
        {resume?.next && <div class="meta">{item.label} · {item.title}</div>}
        {meta && <div class="meta">{meta}</div>}
        {(art?.o ?? d?.plot) && <p>{art?.o ?? d?.plot}</p>}
        {resume && !resume.next && (
          <div class="resume">
            <div class="bar"><i style={{ width: `${(resume.pos / resume.dur) * 100}%` }} /></div>
            {Math.max(1, Math.round((resume.dur - resume.pos) / 60000))} min left
          </div>
        )}
        <div class="actions">
          <button class="btn primary" onClick={() => (resume ? resumeItem(item, resume.pos) : nav.play({ item }))}><Icon.play /> {resume?.next ? `Play ${item.label ?? ""}` : resume ? "Resume" : "Play"}</button>
          <button class="btn" onClick={() => openSaved(item)}>Details</button>
        </div>
      </div>
    </div>
  )
}

/** When a team you follow is playing, Home leads with the game. */
function TeamHero({ game: g }: { game: Sp.Game }) {
  const live = library.liveNow
  const chans = live ? Sp.channelsFor(g, live).filter((c) => isChannelShown(c.channel)) : []
  const best = chans[0]?.channel
  const mine = new Set(S.myTeams().map((t) => t.key))
  const fan = mine.has(Sp.teamKey(g, g.home)) && !mine.has(Sp.teamKey(g, g.away)) ? g.home : g.away
  return (
    <div class="hero team-hero">
      <div class="team-bg" />
      <div class="scrim-b" />
      <div class="info">
        <div class="eyebrow star">★ Your team · {fan.short} <span class="badge">LIVE</span></div>
        <div class="score-big">
          <Img src={g.away.logo} fallback={<span class="tb">{g.away.abbr}</span>} />
          <span>{g.away.short} {g.away.score}</span>
          <span class="dash">–</span>
          <span>{g.home.score} {g.home.short}</span>
          <Img src={g.home.logo} fallback={<span class="tb">{g.home.abbr}</span>} />
        </div>
        <div class="meta">{[g.detail, g.league.short, best ? `${best.name}${best.num > 0 ? ` (Ch ${best.num})` : ""}` : g.networks.join(", ")].filter(Boolean).join("  ·  ")}</div>
        <div class="actions">
          {best && <button class="btn primary" onClick={() => nav.play({ item: savedChannel(best), queue: chans.map((c) => c.channel), queueName: `${g.away.abbr} at ${g.home.abbr}` })}><Icon.play /> Watch on {best.name}</button>}
          <button class="btn" onClick={() => void gameMenu(g, live ?? null)}>{chans.length > 1 ? `Other channels (${chans.length - 1})` : best ? "More" : "Find a channel"}</button>
        </div>
      </div>
    </div>
  )
}

function MyTeams() {
  const v = S.stamped("teams", []).t
  const teams = useAsync(() => followedTeams(), [v])
  return (
    <Rail title="My teams" right={<button class="btn small" onClick={() => nav.push({ type: "teams" })}>Edit</button>}>
      {(teams.data ?? []).map((t) => <TeamCard key={t.key} team={t} />)}
      <div class="card team-card add" tabIndex={0} onClick={() => nav.push({ type: "teams" })} onKeyDown={(e) => e.key === "Enter" && nav.push({ type: "teams" })}>＋ Follow a team</div>
    </Rail>
  )
}

function TeamCard({ team }: { team: TeamInfo }) {
  const st = useAsync(() => teamStatus(team), [team.key, Math.floor(Date.now() / 120_000)])
  const s = st.data
  const g = s?.live
  const live = library.liveNow
  const ch = g && live ? Sp.channelsFor(g, live).filter((c) => isChannelShown(c.channel))[0]?.channel : null
  let line = "…", foot = ""
  if (g) {
    const me = Sp.teamKey(g, g.home) === team.key ? g.home : g.away
    const them = me === g.home ? g.away : g.home
    line = g.state === "in" ? `${me.score}–${them.score} ${me === g.home ? "vs" : "at"} ${them.abbr || them.short} · ${g.detail}` : `Today ${new Date(g.start * 1000).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" })} ${me === g.home ? "vs" : "at"} ${them.short}`
    foot = ch ? `▶ ${ch.num > 0 ? ch.num + " " : ""}${ch.name}` : g.networks.slice(0, 2).join(", ")
  } else if (s) {
    line = s.next ? `Next: ${whenText(s.next.start)} ${s.next.home ? "vs" : "at"} ${s.next.opponent}` : s.last ? `Last: ${s.last.result ?? ""} ${s.last.home ? "vs" : "at"} ${s.last.opponent}` : "No games scheduled"
    foot = s.next && s.last ? `Last: ${s.last.result ?? ""} ${s.last.home ? "vs" : "at"} ${s.last.opponent}` : s.next?.networks.slice(0, 2).join(", ") ?? s.record ?? ""
  }
  const open = () => (g ? void gameMenu(g, live ?? null) : nav.push({ type: "teams" }))
  return (
    <div class="card team-card" tabIndex={0} onClick={open} onKeyDown={(e) => e.key === "Enter" && open()}>
      <div class="top"><Img src={team.logo} fallback={<span class="tb" style={team.color ? { background: team.color } : undefined}>{team.abbr || team.short.slice(0, 3)}</span>} /><b>{team.short}</b><span class="lg">{team.league.short}</span></div>
      <div class="line">{g?.state === "in" && <span class="badge">LIVE</span>}<span>{line}</span></div>
      <div class="foot">{foot}</div>
    </div>
  )
}
