#!/usr/bin/env python3
"""Drives Carry's body in an emulator (or a phone over adb) and checks what it does. Usage: body.py <apk> <out dir>
Needs a debug build. Every check prints the state it judged, so a failure can be read without running it again."""
import pathlib, re, shlex, subprocess, sys, time

APK, OUT = sys.argv[1], pathlib.Path(sys.argv[2]); OUT.mkdir(parents=True, exist_ok=True)
PKG = "com.inc0.carry"; results = []

def adb(*a, t=60, raw=False):
    r = subprocess.run(["adb", *a], capture_output=True, timeout=t)
    return r.stdout if raw else (r.stdout + r.stderr).decode(errors="replace").strip()
def sh(c, t=60): return adb("shell", c, t=t)
crashes = 0
def check(name, ok, seen):
    global crashes
    results.append((name, bool(ok))); print(("PASS " if ok else "FAIL ") + name + "\n     " + str(seen)[:600], flush=True)
    log = sh("logcat -d -b crash"); n = log.count(f"Process: {PKG}")
    if n > crashes: crashes = n; print(f"CRASH number {n}:\n" + log[log.rfind("FATAL EXCEPTION"):][:3500], flush=True)
def shot(name): (OUT / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p", raw=True))
def say(text=None):
    """Asks the body for its state, after saying something to it."""
    sh("logcat -b main -c"); sh(f"am broadcast -a {PKG}.BODY -n {PKG}/carry.Shell" + (" --es say " + shlex.quote(text) if text else ""))
    for _ in range(20):
        o = sh("logcat -d -s CarryBody:I")
        if "doing=" in o or "no body" in o: break
        time.sleep(.3)
    return o
def state(text=None):
    o = say(text); s = dict(re.findall(r"(\w+)=(\S+)", o[o.index("doing="):])) if "doing=" in o else {}; s["_"] = o[-900:]; return s
def at(s): return tuple(int(v) for v in s.get("at", "0,0").split(","))
def top(): return sh("dumpsys activity activities | grep -m1 topResumedActivity")
def wait(want, secs=12):
    end = time.time() + secs; s = state()
    while time.time() < end and not want(s): time.sleep(.7); s = state()
    return s
def record(name, secs, act):
    p = subprocess.Popen(["adb", "shell", f"screenrecord --time-limit {secs} /sdcard/{name}.mp4"]); time.sleep(1.2)
    try: act()
    finally: p.wait(timeout=secs + 30); adb("pull", f"/sdcard/{name}.mp4", str(OUT / f"{name}.mp4"))
def tilt(x, y, z=1.0): adb("emu", "sensor", "set", "acceleration", f"{x}:{y}:{z}")

def enable():
    sh(f"settings put secure enabled_accessibility_services {PKG}/carry.Hands; settings put secure accessibility_enabled 1")

print(adb("install", "-r", "-g", APK, t=300)); sh("svc power stayon true; input keyevent 82; wm dismiss-keyguard")
tilt(0, 9.7); sh("input keyevent HOME")
def load(): return float(sh("cat /proc/loadavg").split()[0])
def busiest(): return " | ".join(" ".join(l.split()[i] for i in (8, 11)) for l in sh("top -b -n 2 -d 2 -m 7").splitlines()[-7:] if len(l.split()) > 11)
def calm(below, secs):
    """A device that has just started is busy with itself for minutes. Nothing about time can be judged before that is over."""
    t = time.time()
    while load() > below and time.time() - t < secs: time.sleep(10)
    return f"load {load()} after {time.time() - t:.0f} s on {sh('nproc').strip()} cores: {busiest()}"
print("before Carry is on:", calm(3, 420)); time.sleep(3); sh("logcat -b all -c"); enable()
s = wait(lambda s: s.get("visible") == "true" and s.get("doing") == "SIT", 25); say("be yourself again"); shot("01-home")       # a phone may remember the last check
check("appears on the home screen and settles", s.get("visible") == "true" and s.get("doing") == "SIT", s["_"])
print(sh(f"run-as {PKG} sh -c 'grep -rh BODY no_backup | tail -5'"))
wins = sh("dumpsys window windows | grep -A12 'Window #.* Carry}'"); check("its drawing window never takes touches", "NOT_TOUCHABLE" in wins, wins)

for i, (name, start) in enumerate([("settings", "am start -a android.settings.SETTINGS"), ("clock", "am start -a android.intent.action.SHOW_ALARMS"), ("files", "am start -a android.intent.action.GET_CONTENT -t image/png")]):
    sh("input keyevent HOME"); time.sleep(1.5)
    record(f"open-{name}", 7, lambda: sh(start)); s = wait(lambda s: s.get("visible") == "true" and s.get("doing") == "SIT"); shot(f"02-{name}")
    check(f"is still there in {name}", s.get("visible") == "true", top() + " | " + s["_"])

sh("am force-stop com.android.settings; am start -a android.settings.SETTINGS"); time.sleep(3); s = wait(lambda s: s.get("doing") == "SIT")
for y in (300, 400, 500):      # a free spot beside the list is a fine choice too, so it is sent to a row
    if s.get("on", "0") != "0": break
    sh(f"am broadcast -a {PKG}.BODY -n {PKG}/carry.Shell --es go 200,{y}"); time.sleep(1); s = wait(lambda s: s.get("doing") == "SIT" and s.get("on", "0") != "0", 8)
a = at(s)
check("sits on something in Settings", s.get("on", "0") != "0", s["_"])
def scroll():
    for _ in range(3): sh("input swipe 540 1700 540 1350 700"); time.sleep(.5)
record("scroll", 10, scroll); s2 = wait(lambda s: s.get("doing") == "SIT"); shot("03-scrolled")
check("moves when the list under it scrolls", at(s2) != a and s2.get("visible") == "true", f"{a} -> {at(s2)} " + s2["_"])

# An ordinary tap must reach the app although Carry's window covers the whole screen.
sh("uiautomator dump /sdcard/u.xml"); x = sh("cat /sdcard/u.xml"); before = top()
rows = [tuple(map(int, m)) for m in re.findall(r'clickable="true"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x)]
row = next((r for r in rows if r[2] - r[0] > 700 and 500 < r[1] < 1900), None)
if row: sh(f"input tap {(row[0] + row[2]) // 2} {(row[1] + row[3]) // 2}"); time.sleep(2.5)
check("a tap goes through to the app", row is not None and top() != before, f"{row} {before} -> {top()}")
enable(); sh("input keyevent HOME"); s = wait(lambda s: s.get("doing") == "SIT", 20)

def fall(): tilt(8.5, 4.5); time.sleep(4); tilt(0, 9.7)
a = at(s); seen = []
def watch():
    tilt(8.5, 4.5)
    for _ in range(7): seen.append(state()); time.sleep(.1)
    tilt(0, 9.7)
record("tilt", 12, watch); did = {q.get("doing") for q in seen}
check("a strong tilt makes it lose its hold", bool(did & {"SLIP", "TUMBLE"}), f"{did} {a} -> {[at(q) for q in seen]} {seen[0]['_']}")
wait(lambda s: s.get("doing") == "SIT", 15)
s = state("Don't fall when I tilt my phone"); check("understands: don't fall when I tilt my phone", s.get("nature", "1") != "1" and "answer null" not in s["_"], s["_"])
seen = []; watch(); did = {q.get("doing") for q in seen}; check("and then holds on through the same tilt", None not in did and not did & {"SLIP", "TUMBLE"}, did)

# its touch window must stay put while nothing happens, or a finger finds nothing to hold
# Asking for the state starts a program on the device, which is not nothing: so ask, leave it alone for 8 s, ask again, and count what went away in between.
sh("input keyevent HOME"); print("with Carry on:", busiest(), "load", load(), "then", calm(3, 240)); say("play with me"); time.sleep(4); a = wait(lambda s: s.get("hand") == "true", 15); time.sleep(8); b = state()
t0, t1 = int(a.get("up", 0)) + 1500, int(b.get("up", 0)) - 700; went = [x for x in b.get("lost", "").split(",") if "@" in x and t0 < int(x.split("@")[1]) < t1]
check("can be taken hold of all the time while nothing happens", a.get("hand") == "true" and b.get("display") == "0" and t1 - t0 > 5000 and not went, f"{went} of {b.get('lost')} in {t0}..{t1}, change to look + read + hand-over in ms: {b.get('answers')} because of {b.get('by')} load {sh('cat /proc/loadavg').strip()} worst {b.get('worst')} hand {a.get('hand')} {b.get('hand')}")

k = int(re.search(r"(\d+)$", sh("wm density")).group(1)) / 160; throws = []       # touch= counts: fingers down on it, taken, cancelled, cut off by us, windows made
for i, ms in enumerate((160, 90, 300, 160, 120)):
    # 3 s for the home screen to settle: whether it can be taken hold of at once after Home is a question for a phone, not for a software-drawn screen
    sh("input keyevent HOME"); say("play with me"); time.sleep(3); s = wait(lambda s: s.get("hand") == "true" and s.get("ticking") == "false", 15); time.sleep(1); a = at(s); x, y = (int(v * k) for v in a); f = lambda: sh(f"input swipe {x} {y} {540 if x > 600 or x < 400 else 800} {y - 250 if y > 600 else y + 250} {ms}")
    if i: f(); time.sleep(1)
    else: record("throw", 9, f)
    e = wait(lambda s: s.get("doing") == "SIT"); throws.append((e.get("visible") == "true" and e.get("touch", "").split("/")[1:2] > s.get("touch", "").split("/")[1:2], ms, a, at(e), s.get("touch"), e.get("touch"), e.get("worst"), ",".join(x.split("@")[0] for x in e.get("lost", "").split(","))))
check("can be picked up and thrown, five times of five", all(t[0] for t in throws), throws)

before = state(); s = state("Move like a curious cat"); check("understands: move like a curious cat", s.get("nature") and s.get("nature") != before.get("nature"), s["_"])
record("cat", 12, lambda: sh("am start -a android.settings.SETTINGS")); kept = state()
pid = sh(f"pidof {PKG}"); sh(f"run-as {PKG} kill -9 {pid}"); time.sleep(3); enable(); s = wait(lambda s: "nature" in s, 20)
check("keeps its changes after its process dies", s.get("nature") and s.get("nature") == kept.get("nature") and sh(f"pidof {PKG}") != pid, s["_"])
s = state("undo that"); check("can go back", s.get("nature") and s.get("nature") != kept.get("nature"), s["_"])

sh("input keyevent HOME"); wait(lambda s: s.get("doing") == "SIT")
record("notification", 8, lambda: sh("cmd notification post -t Test tag 'A test note'")); check("a notification does not break it", state().get("visible") == "true", state()["_"])

print(sh("am start -a android.intent.action.MANAGE_PERMISSIONS")); time.sleep(4); t = top(); s = state(); shot("04-permissions")
if "permissioncontroller" in t.lower(): check("hides from permission screens", s.get("visible") == "false", t + s["_"])
else: check("hides from permission screens", False, "none appeared: " + t)

sh("am start -a android.settings.SETTINGS"); time.sleep(2); sh("settings put system accelerometer_rotation 0; settings put system user_rotation 1"); time.sleep(2); s = wait(lambda s: s.get("doing") == "SIT", 15); shot("05-landscape")
k = int(re.search(r"(\d+)$", sh("wm density")).group(1)) / 160; w, h = sorted(map(int, re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1])); check("stays on the screen when it turns", s.get("visible") == "true" and at(s)[1] < w / k and 1 == int(re.search(r"mCurrentRotation=ROTATION_(\d+)", sh("dumpsys window displays")).group(1)) // 90, s["_"]); sh("settings put system user_rotation 0"); time.sleep(2)
s = wait(lambda s: s.get("ticking") == "false", 15); check("stops drawing at rest", s.get("ticking") == "false", s["_"])
sh("svc power stayon false; input keyevent SLEEP"); time.sleep(3); s = state(); check("draws nothing with the screen off", s.get("ticking") == "false", s["_"]); sh("input keyevent WAKEUP")
sh("input keyevent WAKEUP; wm dismiss-keyguard; input keyevent HOME"); say("go away"); time.sleep(1.5); gone = state(); wins = sh("dumpsys window windows | grep -cE 'Window #.* Carry( hand)?}'")
say("come back"); s = wait(lambda s: s.get("display") == "0" and s.get("visible") == "true" and s.get("doing") == "SIT", 15)
check("goes away when told to, and comes back", gone.get("display") == "-1" and gone.get("ticking") == "false" and wins.strip() == "0" and s.get("visible") == "true" and s.get("display") == "0", f"{wins} windows while away; " + s["_"])
# A button appears right under Carry and is tapped 0 to 600 ms later, 20 times. Every tap must reach the button, once.
sh(f"logcat -b main -c; am start -n {PKG}/carry.Probe"); end = time.time() + 180; o = ""
while time.time() < end and "rounds=" not in o: time.sleep(3); o = sh("logcat -d -s CarryProbe:I")
m = re.search(r"rounds=(\d+) hits=(\d+) missed=(\S*)", o); check("every tap on a button that just appeared under it reaches the button, once", bool(m) and m[1] == "20" and m[2] == "20", o[-900:])
sh("input keyevent HOME")
# The screen goes dark with a finger on Carry: it must not stay "held", which would keep it over every later screen.
time.sleep(1); sh("wm dismiss-keyguard; svc power stayon true; input keyevent HOME"); say("play with me"); s = wait(lambda s: s.get("hand") == "true" and s.get("ticking") == "false", 20); x, y = (int(v * k) for v in at(s))
p = subprocess.Popen(["adb", "shell", f"input swipe {x} {y} {540 if x > 600 or x < 400 else 800} {y - 250 if y > 600 else y + 250} 5000"]); time.sleep(3); held = state(); sh("input keyevent SLEEP"); time.sleep(1.5); p.wait(timeout=30)
sh("input keyevent WAKEUP; wm dismiss-keyguard"); s = wait(lambda s: s.get("visible") == "true" and s.get("ticking") == "false", 20)
check("lets go when the screen goes dark in the hand", held.get("doing") == "HELD" and s.get("visible") == "true" and s.get("doing") == "SIT" and s.get("ticking") == "false", f"{held.get('doing')} {held.get('touch')} -> " + s["_"])
print(sh("am start -a android.intent.action.DIAL")); time.sleep(5); s = state(); shot("06-number-pad"); t = top()
check("hides from a number pad", "dialer" in t.lower() and s.get("visible") == "false", t + s["_"])
check("no crash", crashes == 0, f"{crashes} crashes")
(OUT / "log.txt").write_text(sh("logcat -d -b crash; logcat -d | tail -4000")); (OUT / "diary.txt").write_text(sh(f"run-as {PKG} sh -c 'grep -rhE \"BODY|NATURE\" no_backup'"))
bad = [n for n, ok in results if not ok]; print(f"\n{len(results) - len(bad)} of {len(results)} passed" + (": failed " + "; ".join(bad) if bad else "")); sys.exit(bool(bad))
