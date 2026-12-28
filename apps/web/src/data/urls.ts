import * as S from "./store"
import * as X from "./xtream"
import { isIOS } from "./platform"
import type { SavedItem } from "./types"

/** iPhone only plays live TV as HLS; computers use the format chosen in Settings. */
export const liveFormat = (): "m3u8" | "ts" => (isIOS() ? "m3u8" : S.settings.get().format)

export function streamUrl(item: SavedItem): string {
  const acc = S.account.get()
  if (!acc) throw new X.AuthError("You're signed out.")
  if (X.isDemoAccount(acc)) return "demo"
  if (item.kind === "LIVE") return X.liveUrl(acc, item.id, liveFormat())
  if (item.kind === "MOVIE") return X.movieUrl(acc, item.id, item.ext || "mp4")
  return X.episodeUrl(acc, item.id, item.ext || "mp4")
}
