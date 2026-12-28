"""A pretend IPTV provider (Xtream Codes API) for testing the TV app on a virtual device.

Serves made-up channels, movies and shows in roughly the shapes real providers send,
including the messy bits: blank ratings, missing dates, odd category ids.
"""
import base64
import json
import random
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8000
HOST = sys.argv[2] if len(sys.argv) > 2 else "10.0.2.2"
BASE = f"http://{HOST}:{PORT}"
rnd = random.Random(7)
now = int(time.time())

# a small poster so pictures load
PNG = base64.b64decode(open(__file__.replace("mock_xtream.py", "poster.b64")).read())

live_cats = [("1", "USA | Sports"), ("2", "USA | News"), ("3", "USA | Entertainment"), ("4", "USA | Kids"), ("5", "UK | Sports"), ("6", "24/7 Movies")]
networks = ["ESPN", "ESPN2", "FS1", "CBS Chicago", "NBC Chicago", "FOX Chicago", "ABC Chicago", "NFL Network", "BTN", "TNT", "TBS", "CNN", "Fox News", "MSNBC",
            "Comedy Central", "AMC", "FX", "Disney", "Nickelodeon", "Sky Sports Main Event", "Sky Sports Premier League"]
live = []
for i in range(400):
    cat = live_cats[i % len(live_cats)][0]
    name = f"US: {networks[i % len(networks)]}{' HD' if i % 3 == 0 else ''}{' ' + str(i) if i >= len(networks) else ''}"
    live.append({"num": i + 1, "name": name, "stream_type": "live", "stream_id": 1000 + i, "stream_icon": f"{BASE}/img/l{i}.png" if i % 4 else "",
                 "epg_channel_id": f"ch{i}" if i % 5 else None, "added": str(now - i * 3600), "category_id": cat, "tv_archive": 0})

vod_cats = [(str(100 + i), n) for i, n in enumerate(["NEW RELEASES", "4K MOVIES", "ACTION", "COMEDY", "DRAMA", "HORROR", "KIDS", "DOCUMENTARY", "SCI-FI",
                                                      "THRILLER", "ROMANCE", "ANIMATION", "CLASSICS", "WAR", "WESTERN", "CRIME", "FAMILY", "MUSIC",
                                                      "SPORTS MOVIES", "STAND UP", "CHRISTMAS", "OSCAR WINNERS", "TOP 100", "MARVEL", "DC"])]
words = ["Last", "Night", "City", "Gold", "Storm", "Run", "Shadow", "Blue", "Iron", "Silent", "River", "Fire", "Dark", "Lost", "Road", "Edge", "Heart", "Wild"]
movies = []
for i in range(3000):
    year = rnd.randint(1960, 2026)
    title = f"{rnd.choice(words)} {rnd.choice(words)}"
    name = f"{title} ({year})" if i % 3 else (f"EN - {title}" if i % 2 else title)
    rating = rnd.choice(["7.5", "6", "", None, "0", "8.2", "N/A", 5, "10"])
    m = {"num": i + 1, "name": name, "stream_type": "movie", "stream_id": 50000 + i, "stream_icon": f"{BASE}/img/m{i}.png" if i % 7 else None,
         "rating": rating, "rating_5based": 3.5, "added": str(now - i * 1800) if i % 11 else "", "category_id": vod_cats[i % len(vod_cats)][0] if i % 97 else None,
         "container_extension": "mkv" if i % 4 == 0 else "mp4", "custom_sid": "", "direct_source": ""}
    if i % 5 == 0:
        m["year"] = str(year)
    if i % 13 == 0:
        m["category_ids"] = [int(vod_cats[i % len(vod_cats)][0])]
    movies.append(m)

