"""Drives the TV app on a virtual Android TV with the remote's buttons, takes screenshots and keeps any crash log."""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

OUT = sys.argv[1]
APK = sys.argv[2]
ONLY = sys.argv[3] if len(sys.argv) > 3 else ""
PKG = "com.tchabra.couchtv"
os.makedirs(OUT, exist_ok=True)
step = 0


def adb(*args, timeout=60):
    try:
        return subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        return subprocess.CompletedProcess(args, 1, "", "timeout")


def log(msg):
    print(msg, flush=True)
    with open(f"{OUT}/steps.txt", "a") as f:
        f.write(msg + "\n")


def shot(name):
    global step
    step += 1
    path = f"{OUT}/{step:02d}-{name}.png"
    with open(path, "wb") as f:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=f, timeout=60)
    log(f"screenshot {path}")


def dump():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    return adb("shell", "cat", "/sdcard/ui.xml").stdout


def center(rid):
    xml = dump()
    try:
        root = ET.fromstring(xml[xml.find("<"):])
    except ET.ParseError:
        return None
    for n in root.iter("node"):
        if n.get("resource-id") == f"{PKG}:id/{rid}":
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
            return (x1 + x2) // 2, (y1 + y2) // 2
    return None


def tap(rid):
    c = center(rid)
    if not c:
        log(f"couldn't find {rid}")
        return False
    adb("shell", "input", "tap", str(c[0]), str(c[1]))
    return True


def key(name, n=1, pause=0.4):
    for _ in range(n):
        adb("shell", "input", "keyevent", name)
        time.sleep(pause)


def hide_keyboard():
    if "mInputShown=true" in adb("shell", "dumpsys", "input_method").stdout:
        key("KEYCODE_BACK")


def type_into(rid, text):
    if not tap(rid):
        return
    time.sleep(0.6)
    key("KEYCODE_MOVE_END", pause=0.1)
    key("KEYCODE_DEL", 40, pause=0.02)
    adb("shell", "input", "text", text.replace(" ", "%s"))
    time.sleep(0.4)
    hide_keyboard()


def crash_text():
    """Crash log lines for this app only (the system's own TV apps crash on their own sometimes)."""
    out, keep = [], False
    for line in adb("logcat", "-d", "-b", "crash").stdout.splitlines():
        if "FATAL EXCEPTION" in line:
            keep = False
        if f"Process: {PKG}" in line:
            keep = True
            out.append(line)
            continue
        if keep:
            out.append(line)
    return "\n".join(out).strip()


def alive():
    return PKG in adb("shell", "pidof", PKG).stdout or adb("shell", "pidof", PKG).stdout.strip() != ""


def check(label):
    c = crash_text()
    a = alive()
    log(f"[{label}] app running: {a}; crash log: {'YES' if c else 'none'}")
    if c:
        with open(f"{OUT}/crash-{label}.txt", "w") as f:
            f.write(c)
        log("----- crash -----\n" + "\n".join(c.splitlines()[:80]) + "\n-----------------")
        adb("logcat", "-c", "-b", "crash")
    return bool(c) or not a


def launch():
    # The "service" extra points posters and details at the pretend provider's stand-in TMDB.
    adb("shell", "am", "start", "-n", f"{PKG}/.ui.MainActivity", "--es", "service", "http://10.0.2.2:8000")
    time.sleep(6)


def slow(seconds):
    import urllib.request
    urllib.request.urlopen(f"http://127.0.0.1:8000/test/slow?s={seconds}").read()


def startup():
    """Home while the lists are still coming in, then opened again with them already on the TV."""
    for i in range(9):
        time.sleep(0.8)
        shot(f"first-{i}")
    time.sleep(20)
    shot("first-done")
    slow(0)
    time.sleep(12)
    for again in range(2):
        adb("shell", "am", "force-stop", PKG)
        time.sleep(1)
        adb("shell", "am", "start", "-n", f"{PKG}/.ui.MainActivity")
        for i in range(6):
            shot(f"again{again}-{i}")
            time.sleep(0.3)
        time.sleep(3 if again == 0 else 20)


log(adb("install", "-r", APK, timeout=180).stdout)
adb("logcat", "-c")
adb("logcat", "-c", "-b", "crash")
launch()
shot("start")

