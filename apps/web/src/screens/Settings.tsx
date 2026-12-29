import type { ComponentChildren } from "preact"
import { useEffect, useState } from "preact/hooks"
import * as S from "../data/store"
import * as X from "../data/xtream"
import * as Sync from "../data/sync"
import { library } from "../data/library"
import { isIOS } from "../data/platform"
import type { AccountInfo } from "../data/types"
import { Avatar, useStore } from "../ui/common"
import { Icon } from "../ui/icons"
import { tidyRecord, undoTidy } from "../data/tidy"
import { checkTmdb, tmdbOn } from "../data/tmdb"
import { nav } from "../ui/nav"

declare const __APP_VERSION__: string

function Box({ title, children }: { title: string; children: ComponentChildren }) {
  return (
    <div class="panel-box">
      <div class="eyebrow">{title}</div>
      {children}
    </div>
  )
}

function Row({ label, value, onClick }: { label: string; value?: ComponentChildren; onClick?: () => void }) {
  return (
    <button class="btn" style={{ width: "100%", justifyContent: "space-between", background: "var(--surface-2)" }} onClick={onClick} disabled={!onClick}>
      <span>{label}</span>
      <span class="muted" style={{ fontWeight: 600, display: "flex", alignItems: "center", gap: 6 }}>{value}{onClick && <Icon.next width={16} />}</span>
    </button>
  )
}

function useSync() {
  const [, setN] = useState(0)
  useEffect(() => Sync.onSync(() => setN((x) => x + 1)), [])
  return Sync.syncInfo()
}

function SyncBox() {
  const info = useSync()
  const ago = info.lastAt ? Math.max(0, Math.round((Date.now() - info.lastAt) / 60000)) : null
  if (!info.code) {
    return (
      <Box title="Sync">
        <div class="muted" style={{ marginTop: 8, lineHeight: 1.5 }}>Keep profiles, favorites, My List and Continue watching the same on your TV, iPhone and computer.</div>
        <div class="set-group">
          <button class="btn primary" onClick={() => Sync.setCode(Sync.newCode())}><Icon.sync /> Turn on sync</button>
          <button class="btn" onClick={() => nav.ask({ title: "Enter the sync code from your other device", placeholder: "XXXX-XXXX-XX", okLabel: "Connect", onOk: (v) => {
            const c = Sync.cleanCode(v)
            if (!/^[A-HJ-NP-Z2-9]{10}$/.test(c)) return nav.toast("That code doesn't look right. It's 10 letters and numbers.")
            Sync.setCode(c)
            nav.toast("Connected. Syncing now…")
          } })}>I have a code</button>
        </div>
      </Box>
    )
  }
  return (
    <Box title="Sync">
      <div class="muted" style={{ marginTop: 8 }}>Sync code — enter it on your other devices:</div>
      <div class="code">{Sync.formatCode(info.code)}</div>
      <div class={info.error ? "error" : "muted"} style={{ fontSize: 13 }}>
        {info.error ? info.error : ago === null ? "Syncing…" : ago < 1 ? "Synced just now" : `Synced ${ago} min ago`}
      </div>
      <div class="set-group">
        <button class="btn" onClick={() => void Sync.syncNow()}><Icon.refresh /> Sync now</button>
        <button class="btn" onClick={() => nav.sheet({ title: "Turn off sync on this device?", message: "Your other devices keep syncing with each other. You can enter the code again any time.", items: [{ label: "Turn off", run: () => Sync.setCode(null) }, { label: "Cancel", run: () => {} }] })}>Turn off on this device</button>
      </div>
    </Box>
  )
}

