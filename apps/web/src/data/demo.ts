// A pretend provider used only for screenshots and trying the app without an account
// (sign in with the server "demo").
import type { Account } from "./types"

export const isDemo = (a: Account) => a.server.replace(/^https?:\/\//, "").toLowerCase() === "demo"

const COLORS = ["#2F6FED", "#2E8B57", "#C26A1E", "#B23A48", "#7A4FD0", "#1F8A8A", "#5B7F2B", "#B8336A"]

function art(title: string, i: number, w = 300, h = 450): string {
  const a = COLORS[i % COLORS.length]
  const b = COLORS[(i + 3) % COLORS.length]
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${w}" height="${h}" viewBox="0 0 ${w} ${h}">
<defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="${a}"/><stop offset="1" stop-color="${b}"/></linearGradient></defs>
<rect width="${w}" height="${h}" fill="url(#g)"/><circle cx="${w * 0.75}" cy="${h * 0.28}" r="${w * 0.28}" fill="#fff" opacity=".12"/>
<text x="${w * 0.08}" y="${h * 0.86}" font-family="Arial Black,Arial" font-weight="900" font-size="${w / 9}" fill="#fff">${title.replace(/&/g, "&amp;")}</text></svg>`
  return "data:image/svg+xml;utf8," + encodeURIComponent(svg)
}

function logo(name: string, i: number): string {
  const c = COLORS[i % COLORS.length]
  const mark = name.split(" ").map((w) => w[0]).join("").slice(0, 3)
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="160" height="90"><rect width="160" height="90" rx="12" fill="${c}"/>
<text x="80" y="58" text-anchor="middle" font-family="Arial Black,Arial" font-size="34" fill="#fff">${mark}</text></svg>`
  return "data:image/svg+xml;utf8," + encodeURIComponent(svg)
}

const liveCats = [["1", "USA | Sports"], ["2", "USA | News"], ["3", "USA | Entertainment"], ["4", "USA | Kids"], ["5", "Movies 24/7"], ["6", "FR | France"]]
const channelNames = [
  ["Sports One HD", "1"], ["Golf Network", "1"], ["Hoops TV", "1"], ["Fight Night", "1"], ["Soccer World", "1"], ["CBS Chicago HD", "1"],
  ["ESPN HD", "1"], ["FOX Chicago", "1"], ["News 24", "2"], ["World Report", "2"], ["Business Daily", "2"], ["Comedy Central HD", "3"],
  ["Drama Plus", "3"], ["Cartoon Fun", "4"], ["Kids Zone", "4"], ["Action Movies 24/7", "5"], ["Classic Cinema", "5"],
  ["ESPN FHD", "1"], ["FR: Canal Sport", "6"], ["FR: TF1 HD", "6"], ["FR: M6", "6"],
]
const shows = ["Night Shift", "The Harbor", "Cold Case Files", "Kitchen Wars", "Northern Lights", "Signal", "Paper Towns", "High Road"]
const movies = ["Heat Wave (2024)", "The Long Drive (2023)", "Blue Summit (2022)", "Last Train (2025)", "Gold Coast (2021)", "Paper Moon (2020)",
  "The Crossing (2024)", "Stormfront (2023)", "Low Tide (2019)", "Midnight Run (2022)", "Echo Park (2025)", "City Lights (2018)", "EN - Heat Wave (2024) [4K]"]

const titles = ["College Football Live", "Champions Tour, Round 3", "Basketball: Late Game", "Classic Bouts", "Weekend Highlights",
  "NFL Football: Panthers at Steelers", "SportsCenter", "Bears at Packers", "Evening Report", "World Tonight", "Market Wrap",
  "Stand-Up Hour", "The Harbor", "Toon Time", "Puzzle Pals", "Heat Wave", "Paper Moon"]

const b64 = (s: string) => btoa(unescape(encodeURIComponent(s)))

export async function demoFetch(url: string): Promise<unknown> {
  await new Promise((r) => setTimeout(r, 120))
  const action = /action=([a-z_]+)/.exec(url)?.[1]
  const now = Math.floor(Date.now() / 1000)
  switch (action) {
    case undefined:
      return { user_info: { auth: 1, status: "Active", exp_date: String(now + 50 * 86400), max_connections: "1", active_cons: "0" } }
    case "get_live_categories":
      return liveCats.map(([id, name]) => ({ category_id: id, category_name: name }))
    case "get_live_streams":
      return channelNames.map(([name, cat], i) => ({ stream_id: 100 + i, num: 101 + i, name, stream_icon: logo(name, i), category_id: cat, epg_channel_id: "" }))
    case "get_short_epg": {
      const id = Number(/stream_id=(\d+)/.exec(url)?.[1] ?? 100) - 100
      const start = Math.floor(now / 1800) * 1800 - 1800 + (id % 3) * 600
      return {
        epg_listings: [0, 1, 2, 3].map((k) => ({
          title: b64(k === 0 ? titles[id % titles.length] : ["Game Night", "The Briefing", "Late Show", "Highlights"][(id + k) % 4]),
          description: b64("Highlights, scores and analysis, with live look-ins as the late games get under way."),
          start_timestamp: String(start + k * 3600), stop_timestamp: String(start + (k + 1) * 3600),
        })),
      }
    }
    case "get_vod_categories":
      return [["10", "New Releases"], ["11", "Action"], ["12", "Comedy"]].map(([id, name]) => ({ category_id: id, category_name: name }))
    case "get_vod_streams":
      return movies.map((name, i) => ({ stream_id: 500 + i, name, stream_icon: art(name.replace(/ \(\d+\)/, ""), i), category_id: String(10 + (i % 3)),
        container_extension: name.includes("[4K]") ? "mkv" : "mp4", rating: String(6 + (i % 4)), added: String(now - i * 86400) }))
    case "get_series_categories":
      return [["20", "Drama"], ["21", "Reality"]].map(([id, name]) => ({ category_id: id, category_name: name }))
    case "get_series":
      return shows.map((name, i) => ({ series_id: 800 + i, name, cover: art(name, i + 2), category_id: String(20 + (i % 2)), rating: "8",
        last_modified: String(now - i * 3600), plot: "A crew working the overnight shift finds out how much a city can hide after dark.", genre: "Drama", releaseDate: "2024-03-01",
        backdrop_path: [art(name, i + 2, 1280, 720)] }))
    case "get_vod_info": {
      const i = Number(/vod_id=(\d+)/.exec(url)?.[1] ?? 500) - 500
      return { info: { plot: "A retired driver takes one last job across three states, with a passenger who isn't who she says.", genre: "Action, Thriller",
        releasedate: "2024-06-01", duration: "01:52:00", rating: "7.4", director: "Sam Ortiz", cast: "Ava Reyes, Marcus Lee, Dana Cole", youtube_trailer: "aqz-KE-bpKQ",
        backdrop_path: [art(movies[i % movies.length].replace(/ \(\d+\)/, ""), i, 1280, 720)] }, movie_data: { name: movies[i % movies.length], container_extension: "mp4" } }
    }
    case "get_series_info": {
      const i = Number(/series_id=(\d+)/.exec(url)?.[1] ?? 800) - 800
      const ep = (s: number, n: number) => ({ id: `${i}${s}${n}`, episode_num: n, season: s, title: `Episode ${n}`, container_extension: "mp4",
        info: { plot: "Things get complicated.", duration_secs: 2580, movie_image: art(`S${s} E${n}`, n, 640, 360) } })
      return { info: { name: shows[i % shows.length], plot: "A crew working the overnight shift finds out how much a city can hide after dark.", genre: "Drama",
        releaseDate: "2024-03-01", rating: "8.1", cover: art(shows[i % shows.length], i + 2), backdrop_path: [art(shows[i % shows.length], i + 2, 1280, 720)] },
        episodes: { "1": [1, 2, 3, 4, 5, 6].map((n) => ep(1, n)), "2": [1, 2, 3, 4].map((n) => ep(2, n)) } }
    }
  }
  return null
}
