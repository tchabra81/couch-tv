"""A pretend IPTV provider (Xtream Codes API) for testing the TV app on a virtual device.

Serves made-up channels, movies and shows in roughly the shapes real providers send,
including the messy bits: blank ratings, missing dates, odd category ids.
"""
import base64
import json
import os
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
# Categories "Tidy your library" should offer to hide.
foreign_cats = [("7", "FR | France"), ("8", "DE | Deutschland"), ("9", "AR | Arabic"), ("10", "TR | Turkey"), ("11", "IN | Hindi")]
networks = ["ESPN", "ESPN2", "FS1", "CBS Chicago", "NBC Chicago", "FOX Chicago", "ABC Chicago", "NFL Network", "BTN", "TNT", "TBS", "CNN", "Fox News", "MSNBC",
            "Comedy Central", "AMC", "FX", "Disney", "Nickelodeon", "Sky Sports Main Event", "Sky Sports Premier League"]
live = []
for i in range(400):
    cat = live_cats[i % len(live_cats)][0]
    name = f"US: {networks[i % len(networks)]}{' HD' if i % 3 == 0 else ''}{' ' + str(i) if i >= len(networks) else ''}"
    live.append({"num": i + 1, "name": name, "stream_type": "live", "stream_id": 1000 + i, "stream_icon": f"{BASE}/img/l{i}.png" if i % 4 else "",
                 "epg_channel_id": f"ch{i}" if i % 5 else None, "added": str(now - i * 3600), "category_id": cat, "tv_archive": 0})

for j, (c, n) in enumerate(foreign_cats):
    for k in range(3):
        live.append({"num": 500 + j * 3 + k, "name": f"{n.split(' |')[0]}: Channel {k + 1}", "stream_type": "live", "stream_id": 3000 + j * 3 + k, "stream_icon": "",
                     "epg_channel_id": None, "added": str(now), "category_id": c, "tv_archive": 0})
# Extra copies of the same channel (duplicates Tidy finds).
for k, q in enumerate(["FHD", "4K"]):
    live.append({"num": 600 + k, "name": f"US: ESPN {q}", "stream_type": "live", "stream_id": 3100 + k, "stream_icon": "", "epg_channel_id": None,
                 "added": str(now), "category_id": "1", "tv_archive": 0})
live_cats = live_cats + foreign_cats

vod_cats = [(str(100 + i), n) for i, n in enumerate(["NEW RELEASES", "4K MOVIES", "ACTION", "COMEDY", "DRAMA", "HORROR", "KIDS", "DOCUMENTARY", "SCI-FI",
                                                      "THRILLER", "ROMANCE", "ANIMATION", "CLASSICS", "WAR", "WESTERN", "CRIME", "FAMILY", "MUSIC",
                                                      "SPORTS MOVIES", "STAND UP", "CHRISTMAS", "OSCAR WINNERS", "TOP 100", "MARVEL", "DC"])]
words = ["Last", "Night", "City", "Gold", "Storm", "Run", "Shadow", "Blue", "Iron", "Silent", "River", "Fire", "Dark", "Lost", "Road", "Edge", "Heart", "Wild"]
movies = []
for i in range(int(os.environ.get("MOVIES") or 3000)):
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

# A 4K copy of some movies: one card, with a choice of versions on the movie's page.
for i in range(30):
    base = movies[i * 3 + 1]
    movies.append(dict(base, name=f"EN - {base['name']} [4K]", stream_id=60000 + i, container_extension="mkv", category_id=vod_cats[1][0]))


def clean_title(name):
    import re
    n = re.sub(r"^(EN|4K) - ", "", name)
    n = re.sub(r"\s*\[4K\]$", "", n)
    m = re.search(r"\s*\((\d{4})\)$", n)
    return (n[:m.start()] if m else n).strip(), int(m.group(1)) if m else 0


titles = []
for m in movies[:600]:
    t, y = clean_title(m["name"])
    if (t, y) not in titles:
        titles.append((t, y))

series_cats = [(str(300 + i), n) for i, n in enumerate(["DRAMA", "COMEDY", "REALITY", "KIDS", "CRIME", "DOCUMENTARY", "ANIME", "SCI-FI"])]
series = []
for i in range(600):
    series.append({"num": i + 1, "name": f"{rnd.choice(words)} {rnd.choice(['Files', 'Shift', 'House', 'Bay', 'Club'])}", "series_id": 9000 + i,
                   "cover": f"{BASE}/img/s{i}.png", "plot": "Things happen to people.", "cast": "", "director": "", "genre": rnd.choice(["Drama", "Comedy", ""]),
                   "releaseDate": rnd.choice(["2021-04-01", "", None, "2019"]), "last_modified": str(now - i * 7200), "rating": rnd.choice(["8", "", "7.1"]),
                   "backdrop_path": [f"{BASE}/img/b{i}.png"] if i % 2 else [], "category_id": series_cats[i % len(series_cats)][0]})


def b64(s):
    return base64.b64encode(s.encode()).decode()