series_cats = [(str(300 + i), n) for i, n in enumerate(["DRAMA", "COMEDY", "REALITY", "KIDS", "CRIME", "DOCUMENTARY", "ANIME", "SCI-FI"])]
series = []
for i in range(600):
    series.append({"num": i + 1, "name": f"{rnd.choice(words)} {rnd.choice(['Files', 'Shift', 'House', 'Bay', 'Club'])}", "series_id": 9000 + i,
                   "cover": f"{BASE}/img/s{i}.png", "plot": "Things happen to people.", "cast": "", "director": "", "genre": rnd.choice(["Drama", "Comedy", ""]),
                   "releaseDate": rnd.choice(["2021-04-01", "", None, "2019"]), "last_modified": str(now - i * 7200), "rating": rnd.choice(["8", "", "7.1"]),
                   "backdrop_path": [f"{BASE}/img/b{i}.png"] if i % 2 else [], "category_id": series_cats[i % len(series_cats)][0]})


def b64(s):
    return base64.b64encode(s.encode()).decode()


def answer(q):
    action = q.get("action", [None])[0]
    if action is None:
        return {"user_info": {"username": "test", "password": "test", "auth": 1, "status": "Active", "exp_date": str(now + 40 * 86400),
                              "is_trial": "0", "active_cons": "0", "max_connections": "1"}, "server_info": {"url": HOST, "port": str(PORT)}}
    if action == "get_live_categories":
        return [{"category_id": c, "category_name": n, "parent_id": 0} for c, n in live_cats]
    if action == "get_live_streams":
        return live
    if action == "get_vod_categories":
        return [{"category_id": c, "category_name": n, "parent_id": 0} for c, n in vod_cats]
    if action == "get_vod_streams":
        return movies
    if action == "get_series_categories":
        return [{"category_id": c, "category_name": n, "parent_id": 0} for c, n in series_cats]
    if action == "get_series":
        return series
    if action == "get_short_epg":
        sid = int(q.get("stream_id", ["1000"])[0])
        start = now // 1800 * 1800 - 1800
        return {"epg_listings": [{"title": b64(["Game Night", "SportsCenter", "The Briefing", "Late Show"][(sid + k) % 4]), "description": b64("Live coverage."),
                                  "start_timestamp": str(start + k * 3600), "stop_timestamp": str(start + (k + 1) * 3600)} for k in range(4)]}
    if action == "get_vod_info":
        vid = int(q.get("vod_id", ["50000"])[0])
        return {"info": {"plot": "A movie.", "genre": "Action", "releasedate": "2020-01-01", "duration": "01:45:00", "rating": "7", "cover_big": f"{BASE}/img/c{vid}.png",
                         "backdrop_path": [f"{BASE}/img/bd{vid}.png"]}, "movie_data": {"stream_id": vid, "name": "Movie", "container_extension": "mp4"}}
    if action == "get_series_info":
        sid = int(q.get("series_id", ["9000"])[0])
        ep = lambda s, n: {"id": f"{sid}{s}{n}", "episode_num": n, "title": f"Episode {n}", "container_extension": "mkv", "season": s,
                           "info": {"duration_secs": 2600, "movie_image": f"{BASE}/img/e{sid}{s}{n}.png", "plot": "Stuff."}}
        return {"seasons": [], "info": {"name": "Show", "cover": f"{BASE}/img/s.png", "plot": "A show.", "genre": "Drama", "releaseDate": "2020-01-01"},
                "episodes": {"1": [ep(1, n) for n in range(1, 9)], "2": [ep(2, n) for n in range(1, 7)]}}
    return []


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        u = urlparse(self.path)
        if u.path.startswith("/img/"):
            self.send_response(200)
            self.send_header("content-type", "image/png")
            self.end_headers()
            self.wfile.write(PNG)
            return
        if u.path.endswith("player_api.php"):
            body = json.dumps(answer(parse_qs(u.query))).encode()
            self.send_response(200)
            self.send_header("content-type", "application/json")
            self.send_header("content-length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        self.send_response(404)
        self.end_headers()

    def log_message(self, fmt, *args):
        sys.stderr.write("mock: " + (fmt % args) + "\n")


ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()