export function Settings() {
  useStore()
  const acc = S.account.get()
  const set = S.settings.get()
  const [info, setInfo] = useState<AccountInfo | null>(null)
  useEffect(() => {
    if (acc) X.login(acc).then(setInfo).catch(() => {})
  }, [])
  const me = S.currentProfile()
  const expires = info?.expiresAt ? new Date(info.expiresAt * 1000).toLocaleDateString([], { month: "long", day: "numeric", year: "numeric" }) : null
  const previewName = { sound: "On, with sound", muted: "On, muted", off: "Off" }[set.preview]

  return (
    <div class="screen">
      <div class="settings">
        <h1 class="h1 page-title">Settings</h1>
        <div class="settings-cols">
          <div style={{ display: "flex", flexDirection: "column", gap: 24 }}>
            <Box title="Profile">
              <div style={{ display: "flex", alignItems: "center", gap: 14, marginTop: 12 }}>
                <Avatar profile={me} size={52} />
                <div style={{ flex: 1 }}><div style={{ fontWeight: 700, fontSize: 18 }}>{me.name}</div><div class="muted" style={{ fontSize: 13 }}>{S.profiles().length} profile{S.profiles().length === 1 ? "" : "s"} on this account</div></div>
              </div>
              <div class="set-group">
                {S.profiles().length > 1 && <button class="btn" onClick={() => nav.chooseProfile(false)}>Switch profile</button>}
                <button class="btn" onClick={() => nav.push({ type: "profiles" })}>Manage profiles</button>
              </div>
            </Box>
            <SyncBox />
            <Box title="Provider">
              <div style={{ marginTop: 12, lineHeight: 1.7 }}>
                <div><span class="muted">Server </span>{acc?.server}</div>
                <div><span class="muted">Username </span>{acc?.username}</div>
                {info && <div><span class="muted">Status </span>{info.status}{expires ? ` · renews by ${expires}` : ""}</div>}
                {info && info.maxConnections > 0 && <div><span class="muted">Streams at once </span>{info.maxConnections}</div>}
              </div>
              <div class="set-group">
                <button class="btn" onClick={() => void library.clear().then(() => location.reload())}><Icon.refresh /> Reload channels, movies and shows</button>
                <button class="btn" onClick={() => nav.sheet({ title: "Sign out of your provider?", message: "Favorites and history stay saved.", items: [{ label: "Sign out", run: () => void library.clear().then(() => S.account.set(null)) }, { label: "Cancel", run: () => {} }] })}>Sign out</button>
              </div>
            </Box>
          </div>
          <div style={{ display: "flex", flexDirection: "column", gap: 24 }}>
            <Box title="Watching">
              <div class="set-group">
                <Row label="Live preview" value={previewName} onClick={() => nav.sheet({ title: "Live preview", message: "The small picture in Live TV. It uses a stream, so on a one-stream plan it stops when you open full screen.", items: (["sound", "muted", "off"] as const).map((m) => ({ label: { sound: "On, with sound", muted: "On, muted", off: "Off" }[m], checked: set.preview === m, run: () => S.settings.set({ preview: m }) })) })} />
                {!isIOS() && <Row label="Live stream format" value={set.format === "ts" ? "MPEG-TS" : "HLS"} onClick={() => nav.sheet({ title: "Live stream format", message: "Try MPEG-TS if channels buffer or won't start.", items: [{ label: "HLS (m3u8)", checked: set.format === "m3u8", run: () => S.settings.set({ format: "m3u8" }) }, { label: "MPEG-TS (.ts)", checked: set.format === "ts", run: () => S.settings.set({ format: "ts" }) }] })} />}
                <Row label="Clear watch history" onClick={() => nav.sheet({ title: "Clear Continue watching and recent channels?", items: [{ label: "Clear", run: () => S.clearHistory() }, { label: "Cancel", run: () => {} }] })} />
              </div>
            </Box>
            <Box title="Arrange">
              <div class="set-group">
                <Row label="Live TV categories" onClick={() => nav.push({ type: "edit-categories", kind: "LIVE" })} />
                <Row label="Movie categories" onClick={() => nav.push({ type: "edit-categories", kind: "MOVIE" })} />
                <Row label="Show categories" onClick={() => nav.push({ type: "edit-categories", kind: "SERIES" })} />
                <Row label="Favorite channels order" value={String(S.favoritesOf("LIVE").length)} onClick={() => nav.push({ type: "edit-favorites" })} />
                <Row label="Hidden channels" value={String(S.hiddenChannels().length)} onClick={() => nav.push({ type: "hidden-channels" })} />
                <Row label="Tidy your library" onClick={() => nav.push({ type: "tidy" })} />
                {tidyRecord() && ((tidyRecord()!.channels?.length ?? 0) > 0 || Object.values(tidyRecord()!.cats ?? {}).some((x) => x?.length)) && (
                  <Row label="Undo Tidy" onClick={() => nav.sheet({ title: "Put back everything Tidy hid?", message: "Categories and channels you hid yourself stay hidden.", items: [{ label: "Put them back", run: () => nav.toast(`Put back ${undoTidy()}`) }, { label: "Cancel", run: () => {} }] })} />
                )}
              </div>
            </Box>
            <Box title="Sports">
              <div class="set-group">
                <Row label="Local channels city" value={S.localCity()} onClick={() => nav.ask({ title: "Your city, for local CBS, FOX, NBC and ABC", value: S.localCity(), okLabel: "Save", onOk: (v) => S.setLocalCity(v || "Chicago") })} />
                <Row label="Leagues on Home" value={String(S.leagues().length)} onClick={() => nav.push({ type: "leagues" })} />
                <Row label="My teams" value={String(S.myTeams().length)} onClick={() => nav.push({ type: "teams" })} />
              </div>
            </Box>
            <Box title="Posters and details">
              <div class="set-group">
                <Row label="TMDB" value={tmdbOn() ? "On" : "Not set up"} onClick={() => void checkTmdb(true).then((ok) => nav.toast(ok ? "TMDB is on: better posters, details and trailers" : "Not set up yet: add TMDB_KEY to your Cloudflare service"))} />
              </div>
              <div class="muted" style={{ fontSize: 11, marginTop: 8, lineHeight: 1.5 }}>This product uses the TMDB API but is not endorsed or certified by TMDB.</div>
            </Box>
            <div class="muted" style={{ fontSize: 12 }}>Couch TV {__APP_VERSION__}</div>
          </div>
        </div>
      </div>
    </div>
  )
}