slow = 0  # seconds the big lists take, set by the test through /test/slow?s=


def answer(q):
    action = q.get("action", [None])[0]
    if slow and action in ("get_vod_streams", "get_series"):
        time.sleep(slow)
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
                         "backdrop_path": [f"{BASE}/img/bd{vid}.png"], "youtube_trailer": "M7lc1UVf-VE"}, "movie_data": {"stream_id": vid, "name": "Movie", "container_extension": "mp4"}}
    if action == "get_series_info":
        sid = int(q.get("series_id", ["9000"])[0])
        ep = lambda s, n: {"id": f"{sid}{s}{n}", "episode_num": n, "title": f"Episode {n}", "container_extension": "mkv", "season": s,
                           "info": {"duration_secs": 2600, "movie_image": f"{BASE}/img/e{sid}{s}{n}.png", "plot": "Stuff."}}
        return {"seasons": [], "info": {"name": "Show", "cover": f"{BASE}/img/s.png", "plot": "A show.", "genre": "Drama", "releaseDate": "2020-01-01"},
                "episodes": {str(s): [ep(s, n) for n in range(1, 12)] for s in range(1, 35)}}  # A long one, like Dancing with the Stars.
    return []


def brief(i, kind="movie"):
    t, y = titles[i % len(titles)]
    return {"id": 1000 + i, "t": t, "y": y, "p": f"/fake{i}.jpg", "b": f"/fakeb{i}.jpg", "r": round(6 + (i % 30) / 10, 1), "n": 500, "o": f"TMDB says: {t} is a film about {t.lower()}. " + ("When everything they counted on is gone, two old friends have one night to cross the city, settle a debt and find out who sold them out before the sun comes up and the whole story ends for good. " if i % 2 else "")}


def tmdb(path, q, body):
    """Stands in for the Couch TV service's TMDB routes."""
    if path == "/tmdb/match":
        items = (body or {}).get("items", [])
        if (body or {}).get("all"):
            return {"options": [brief(i) for i in range(5)]}
        out = []
        for it in items:
            want = (it.get("q") or "").lower()
            hit = next((i for i, (t, y) in enumerate(titles) if t.lower() == want), None)
            out.append(brief(hit) if hit is not None else None)
        return {"results": out}
    if path == "/tmdb/list":
        name = q.get("list", [""])[0]
        order = list(range(0, 40)) if name == "trending" else list(range(40, 100))
        return {"results": [brief(i) for i in order]}
    if path == "/tmdb/discover":
        start = {"funny": 100, "scary": 140, "date": 180}.get(q.get("mood", [""])[0], 200)
        return {"results": [brief(i) for i in range(start, start + 30)]}
    if path == "/tmdb/similar":
        return {"results": [brief(i) for i in range(10, 30)]}
    if path == "/tmdb/details":
        i = int(q.get("id", ["1000"])[0]) - 1000
        d = brief(i)
        d.update({"tag": "One last job.", "gen": ["Action", "Thriller"], "rt": 112, "cert": "PG-13", "by": "Sam Ortiz", "trailer": "M7lc1UVf-VE",
                  "cast": [{"n": "Ava Reyes", "c": "Mara"}, {"n": "Marcus Lee", "c": "Dutch"}, {"n": "Dana Cole", "c": "Kane"}]})
        return d
    return None


TRAILER = b"""<!doctype html><html><body style="margin:0;background:#111;color:#ccc;font:28px sans-serif;display:flex;align-items:center;justify-content:center;height:100vh">
<div id="s">Trailer playing</div><script>var playing=true;function toggle(){playing=!playing;document.getElementById('s').textContent=playing?'Trailer playing':'Trailer paused'}
function skip(n){document.getElementById('s').textContent='Skipped '+n+'s'}</script></body></html>"""


class Handler(BaseHTTPRequestHandler):
    def reply(self, obj, ctype="application/json"):
        body = obj if isinstance(obj, bytes) else json.dumps(obj).encode()
        self.send_response(200)
        self.send_header("content-type", ctype)
        self.send_header("content-length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        u = urlparse(self.path)
        n = int(self.headers.get("content-length") or 0)
        body = json.loads(self.rfile.read(n) or b"{}")
        r = tmdb(u.path, parse_qs(u.query), body)
        if r is None:
            self.send_response(404)
            self.end_headers()
            return
        self.reply(r)

    def do_GET(self):
        u = urlparse(self.path)
        if u.path == "/":
            return self.reply({"ok": True, "service": "couch-tv-sync", "v": 2, "sync": False, "tmdb": True})
        if u.path == "/test/slow":
            global slow
            slow = float(parse_qs(u.query).get("s", ["0"])[0])
            return self.reply({"slow": slow})
        if u.path == "/trailer":
            return self.reply(TRAILER, "text/html")
        if u.path.startswith("/tmdb/"):
            r = tmdb(u.path, parse_qs(u.query), None)
            if r is not None:
                return self.reply(r)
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
