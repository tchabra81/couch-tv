// Where the app is running: the iPhone app, the Windows app, or a plain browser (for development).

type CapWindow = { Capacitor?: { isNativePlatform?: () => boolean; getPlatform?: () => string } }

export const isIOS = (): boolean => {
  const cap = (window as unknown as CapWindow).Capacitor
  if (cap?.getPlatform?.() === "ios") return true
  return /iPhone|iPad|iPod/.test(navigator.userAgent)
}

export const isElectron = (): boolean => navigator.userAgent.includes("Electron")

/** Phones get the touch layout with tabs along the bottom. */
export const COMPACT_QUERY = "(max-width: 760px), (pointer: coarse) and (max-height: 500px)"
export const isCompact = (): boolean => window.matchMedia(COMPACT_QUERY).matches

/** True when HLS has to go through the system player (iPhone and iPad). */
export const nativeHls = (): boolean => {
  const v = document.createElement("video")
  return isIOS() && v.canPlayType("application/vnd.apple.mpegurl") !== ""
}
