"""Drives the TV app on a virtual Android TV with the remote's buttons, takes screenshots and keeps any crash log."""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

OUT = sys.argv[1]
APK = sys.argv[2]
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
    adb("shell", "monkey", "-p", PKG, "-c", "android.intent.category.LEANBACK_LAUNCHER", "1")
    time.sleep(6)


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
    tap("login_button")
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

# Search: open it, type, browse the results.
goto_tab("top_search", wait=1)
remote("search-open", "DPAD_CENTER", wait=2)
adb("shell", "input", "text", "wild")
time.sleep(2)
hide_keyboard()
remote("search-typed", wait=2)
remote("search-results", "DPAD_DOWN", "DPAD_DOWN", wait=1.5)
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

with open(f"{OUT}/logcat.txt", "w") as f:
    f.write(adb("logcat", "-d", "-v", "time", timeout=120).stdout)
log("done")
