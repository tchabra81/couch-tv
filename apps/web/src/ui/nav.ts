// App-wide navigation: the current tab, pages opened on top of it, the player, sheets and toasts.
import { useEffect, useState } from "preact/hooks"
import type { LiveChannel, SavedItem } from "../data/types"

export type Tab = "home" | "live" | "sports" | "movies" | "shows" | "mylist" | "search" | "settings"

export type Page =
  | { type: "movie"; id: string; item?: SavedItem }
  | { type: "show"; id: string; item?: SavedItem }
  | { type: "category"; kind: "MOVIE" | "SERIES"; id: string; name: string }
  | { type: "edit-categories"; kind: "LIVE" | "MOVIE" | "SERIES" }
  | { type: "edit-favorites" }
  | { type: "hidden-channels" }
  | { type: "leagues" }
  | { type: "teams" }
  | { type: "profiles" }
  | { type: "tidy" }

export interface PlayRequest {
  item: SavedItem
  /** For live TV: the channels to step through with up and down, and the group's name. */
  queue?: LiveChannel[]
  queueName?: string
  /** For episodes: the rest of the season in order, so "Next episode" works. */
  episodes?: SavedItem[]
  startAt?: number
}

export interface SheetItem { label: string; run: () => void; checked?: boolean; dim?: boolean }
export interface Sheet { title?: string; message?: string; items: SheetItem[] }
export interface Ask { title: string; value?: string; placeholder?: string; okLabel?: string; onOk: (v: string) => void }

interface NavState {
  tab: Tab
  pages: Page[]
  player: PlayRequest | null
  multiview: SavedItem[] | null
  sheet: Sheet | null
  ask: Ask | null
  toast: string | null
  profileChosen: boolean
}

let state: NavState = { tab: "home", pages: [], player: null, multiview: null, sheet: null, ask: null, toast: null, profileChosen: false }
const listeners = new Set<() => void>()
const set = (patch: Partial<NavState>) => {
  state = { ...state, ...patch }
  listeners.forEach((l) => l())
}

let toastTimer: number | undefined

export const nav = {
  get: () => state,
  tab: (tab: Tab) => set({ tab, pages: [] }),
  push: (p: Page) => set({ pages: [...state.pages, p] }),
  pop: () => set({ pages: state.pages.slice(0, -1) }),
  play: (r: PlayRequest) => set({ player: r, multiview: null }),
  closePlayer: () => set({ player: null }),
  multiview: (items: SavedItem[] | null) => set({ multiview: items, player: null }),
  sheet: (s: Sheet | null) => set({ sheet: s }),
  ask: (a: Ask | null) => set({ ask: a }),
  chooseProfile: (chosen: boolean) => set({ profileChosen: chosen }),
  toast: (msg: string) => {
    set({ toast: msg })
    window.clearTimeout(toastTimer)
    toastTimer = window.setTimeout(() => set({ toast: null }), 2600)
  },
}

export function useNav(): NavState {
  const [, force] = useState(0)
  useEffect(() => {
    const l = () => force((n) => n + 1)
    listeners.add(l)
    return () => void listeners.delete(l)
  }, [])
  return state
}
