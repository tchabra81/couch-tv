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
    return adb("logcat", "-d", "-b", "crash").stdout.strip()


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

# 1. Tap each tab directly.
for tab in ["tab_live", "tab_sports", "tab_movies", "tab_shows", "tab_mylist"]:
    if not alive():
        launch()
    tap(tab)
    time.sleep(10)
    shot(f"tap-{tab}")
    if check(f"tap-{tab}"):
        launch()

# 2. The remote: go back to Home, then move right across the tabs.
if not alive():
    launch()
tap("tab_home")
time.sleep(4)
key("KEYCODE_DPAD_UP", 5, pause=0.5)
for i, name in enumerate(["live", "sports", "movies", "shows"]):
    key("KEYCODE_DPAD_RIGHT")
    time.sleep(8)
    shot(f"remote-{name}")
    if check(f"remote-{name}"):
        launch()
        tap("tab_home")
        time.sleep(3)

# 3. On Movies: move down into the rows and across, and change the sort.
if not alive():
    launch()
tap("tab_movies")
time.sleep(8)
key("KEYCODE_DPAD_DOWN", 1, pause=1.5)
shot("movies-down1")
key("KEYCODE_DPAD_DOWN", 1, pause=1.5)
shot("movies-down2")
key("KEYCODE_DPAD_RIGHT", 4, pause=0.6)
key("KEYCODE_DPAD_DOWN", 3, pause=0.8)
shot("movies-rows")
check("movies-rows")
key("KEYCODE_DPAD_UP", 6, pause=0.6)
shot("movies-up")
check("movies-up")

# 4. Open a movie and a show from their rows.
for tab in ["tab_movies", "tab_shows"]:
    if not alive():
        launch()
    tap(tab)
    time.sleep(8)
    key("KEYCODE_DPAD_DOWN", 2, pause=1.2)
    key("KEYCODE_DPAD_CENTER")
    time.sleep(6)
    shot(f"open-from-{tab}")
    check(f"open-from-{tab}")
    key("KEYCODE_BACK")
    time.sleep(2)

# 5. Settings, with the Sync row.
if not alive():
    launch()
tap("top_settings")
time.sleep(4)
shot("settings")
check("settings")

with open(f"{OUT}/logcat.txt", "w") as f:
    f.write(adb("logcat", "-d", "-v", "time", timeout=120).stdout)
log("done")
