import type { ComponentType } from "preact"
import { useEffect, useRef, useState } from "preact/hooks"
import * as S from "../data/store"
import { library } from "../data/library"
import { Avatar, useCompact, useStore, useTick } from "./common"
import { Icon, Mark } from "./icons"
import { nav, useNav, type Page, type Tab } from "./nav"
import { Login } from "../screens/Login"
import { ProfilePicker } from "../screens/Profiles"
import { Home } from "../screens/Home"
import { Live } from "../screens/Live"
import { Sports } from "../screens/Sports"
import { Browse, CategoryPage } from "../screens/Browse"
import { MovieDetail, ShowDetail } from "../screens/Detail"
import { MyList } from "../screens/MyList"
import { Search } from "../screens/Search"
import { Settings } from "../screens/Settings"
import { CategoryEditor, FavoritesEditor, HiddenChannels, LeaguesEditor, TeamsEditor } from "../screens/Editors"
import { TidyPage } from "../screens/Tidy"
import { Player } from "../screens/Player"
import { Multiview } from "../screens/Multiview"

const TABS: { id: Tab; name: string; icon: ComponentType<{ width?: number }> }[] = [
  { id: "home", name: "Home", icon: Icon.home },
  { id: "live", name: "Live TV", icon: Icon.live },
  { id: "sports", name: "Sports", icon: Icon.sports },
  { id: "movies", name: "Movies", icon: Icon.movie },
  { id: "shows", name: "Shows", icon: Icon.shows },
]

function TabScreen({ tab }: { tab: Tab }) {
  switch (tab) {
    case "home": return <Home />
    case "live": return <Live />
    case "sports": return <Sports />
    case "movies": return <Browse kind="MOVIE" key="m" />
    case "shows": return <Browse kind="SERIES" key="s" />
    case "mylist": return <MyList />
    case "search": return <Search />
    case "settings": return <Settings />
  }
}

function PageView({ page }: { page: Page }) {
  switch (page.type) {
    case "movie": return <MovieDetail id={page.id} item={page.item} />
    case "show": return <ShowDetail id={page.id} item={page.item} />
    case "category": return <CategoryPage kind={page.kind} id={page.id} name={page.name} />
    case "edit-categories": return <CategoryEditor kind={page.kind} />
    case "edit-favorites": return <FavoritesEditor />
    case "hidden-channels": return <HiddenChannels />
    case "leagues": return <LeaguesEditor />
    case "teams": return <TeamsEditor />
    case "tidy": return <TidyPage />
    case "profiles": return <div class="page"><ProfilePicker manage onDone={nav.pop} /></div>
  }
}

const switchProfile = () => (S.profiles().length > 1 ? nav.chooseProfile(false) : nav.push({ type: "profiles" }))

function TopBar({ tab }: { tab: Tab }) {
  useTick(20_000)
  const me = S.currentProfile()
  return (
    <div class="topbar">
      <div class="brand"><Mark /> Couch TV</div>
      <nav class="tabs">
        {TABS.map((t) => <button key={t.id} class={`tab${tab === t.id ? " on" : ""}`} onClick={() => nav.tab(t.id)}>{t.name}</button>)}
        <button class={`tab${tab === "mylist" ? " on" : ""}`} onClick={() => nav.tab("mylist")}>My List</button>
      </nav>
      <div class="spacer" />
      <button class={`icon-btn${tab === "search" ? " on" : ""}`} onClick={() => nav.tab("search")} aria-label="Search"><Icon.search /></button>
      <button class="icon-btn" onClick={() => nav.tab("settings")} aria-label="Settings"><Icon.gear /></button>
      <span class="clock">{new Date().toLocaleTimeString([], { hour: "numeric", minute: "2-digit" })}</span>
      <button onClick={switchProfile} aria-label="Switch profile" title={me.name}><Avatar profile={me} size={32} /></button>
    </div>
  )
}

function MobileTop({ tab }: { tab: Tab }) {
  const me = S.currentProfile()
  return (
    <div class="mobile-top">
      <div class="brand" style={{ flex: 1 }}><Mark size={24} /> {tab === "home" ? "Couch TV" : { live: "Live TV", sports: "Sports", movies: "Movies", shows: "Shows", mylist: "My List", search: "Search", settings: "Settings", home: "" }[tab]}</div>
      <button class="icon-btn" onClick={() => nav.tab("mylist")} aria-label="My List"><Icon.list /></button>
      <button class="icon-btn" onClick={() => nav.tab("search")} aria-label="Search"><Icon.search /></button>
      <button class="icon-btn" onClick={() => nav.tab("settings")} aria-label="Settings"><Icon.gear /></button>
      <button onClick={switchProfile} aria-label="Switch profile" style={{ marginLeft: 4 }}><Avatar profile={me} size={30} /></button>
    </div>
  )
}

