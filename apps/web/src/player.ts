// Plays a stream in a <video>: the system player for HLS on iPhone, hls.js or mpegts.js elsewhere.
import Hls from "hls.js"
import mpegts from "mpegts.js"
import { nativeHls } from "./data/platform"

export interface PlayerHandle { destroy: () => void }
export interface PlayOptions { live: boolean; onError?: (msg: string) => void; onPlaying?: () => void; muted?: boolean; startAt?: number }

const extOf = (url: string) => /\.([a-z0-9]+)(?:\?|$)/i.exec(url)?.[1]?.toLowerCase() ?? ""

export function attach(video: HTMLVideoElement, url: string, o: PlayOptions): PlayerHandle {
  const ext = extOf(url)
  let hls: Hls | null = null
  let ts: mpegts.Player | null = null
  let dead = false
  let stallTimer: number | undefined
  let retries = 0
  video.muted = !!o.muted
  video.playsInline = true
  video.setAttribute("playsinline", "")
  video.setAttribute("webkit-playsinline", "")

  const fail = (msg: string) => {
    if (!dead) o.onError?.(msg)
  }
  const onPlaying = () => {
    retries = 0
    o.onPlaying?.()
  }
  const onVideoError = () => {
    const code = video.error?.code
    if (code === 4) fail(ext === "mkv" || ext === "avi" ? "This file type can't play here. Try another copy if the provider has one."
      : o.live || ext === "m3u8" ? "Couldn't load this stream. It may be offline, or your connection limit is in use on another device."
      : "This stream format isn't supported here.")
    else if (code) fail("The stream stopped. The provider may be busy, or your connection limit was reached.")
  }
  const start = () => {
    if (o.startAt && o.startAt > 0) {
      const seek = () => {
        video.currentTime = o.startAt! / 1000
        video.removeEventListener("loadedmetadata", seek)
      }
      video.addEventListener("loadedmetadata", seek)
    }
    void video.play().catch((e: DOMException) => {
      if (e.name === "NotAllowedError" && !video.muted) {
        video.muted = true
        void video.play().catch(() => {})
      }
    })
  }
  video.addEventListener("playing", onPlaying)
  video.addEventListener("error", onVideoError)

  if (ext === "m3u8" && !nativeHls() && Hls.isSupported()) {
    hls = new Hls({ lowLatencyMode: false, backBufferLength: o.live ? 30 : 90, maxBufferLength: o.live ? 20 : 45, manifestLoadingMaxRetry: 3, levelLoadingMaxRetry: 4 })
    hls.on(Hls.Events.ERROR, (_e, d) => {
      if (!d.fatal || dead) return
      const status = (d.response as { code?: number } | undefined)?.code ?? 0
      const refused = status === 401 || status === 403 || status === 458 || status === 509
      const manifest = d.details === Hls.ErrorDetails.MANIFEST_LOAD_ERROR || d.details === Hls.ErrorDetails.MANIFEST_LOAD_TIMEOUT || d.details === Hls.ErrorDetails.MANIFEST_PARSING_ERROR
      if (d.type === Hls.ErrorTypes.NETWORK_ERROR && !refused && status !== 404 && retries < 3) {
        retries++
        window.setTimeout(() => {
          if (dead || !hls) return
          if (manifest) hls.loadSource(url)
          else hls.startLoad()
        }, 1500 * retries)
      } else if (d.type === Hls.ErrorTypes.MEDIA_ERROR && retries < 2) {
        retries++
        hls?.recoverMediaError()
      } else {
        fail(refused
          ? "The provider turned this stream down. Your connection limit may be in use on another device."
          : "Couldn't load this stream. It may be offline right now.")
      }
    })
    hls.loadSource(url)
    hls.attachMedia(video)
    hls.on(Hls.Events.MANIFEST_PARSED, start)
  } else if (ext === "ts" && mpegts.isSupported()) {
    ts = mpegts.createPlayer({ type: "mpegts", isLive: o.live, url }, { enableWorker: true, lazyLoad: !o.live, liveBufferLatencyChasing: o.live, liveBufferLatencyMaxLatency: 8 })
    ts.on(mpegts.Events.ERROR, (type: string, detail: string) => {
      if (type === mpegts.ErrorTypes.NETWORK_ERROR && retries < 3) {
        retries++
        window.setTimeout(() => {
          if (dead || !ts) return
          ts.unload()
          ts.load()
          void Promise.resolve(ts.play()).catch(() => {})
        }, 1500 * retries)
      } else fail(detail === "HttpStatusCodeInvalid" ? "The provider turned this stream down. Your connection limit may be in use on another device." : "Couldn't load this stream. It may be offline right now.")
    })
    ts.attachMediaElement(video)
    ts.load()
    start()
  } else {
    video.src = url
    start()
  }

  // A live stream that freezes for a while gets restarted once.
  if (o.live) {
    let last = -1
    stallTimer = window.setInterval(() => {
      if (video.paused || dead) return
      if (video.currentTime === last && video.readyState < 3 && !dead) {
        if (hls) hls.startLoad()
        else if (ts) {
          ts.unload()
          ts.load()
          void Promise.resolve(ts.play()).catch(() => {})
        }
      }
      last = video.currentTime
    }, 12_000)
  }

  return {
    destroy() {
      dead = true
      window.clearInterval(stallTimer)
      video.removeEventListener("playing", onPlaying)
      video.removeEventListener("error", onVideoError)
      try {
        hls?.destroy()
        if (ts) {
          ts.pause()
          ts.unload()
          ts.detachMediaElement()
          ts.destroy()
        }
      } catch {
        /* already gone */
      }
      video.pause()
      video.removeAttribute("src")
      video.load()
    },
  }
}
