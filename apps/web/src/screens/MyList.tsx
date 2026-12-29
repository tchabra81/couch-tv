import * as S from "../data/store"
import { keyOf } from "../data/types"
import { Empty, PosterCard, Rail, ResumeCard, SavedChannelCard, channelMenu, openSaved, useGuides, useStore, vodMenu } from "../ui/common"
import { nav } from "../ui/nav"
import { resumeItem } from "./Home"

export function MyList() {
  useStore()
  const chans = S.favoritesOf("LIVE")
  const movies = S.favoritesOf("MOVIE")
  const shows = S.favoritesOf("SERIES")
  const resume = S.continueWatching()
  useGuides(chans.slice(0, 30).map((c) => Number(c.id)))
  const empty = !chans.length && !movies.length && !shows.length && !resume.length
  return (
    <div class="screen pad-top">
      <div class="pad" style={{ marginTop: 10 }}><h1 class="h1 page-title">My List</h1></div>
      {empty && <Empty title="Nothing saved yet" text="Add movies and shows with + My List, and channels with ☆ Favorite. They show up here on every device you sync." />}
      {resume.length > 0 && (
        <Rail title="Continue watching">
          {resume.map((r) => <ResumeCard key={keyOf(r.item)} item={r.item} pos={r.pos} dur={r.dur} next={r.next} dev={r.dev} onClick={() => resumeItem(r.item, r.pos)} onMenu={() => vodMenu(r.item)} />)}
        </Rail>
      )}
      {chans.length > 0 && (
        <Rail title="Favorite channels" right={<button class="btn small" onClick={() => nav.push({ type: "edit-favorites" })}>Reorder</button>}>
          {chans.map((c) => <SavedChannelCard key={c.id} item={c} onClick={() => nav.play({ item: c })} onMenu={() => channelMenu(c)} />)}
        </Rail>
      )}
      {movies.length > 0 && (
        <Rail title="Movies">
          {movies.map((m) => <PosterCard key={m.id} item={m} onClick={() => openSaved(m)} onMenu={() => vodMenu(m)} />)}
        </Rail>
      )}
      {shows.length > 0 && (
        <Rail title="Shows">
          {shows.map((m) => <PosterCard key={m.id} item={m} onClick={() => openSaved(m)} onMenu={() => vodMenu(m)} />)}
        </Rail>
      )}
    </div>
  )
}