function BottomTabs({ tab }: { tab: Tab }) {
  return (
    <div class="bottom-tabs">
      {TABS.map((t) => (
        <button key={t.id} class={tab === t.id ? "on" : ""} onClick={() => nav.tab(t.id)}>
          <t.icon />
          {t.name}
        </button>
      ))}
    </div>
  )
}

function SheetView() {
  const st = useNav()
  const s = st.sheet
  const box = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (!s) return
    const before = document.activeElement as HTMLElement | null
    box.current?.querySelector<HTMLElement>(".item")?.focus()
    const key = (e: KeyboardEvent) => {
      const items = [...(box.current?.querySelectorAll<HTMLElement>(".item") ?? [])]
      if (!items.length) return
      const i = items.indexOf(document.activeElement as HTMLElement)
      if (e.key === "ArrowDown" || e.key === "ArrowUp" || e.key === "Tab") {
        e.preventDefault()
        const back = e.key === "ArrowUp" || (e.key === "Tab" && e.shiftKey)
        items[(i + (back ? -1 : 1) + items.length) % items.length].focus()
      }
    }
    window.addEventListener("keydown", key)
    return () => {
      window.removeEventListener("keydown", key)
      before?.focus?.()
    }
  }, [s])
  if (!s) return null
  const close = () => nav.sheet(null)
  return (
    <div class="veil" onClick={close}>
      <div class="sheet" ref={box} onClick={(e) => e.stopPropagation()}>
        {s.title && <div class="title">{s.title}</div>}
        {s.message && <div class="msg">{s.message}</div>}
        {s.items.map((it, i) => (
          <button key={i} class={`item${it.checked ? " check" : ""}${it.dim ? " off" : ""}`} onClick={() => {
            close()
            it.run()
          }}>{it.label}</button>
        ))}
      </div>
    </div>
  )
}

function AskView() {
  const st = useNav()
  return st.ask ? <AskForm a={st.ask} key={st.ask.title + (st.ask.value ?? "")} /> : null
}

function AskForm({ a }: { a: NonNullable<ReturnType<typeof nav.get>["ask"]> }) {
  const [v, setV] = useState(a.value ?? "")
  const input = useRef<HTMLInputElement>(null)
  useEffect(() => input.current?.focus(), [])
  const ok = () => {
    nav.ask(null)
    a.onOk(v)
  }
  return (
    <div class="veil" onClick={() => nav.ask(null)}>
      <form class="sheet" onClick={(e) => e.stopPropagation()} onSubmit={(e) => (e.preventDefault(), ok())} style={{ padding: 16 }}>
        <div class="title" style={{ padding: "4px 2px 12px", color: "var(--text)", fontSize: 16 }}>{a.title}</div>
        <input ref={input} type="text" value={v} placeholder={a.placeholder} onInput={(e) => setV(e.currentTarget.value)} autoCapitalize="off" autoCorrect="off" spellcheck={false} />
        <div class="row">
          <button type="button" class="btn small" onClick={() => nav.ask(null)}>Cancel</button>
          <button type="submit" class="btn small primary">{a.okLabel ?? "OK"}</button>
        </div>
      </form>
    </div>
  )
}

export function App() {
  useStore()
  const st = useNav()
  const compact = useCompact()
  const acc = S.account.get()

  useEffect(() => {
    if (!acc) return
    // Warm the lists in the background so every tab opens fast.
    void library.live().catch(() => {})
    const t = window.setTimeout(() => {
      void library.movies().catch(() => {})
      void library.series().catch(() => {})
    }, 1500)
    return () => window.clearTimeout(t)
  }, [acc?.server, acc?.username])

  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      if (e.key === "Escape" && !st.player && !st.multiview) {
        if (st.sheet) nav.sheet(null)
        else if (st.ask) nav.ask(null)
        else if (st.pages.length) nav.pop()
      }
    }
    window.addEventListener("keydown", key)
    return () => window.removeEventListener("keydown", key)
  }, [st])

  if (!acc) return <div class={`app${compact ? " compact" : ""}`}><Login /></div>
  const needProfile = !st.profileChosen && S.profiles().length > 1
  const top = st.pages[st.pages.length - 1]
  const fullTab = st.tab === "live"

  return (
    <div class={`app${compact ? " compact" : ""}`}>
      {needProfile ? (
        <ProfilePicker />
      ) : (
        <>
          <div class={fullTab ? "" : ""} style={{ position: "absolute", inset: 0 }} key={`${st.tab}:${S.currentProfileId()}`}>
            <TabScreen tab={st.tab} />
          </div>
          {compact ? <MobileTop tab={st.tab} /> : <TopBar tab={st.tab} />}
          {compact && <BottomTabs tab={st.tab} />}
          {top && <PageView page={top} key={st.pages.length} />}
          {st.player && <Player req={st.player} key={`${st.player.item.kind}:${st.player.item.id}`} />}
          {st.multiview && <Multiview start={st.multiview} />}
        </>
      )}
      <SheetView />
      <AskView />
      {st.toast && <div class="toast">{st.toast}</div>}
    </div>
  )
}
