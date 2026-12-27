#!/usr/bin/env python3
"""Uses the app in an emulator like a person would, against fake_sensor.py on the host, and takes pictures."""
import os, re, subprocess, sys, time
import xml.etree.ElementTree as ET

OUT = sys.argv[1]
t0 = time.time()
os.makedirs(OUT, exist_ok=True)


def adb(*a, raw=False):
    r = subprocess.run(["adb", *a], capture_output=True, timeout=90)
    return r.stdout if raw else r.stdout.decode(errors="replace")


def nodes():
    for _ in range(3):
        adb("shell", "rm -f /sdcard/u.xml; uiautomator dump /sdcard/u.xml")
        x = adb("shell", "cat /sdcard/u.xml")
        try:
            return [n for n in ET.fromstring(x[x.index("<?xml"):]).iter("node")]
        except (ValueError, ET.ParseError):
            time.sleep(1)
    return []


def find(text, wait=45):
    end = time.time() + wait
    while time.time() < end:
        found = nodes()
        for n in found:
            if n.get("text") == "Wait":  # "... isn't responding"
                x0, y0, x1, y1 = map(int, re.findall(r"\d+", n.get("bounds")))
                adb("shell", "input", "tap", str((x0 + x1) // 2), str((y0 + y1) // 2))
        for n in found:
            if text.lower() in ((n.get("text") or "").lower(), (n.get("content-desc") or "").lower()):
                x0, y0, x1, y1 = map(int, re.findall(r"\d+", n.get("bounds")))
                return (x0 + x1) // 2, (y0 + y1) // 2
    open(f"{OUT}/9-stuck.png", "wb").write(adb("exec-out", "screencap", "-p", raw=True))
    print("LOG:", adb("logcat", "-d", "-b", "crash")[-3000:], *[l for l in adb("logcat", "-d", "-b", "events").splitlines() if "prowler" in l and ("am_" in l or "wm_" in l)][-25:], sep="\n")
    sys.exit(f"NOT FOUND: {text}\nON SCREEN: {[n.get('text') for n in nodes() if n.get('text')]}")


def tap(text):
    x, y = find(text)
    adb("shell", "input", "tap", str(x), str(y))
    print("tapped", text, flush=True)


def hide_keyboard():
    """Only when it is up: otherwise the key means Back and leaves the app."""
    if "mInputShown=true" in adb("shell", "dumpsys input_method"):
        adb("shell", "input keyevent 111")
        time.sleep(1)


def type_in(text):
    """Letter by letter, and again if the slow emulator lost some."""
    for _ in range(3):
        for part in re.findall(".{1,4}", text):
            adb("shell", "input", "text", part)
            time.sleep(0.4)
        time.sleep(1)
        if text in [n.get("text") for n in nodes()]:
            break
        adb("shell", "input keyevent 123")
        for _ in range(len(text) + 4):
            adb("shell", "input keyevent 67")
    hide_keyboard()


def scroll_to(text):
    for _ in range(12):
        for n in nodes():
            if n.get("text") == text:
                y0, y1 = [int(v) for v in re.findall(r"\d+", n.get("bounds"))][1::2]
                if y1 - y0 > 20 and y1 < 2300:
                    return
        adb("shell", "input swipe 1040 1900 1040 1300 500")
        time.sleep(1)
    sys.exit(f"NOT FOUND BY SCROLLING: {text}")


def shot(name):
    global t0
    time.sleep(1.2)
    open(f"{OUT}/{name}.png", "wb").write(adb("exec-out", "screencap", "-p", raw=True))
    print("shot", name, int(time.time() - t0), "s", flush=True)


# uiautomator waits for a still screen, and the eye never stops: the app holds it still when animations are off
for k in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
    adb("shell", f"settings put global {k} 0")
adb("shell", "settings put global hide_error_dialogs 1")  # the launcher is slow on GitHub's machines
time.sleep(20)
adb("shell", "am start -W -n com.g4ls.prowler/.MainActivity")
find("Pair the sensor", 120)
tap("Type an address")
tap("192.168.1.20")
type_in("10.0.2.2")
tap("ABCD-EFGH-JKLM-NPQR")
type_in("RQPNMLKJHGFEDCBA")
for _ in range(4):  # the emulator's network may still be waking up
    tap("Pair")
    time.sleep(6)
    if not [n for n in nodes() if "does not answer" in (n.get("text") or "") or "not on Wi-Fi" in (n.get("text") or "")]:
        break
find("The key does not match this sensor")
if adb("exec-out", "screencap", "-p", raw=True):
    sys.exit("THE KEY SCREEN CAN BE PHOTOGRAPHED")
tap("RQPNMLKJHGFEDCBA")
adb("shell", "input keyevent 123")
for _ in range(16):
    adb("shell", "input keyevent 67")
type_in("abcd-efgh-jklm-npqr")
tap("Pair")
find("Turn guard on")
time.sleep(9)
shot("2-home")
tap("Open")
find("Seen well")
find("Someone is still", 60)
shot("2-space-still")
scroll_to("Sitting")
tap("Sitting")
find("Someone is still", 60)
shot("2-space-sitting")
tap("Lying")
find("Walking", 60)
time.sleep(3) # long enough for the figure to appear and the first bars of the speed chart
shot("2-space")
find("Moving fast", 60)
shot("2-space-fast") # amber, with streaks
scroll_to("The last half minute, now on the right. Higher is faster, brighter is stronger.")
shot("2-space-speed")
scroll_to("Find the best spot")
tap("Find the best spot")
find("The sensor is already in one of the best spots")
x, y = find("Find the best spot")
# Drag the sensor on the plan to the router's side, then ask again
bx = next(n for n in nodes() if (n.get("content-desc") or "").startswith("Floor plan"))
x0, y0, x1, y1 = map(int, re.findall(r"\d+", bx.get("bounds")))
k = (x1 - x0) / 8
px = lambda mx, my: (str(int(x0 + (mx + 2) * k)), str(int(y1 - (my + 2) * k)))
adb("shell", "input", "swipe", *px(3.6, 4.6), *px(1.6, 1.0), "900")
find("Too close to the router. Keep 3 to 8 metres between them.")
tap("Find the best spot")
find("Put the sensor there")
shot("2-space-spot")
tap("Put the sensor there")
scroll_to("Newest in front. Height is strength, bright means changing.")
time.sleep(4)
shot("2-space-waves")
tap("Back")
tap("Now")
find("Turn guard off")
find("Movement", 60)
shot("3-motion")
tap("Turn guard off")
find("Turn guard on")
tap("History")
find("Hour by hour")
shot("4-history")
tap("Sensor")
find("Sensitivity")
tap("Signal beeps")
find("Faster means closer to the router")
shot("5-sensor")
tap("Calibrate")
find("Learn the empty room")
shot("6-calibrate")
tap("Start")
tap("Settings")
find("Card transparency")
scroll_to("Debug log")
tap("Debug log")
tap("Start guided test")
find("Walk normally", 60)
shot("7-log")
tap("Stop")
find("Log ready")
shot("7-log-ready")
adb("root") # the test images allow it
time.sleep(5)
adb("wait-for-device")
logs = "/data/data/com.g4ls.prowler/cache/logs/"
name = adb("shell", "ls", logs).strip()
print("LOG", name)
text = adb("shell", "cat", logs + name)
print("\n".join(l[:150] for l in text.splitlines()[:14]))
print("LOG lines", len(text.splitlines()))
tap("Back")
tap("Indonesia")
find("Tampilan")
shot("7-settings")
tap("Beranda")
find("Aksi cepat")
shot("8-home-id")
crash = adb("logcat", "-d", "-b", "crash")
print("CRASHES:", crash.strip() or "none")
sys.exit(1 if "com.g4ls.prowler" in crash else 0)