# Sign in to the pretend provider.
if center("login_server"):
    type_into("login_server", "http://10.0.2.2:8000")
    type_into("login_username", "test")
    type_into("login_password", "test")
    shot("login-filled")
    if ONLY == "startup":
        slow(9)
    tap("login_button")
    if ONLY == "startup":
        startup()
    time.sleep(15)
shot("home")
check("home")

def focused():
    """The id and text of whatever the remote is on right now."""
    xml = dump()
    try:
        root = ET.fromstring(xml[xml.find("<"):])
    except ET.ParseError:
        return "?"
    for n in root.iter("node"):
        if n.get("focused") == "true":
            return f"{n.get('resource-id', '').split('/')[-1]} '{n.get('text', '')[:40]}'"
    return "nothing focused"


def remote(label, *keys, wait=1.0):
    """Press remote buttons, then log where focus ended up and check for a crash."""
    for k in keys:
        key("KEYCODE_" + k, pause=0.45)
    time.sleep(wait)
    log(f"{label}: focus on {focused()}")
    shot(label)
    if check(label):
        launch()
        return False
    return True


def to_tabs():
    key("KEYCODE_BACK", pause=0.8)
    if "tab_" not in focused():
        key("KEYCODE_BACK", pause=0.8)


TABS = ["tab_home", "tab_live", "tab_sports", "tab_movies", "tab_shows", "tab_mylist", "top_search", "top_settings"]


def goto_tab(name, wait=6):
    """Back up to the tab bar, then walk across to a tab with the remote."""
    for _ in range(3):
        if focused().split(" ")[0] in TABS:
            break
        key("KEYCODE_BACK", pause=0.8)
    for _ in range(10):
        f = focused().split(" ")[0]
        if f not in TABS:
            key("KEYCODE_BACK", pause=0.8)
            continue
        here, want = TABS.index(f), TABS.index(name)
        if here == want:
            break
        key("KEYCODE_DPAD_RIGHT" if want > here else "KEYCODE_DPAD_LEFT", pause=0.5)
    time.sleep(wait)
    log(f"goto {name}: on {focused()}")


def season_shown():
    """Season pills on screen, with the one the remote is on in brackets."""
    xml = dump()
    try:
        root = ET.fromstring(xml[xml.find("<"):])
    except ET.ParseError:
        return "?"
    return " ".join(("[%s]" if n.get("focused") == "true" else "%s") % n.get("text")[7:] for n in root.iter("node") if re.match(r"Season \d+$", n.get("text", "")))


def seasons():
    """A show with 34 seasons: every one can be reached, slowly and with the button held down."""
    goto_tab("tab_shows")
    remote("seasons-open", "DPAD_DOWN", "DPAD_DOWN", "DPAD_CENTER", wait=6)
    remote("seasons-row", "DPAD_DOWN", wait=1)
    log("pills: " + season_shown())
    for i in range(12):
        key("KEYCODE_DPAD_RIGHT", pause=0.8)
        log("pills: " + season_shown())
    remote("seasons-slow")
    remote("seasons-episodes", "DPAD_DOWN", "DPAD_RIGHT")
    remote("seasons-back-up", "DPAD_UP")
    log("pills: " + season_shown())
    adb("shell", "input", "keyevent", *["KEYCODE_DPAD_RIGHT"] * 40)
    remote("seasons-held", wait=2)
    log("pills: " + season_shown())
    adb("shell", "input", "keyevent", *["KEYCODE_DPAD_LEFT"] * 15)
    remote("seasons-held-left", wait=2)
    log("pills: " + season_shown())
    remote("seasons-exit", "BACK", wait=2)


