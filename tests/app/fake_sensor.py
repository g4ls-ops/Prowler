#!/usr/bin/env python3
"""A pretend sensor that follows docs/API.md, to try the app without a board: sudo python3 tests/app/fake_sensor.py [port]
Key: ABCD EFGH JKLM NPQR"""
import hashlib, hmac, json, math, random, sys, time
from http.server import BaseHTTPRequestHandler, HTTPServer

KEY = b"ABCDEFGHJKLMNPQR"
random.seed(7)
T0 = time.time()
S = dict(armed=False, arm_at=0.0, snooze=0.0, sens=5, sound=True, summary=True, cal=0.0, last=0, track=0.0)
BOOT = "%016x" % random.getrandbits(64)
EV = []


def fill():
    day = 86400
    t = T0 - 7 * day
    while t < T0 - 300:
        h = time.localtime(t).tm_hour
        busy = {6: .5, 7: .9, 8: .5, 12: .3, 17: .4, 18: .8, 19: 1, 20: 1, 21: .8, 22: .4}.get(h, .06)
        if random.random() < busy:
            EV.append([len(EV) + 1, int(t), random.randint(4, 240), random.randint(52, 100), int(9 <= h <= 16)])
        t += random.randint(500, 1500)
    del EV[:-200]


fill()


def level(t):
    """Quiet, with someone walking through every 40 seconds."""
    k = (t - T0) % 40
    return int(min(100, 8 + 5 * abs(math.sin(t * 3)) + (80 * math.sin((k - 24) / 14 * math.pi) if 24 < k < 38 else 0) + random.random() * 4))


def person(t):
    """activity, breaths, echo in thousandths, cm/s: a walk, a short run, then somebody who stays"""
    k = (t - T0) % 40
    if 24 < k < 31: return 3, 0, int(120 + 60 * math.sin(k * 1.3)), int(48 + 14 * math.sin(k * 2))
    if 31 <= k < 38: return 4, 0, int(160 + 50 * math.sin(k * 1.7)), int(91 + 5 * math.sin(k * 2))
    if 2 < k < 16: return 1, 14, 22, 0
    return 0, 0, 4, 0


def status():
    t = time.time()
    tr = [level(t - (39 - i) / 4) for i in range(40)]
    moving = max(tr[-12:]) >= 50
    cal = 0 < t - S["cal"] < 12
    act, breaths, echo, speed = (0, 0, 0, 0) if cal else person(t)
    return dict(id="A1B2", version="1.0.2", ip="10.0.2.2", ssid="Rumah", now=int(t), up=int(t - T0) + 90000, online=True, sensing=not cal, motion=moving and not cal,
                motion_s=int(max(0, (t - T0) % 40 - 26)) + 1 if moving else 0, armed=S["armed"], arm_in=max(0, int(S["arm_at"] - t)) if S["armed"] else 0,
                snooze=max(0, int(S["snooze"] - t)), calibrating=cal, cal_pct=int((t - S["cal"]) * 8) if cal else 100, cal_noisy=False, level=tr[-1], sensitivity=S["sens"],
                pps=48, rssi=-55, channel=6, buzzer=True, tracking=max(0, int(S["track"] - t)), sound=S["sound"], summary=S["summary"], telegram="on", bot="prowler_home_bot", seq=EV[-1][0] if EV else 0,
                ticks=int((t - T0) * 4) + 1000, trace=tr, activity=act, breaths=breaths, echo=echo, speed=speed)


def spectrum(since):
    """A channel with two dips; somebody walking makes one of them wander."""
    now = int((time.time() - T0) * 4) + 1000
    rows = []
    for k in range(max(since + 1, now - 11), now + 1):
        act, _, _, speed = person(T0 + (k - 1000) / 4)
        top = speed / 6.15 * 2  # half hertz
        v = level(T0 + (k - 1000) / 4) / 100
        dip = 17 + 9 * v * math.sin(k * .9)
        amp = [80 * (1.15 - .75 * math.exp(-((i - dip) / 5) ** 2) - .4 * math.exp(-((i - 41) / 4) ** 2) + .02 * random.random()) for i in range(53)]
        dev = [30 + 12 * random.random() + 260 * max(0, v - .12) * math.exp(-((i - 17) / 11) ** 2) for i in range(53)]
        fast = [6 * (9 * random.random() ** 3 + (26 * math.exp(-((i - top * .55) / (top * .45)) ** 2) if act > 1 else 0) + (14 if act == 1 and i == 0 else 0)) for i in range(32)]
        rows.append(dict(tick=k, fast="".join("%02x" % min(252, int(d)) for d in fast), amp="".join("%02x" % min(255, int(a)) for a in amp), dev="".join("%02x" % min(255, int(d)) for d in dev)))
    return dict(mhz=2437, rows=rows, debug=[0.021, 0.018, 0.031, 0.04, 0.05, 0.03, 0, 0.0004, 0.001, 0.003, 0.41, 88, 0, 41, 8, 0])


def sign(method, path, n, body):
    return hmac.new(KEY, f"{BOOT}\n{method}\n{path}\n{n}\n".encode() + body, hashlib.sha256).hexdigest()


class H(BaseHTTPRequestHandler):
    def out(self, code, obj, n=None):
        b = json.dumps(obj).encode()
        self.send_response(code)
        if n:
            self.send_header("X-Prowler-S", sign("answer", self.path, n, b))
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def ok(self, body=b""):
        n = self.headers.get("X-Prowler-N", "0")
        if not hmac.compare_digest(self.headers.get("X-Prowler-S", ""), sign(self.command, self.path, n, body)):
            self.out(401, {"error": "signature"})
            return None
        if int(n) <= S["last"]:
            self.out(409, {"error": "replay"})
            return None
        S["last"] = int(n)
        return n

    def do_GET(self):
        if self.path == "/api/hello":
            return self.out(200, dict(app="prowler", id="A1B2", version="1.0.2", boot=BOOT))
        n = self.ok()
        if not n:
            return
        if self.path == "/api/status":
            return self.out(200, status(), n)
        since = int(self.path.split("since=")[1])
        if self.path.startswith("/api/spectrum"):
            return self.out(200, spectrum(since), n)
        page = [e for e in EV if e[0] > since][:60]
        self.out(200, dict(events=page, more=len(page) == 60), n)

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        n = self.ok(body)
        if not n:
            return
        j = json.loads(body)
        c, t = j["cmd"], time.time()
        print("command", j, flush=True)
        if c == "arm": S.update(armed=True, arm_at=t + j["delay"])
        elif c == "disarm": S.update(armed=False)
        elif c == "snooze": S.update(snooze=t + j["seconds"])
        elif c == "calibrate": S.update(cal=t)
        elif c == "sensitivity": S.update(sens=j["value"])
        elif c in ("sound", "summary"): S[c] = bool(j["on"])
        elif c == "track": S.update(track=t + j["seconds"])
        elif c == "clear": EV.clear()
        self.out(200, status(), n)

    def log_message(self, *a):
        pass


HTTPServer(("0.0.0.0", int(sys.argv[1]) if len(sys.argv) > 1 else 80), H).serve_forever()