if ONLY == "startup":
    for _ in range(5):
        if "surprise" in focused():
            break
        key("DPAD_RIGHT")
    remote("surprise-first", "DPAD_CENTER", wait=0.4)
    for i in range(3):
        remote(f"surprise-next-{i}", "MEDIA_FAST_FORWARD", wait=0.4)
        time.sleep(3)
    remote("surprise-fast", *["MEDIA_FAST_FORWARD"] * 5, wait=1)
    remote("surprise-done", "BACK", wait=1)
    goto_tab("tab_movies", wait=8)
    remote("moods", "DPAD_DOWN", "DPAD_UP", wait=1)
    for _ in range(9):
        if "Funny" in focused():
            break
        key("DPAD_LEFT")
    remote("mood-0", "DPAD_CENTER", wait=0.4)
    for i in range(1, 6):
        remote(f"mood-{i}", "DPAD_UP", "DPAD_RIGHT", "DPAD_CENTER", wait=0.4)
    remote("movies-back", "BACK", "BACK", wait=2)
    goto_tab("tab_sports", wait=6)
    remote("sports-scrolled", *["DPAD_DOWN"] * 5, wait=1.5)
    remote("sports-back", "BACK", wait=1)
    goto_tab("tab_live", wait=4)
    remote("live-scrolled", *["DPAD_DOWN"] * 9, wait=2)
    remote("player-open", "DPAD_CENTER", wait=5)
    remote("player-retry", "DPAD_CENTER", wait=3)
    adb("shell", "input", "keyevent", *["KEYCODE_DPAD_UP"] * 25)
    remote("player-held", wait=0.1)
    remote("player-settled", wait=4)
    remote("player-games", "MENU", wait=5)
    remote("player-back", "BACK", "BACK", wait=2)
    goto_tab("tab_movies", wait=5)
    remote("movie-page", "DPAD_DOWN", "DPAD_DOWN", "DPAD_CENTER", wait=6)
    remote("movie-page-back", "BACK", wait=2)
    goto_tab("tab_home", wait=2)
    for i in range(6):
        remote(f"home-down-{i}", "DPAD_DOWN", wait=0.8)
    remote("home-back-up", "BACK", wait=1)
    text = adb("logcat", "-d").stdout
    with open(f"{OUT}/logcat.txt", "w") as f:
        f.write(text)
    for line in text.splitlines():
        if " CouchTV " in line or "Displayed com.tchabra" in line or "Skipped" in line or "Davey" in line:
            log(line)
    check("end")
    sys.exit(0)

if ONLY == "seasons":
    key("KEYCODE_DPAD_DOWN")
    seasons()
    goto_tab("tab_live")
    remote("live-pills", "DPAD_DOWN", wait=1)
    if "Sports" not in focused():
        remote("live-pills-up", "DPAD_UP", wait=1)
    adb("shell", "input", "keyevent", *["KEYCODE_DPAD_RIGHT"] * 30)
    remote("live-pills-held", wait=2)
    goto_tab("top_settings", wait=1)
    remote("settings-low", "DPAD_CENTER", *["DPAD_DOWN"] * 9, wait=1)
    with open(f"{OUT}/logcat.txt", "w") as f:
        f.write(adb("logcat", "-d").stdout)
    sys.exit(0)

# Everything from here on uses only the remote, the way it's used on the Fire TV.
key("KEYCODE_DPAD_DOWN")
time.sleep(1)
remote("home-start", wait=0.5)
remote("home-down", "DPAD_DOWN", "DPAD_DOWN")
remote("home-right", "DPAD_RIGHT", "DPAD_RIGHT")
remote("home-back", "BACK", wait=1)

for tab in ["tab_live", "tab_sports", "tab_movies", "tab_shows", "tab_mylist"]:
    goto_tab(tab)
    n = tab[4:]
    remote(f"{n}-tab", wait=0.5)
    remote(f"{n}-down1", "DPAD_DOWN", wait=1.5)
    remote(f"{n}-down2", "DPAD_DOWN", "DPAD_RIGHT", "DPAD_RIGHT", wait=1.5)
    remote(f"{n}-deep", "DPAD_DOWN", "DPAD_DOWN", "DPAD_DOWN", wait=1.5)
    remote(f"{n}-up", "DPAD_UP", "DPAD_UP", "DPAD_UP", "DPAD_UP", "DPAD_UP", wait=1.5)
    remote(f"{n}-back", "BACK", wait=1)

# Search: type "wild" with the letters on screen (a b c d e f / g h i j k l / ...), then browse the results.
goto_tab("top_search", wait=1)
remote("search-open", "DPAD_CENTER", wait=2)
remote("search-w", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_DOWN", "DPAD_DOWN", "DPAD_DOWN", "DPAD_CENTER", wait=0.5)
remote("search-i", "DPAD_UP", "DPAD_UP", "DPAD_LEFT", "DPAD_LEFT", "DPAD_CENTER", wait=0.5)
remote("search-l", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER", wait=0.5)
remote("search-d", "DPAD_UP", "DPAD_LEFT", "DPAD_LEFT", "DPAD_CENTER", wait=4)
remote("search-results", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_RIGHT", wait=1.5)
remote("search-results-down", "DPAD_DOWN", "DPAD_DOWN", wait=1.5)
remote("search-back-to-letters", "BACK", wait=1)
# A typo: clear, then "wlid" should still find "Wild ..." titles.
remote("search-clear", "DPAD_DOWN", "DPAD_DOWN", "DPAD_DOWN", "DPAD_DOWN", "DPAD_DOWN", "DPAD_DOWN", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER", wait=1)
remote("search-back", "BACK", "BACK", wait=1.5)

# Settings, including the Sync row.
goto_tab("top_settings", wait=1)
remote("settings-open", "DPAD_CENTER", wait=3)
remote("settings-down", "DPAD_DOWN", "DPAD_DOWN", "DPAD_DOWN", wait=1)
remote("settings-back", "BACK", wait=1)

# Live TV player: open a channel, flip channels, open the channel list, back out.
goto_tab("tab_live")
remote("player-open", "DPAD_DOWN", "DPAD_CENTER", "DPAD_CENTER", wait=6)
remote("player-flip", "DPAD_UP", wait=4)
remote("player-panel", "DPAD_LEFT", wait=2)
remote("player-panel-move", "DPAD_DOWN", "DPAD_DOWN", "DPAD_RIGHT", wait=2)
remote("player-back", "BACK", "BACK", wait=3)

# Movies: open a title, look around, back.
goto_tab("tab_movies")
remote("movie-open", "DPAD_DOWN", "DPAD_DOWN", "DPAD_CENTER", wait=6)
remote("movie-detail-down", "DPAD_DOWN", "DPAD_DOWN", wait=1.5)
remote("movie-back", "BACK", wait=3)

# Shows: open a show, move into the episodes, back.
goto_tab("tab_shows")
remote("show-open", "DPAD_DOWN", "DPAD_DOWN", "DPAD_CENTER", wait=6)
remote("show-episodes", "DPAD_DOWN", "DPAD_DOWN", "DPAD_RIGHT", wait=1.5)
remote("show-back", "BACK", wait=3)

# Sports: open a game's menu.
goto_tab("tab_sports")
remote("sports-game", "DPAD_DOWN", "DPAD_CENTER", wait=3)
remote("sports-game-back", "BACK", wait=2)

# ---- New this round ----

# Movies: smart rows (Popular this week with numbers), a movie page with versions, the trailer and "Wrong match?".
goto_tab("tab_movies", wait=10)
remote("smart-rows", "DPAD_DOWN", wait=2)
remote("smart-rows-2", "DPAD_DOWN", wait=2)
remote("smart-movie", "DPAD_CENTER", wait=7)
remote("smart-movie-trailer", "DPAD_RIGHT", wait=1)
remote("trailer-open", "DPAD_CENTER", wait=8)
remote("trailer-pause", "DPAD_CENTER", wait=2)
remote("trailer-skip", "DPAD_RIGHT", wait=2)
remote("trailer-back", "BACK", wait=3)
remote("movie-versions", "DPAD_DOWN", wait=1.5)
remote("movie-wrong-match", "MENU", wait=4)
remote("movie-wrong-match-back", "BACK", wait=1.5)
remote("movie-back2", "BACK", wait=3)

# Movies: In the mood for… and Surprise me. Down goes to the first poster; Up from there to the moods.
goto_tab("tab_movies", wait=6)
remote("mood-chips", "DPAD_DOWN", "DPAD_UP", wait=1)
for _ in range(9):
    if "Funny" in focused(): break
    key("DPAD_LEFT")
remote("mood-pick", "DPAD_CENTER", wait=5)
remote("mood-back-to-chips", "DPAD_UP", wait=1)
remote("mood-next", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER", wait=5)
remote("mood-again", "DPAD_UP", wait=1)
remote("mood-leave-early", "DPAD_RIGHT", "DPAD_CENTER", "DPAD_UP", wait=5)
for _ in range(5):
    if "ctl_surprise" in focused(): break
    key("DPAD_RIGHT")
remote("surprise-chip", wait=0.5)
remote("surprise-open", "DPAD_CENTER", wait=6)
remote("surprise-spin", "MEDIA_FAST_FORWARD", wait=5)
remote("surprise-spin-fast", "MEDIA_FAST_FORWARD", "MEDIA_FAST_FORWARD", "MEDIA_FAST_FORWARD", wait=5)
remote("surprise-more", "MENU", wait=5)
remote("surprise-more-back", "BACK", wait=2)
remote("surprise-back", "BACK", wait=2)

# Home: Surprise me next to the top title.
goto_tab("tab_home", wait=4)
remote("home-surprise", "DPAD_DOWN", "DPAD_RIGHT", "DPAD_RIGHT", wait=1)
remote("home-surprise-open", "DPAD_CENTER", wait=6)
remote("home-surprise-back", "BACK", wait=2)

# Live TV: Swap and Game Hop.
goto_tab("tab_live")
remote("hop-open", "DPAD_DOWN", "DPAD_CENTER", "DPAD_CENTER", wait=7)
remote("hop-flip", "DPAD_UP", wait=4)
remote("hop-swap", "MEDIA_REWIND", wait=4)
remote("hop-next-game", "MEDIA_FAST_FORWARD", wait=4)
remote("hop-games", "MENU", wait=4)
remote("hop-games-move", "DPAD_DOWN", wait=1)
remote("hop-games-close", "DPAD_RIGHT", wait=1)
remote("hop-back", "BACK", "BACK", wait=3)

# Home: the Tidy suggestion, then Tidy itself (look inside a group, then hide).
goto_tab("tab_home")
remote("home-tidy", "DPAD_DOWN", "DPAD_DOWN", wait=2)
remote("tidy-open", "DPAD_CENTER", wait=6)
remote("tidy-group", "MENU", wait=2)
remote("tidy-group-back", "BACK", wait=1)
remote("tidy-hide-button", "DPAD_UP", wait=1)
remote("tidy-apply", "DPAD_CENTER", wait=4)

# Settings: TMDB status, Undo Tidy, Follow teams.
goto_tab("top_settings", wait=1)
remote("settings2-open", "DPAD_CENTER", wait=3)
remote("settings2-tmdb", "DPAD_DOWN", "DPAD_DOWN", "DPAD_DOWN", wait=1)
remote("settings2-tmdb-open", "DPAD_CENTER", wait=4)
remote("settings2-tmdb-close", "BACK", wait=1)
remote("settings2-left", "DPAD_LEFT", wait=1)
for i in range(10):
    remote(f"settings2-down{i}", "DPAD_DOWN", wait=0.6)
    f = focused()
    if "set_edit_home" in f:
        remote("edithome-open", "DPAD_CENTER", wait=3)
        remote("edithome-hide", "DPAD_CENTER", wait=1)
        remote("edithome-show", "DPAD_CENTER", wait=1)
        remote("edithome-hide2", "DPAD_CENTER", wait=1)
        remote("edithome-pick", "DPAD_DOWN", "MENU", wait=1)
        remote("edithome-move", "DPAD_DOWN", "DPAD_DOWN", wait=1)
        remote("edithome-drop", "DPAD_CENTER", wait=1)
        remote("edithome-back", "BACK", wait=2)
    if "set_untidy" in f:
        remote("untidy-open", "DPAD_CENTER", wait=2)
        remote("untidy-confirm", "DPAD_RIGHT", "DPAD_CENTER", wait=3)
    if "set_teams" in f:
        remote("teams-open", "DPAD_CENTER", wait=8)
        remote("teams-list", "DPAD_DOWN", wait=1)
        remote("teams-follow", "DPAD_CENTER", wait=1)
        remote("teams-league", "DPAD_UP", "DPAD_RIGHT", wait=6)
        remote("teams-back", "BACK", wait=2)
        break

# Home again: My teams row and, if the team is playing, the team on top.
goto_tab("tab_home", wait=8)
remote("home-teams", "DPAD_DOWN", "DPAD_DOWN", wait=2)

with open(f"{OUT}/logcat.txt", "w") as f:
    f.write(adb("logcat", "-d", "-v", "time", timeout=120).stdout)
log("done")
