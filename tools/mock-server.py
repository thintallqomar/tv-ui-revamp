"""Stand-in for the TV's phone server, for looking at the phone page without a TV. Made-up data only.
Run:  python tools/mock-server.py   then open http://127.0.0.1:8799/?code=0000
"""
import json, os
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse, parse_qs

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PAGE = os.path.join(ROOT, "res", "raw", "frame.html")
FONT = os.path.join(ROOT, "assets", "jakarta.ttf")
STATE = {"minutes": 5, "birthday": "", "name": "Sam", "look": "auto"}
APPS = [["com.a", "SmartTube"], ["com.b", "Prime Video"], ["com.c", "Spotify"], ["com.d", "TV Bro"], ["com.e", "Netflix"], ["com.f", "Play Store"]]
COLORS = ["#e53935", "#1e88e5", "#1db954", "#ff7043", "#b71c1c", "#34a853"]

def svg_icon(i):
    return ('<svg xmlns="http://www.w3.org/2000/svg" width="128" height="128"><rect width="128" height="128" rx="28" fill="%s"/>'
            '<text x="64" y="84" font-size="56" text-anchor="middle" fill="#fff" font-family="sans-serif" font-weight="700">%s</text></svg>'
            % (COLORS[i % 6], APPS[i % 6][1][0])).encode()

def photo(i):
    hues = ["#3b4a6b", "#7a4b3a", "#2f5d50", "#6b5b95", "#a0522d", "#40607a"]
    return ('<svg xmlns="http://www.w3.org/2000/svg" width="360" height="360"><defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1">'
            '<stop offset="0" stop-color="%s"/><stop offset="1" stop-color="#111"/></linearGradient></defs><rect width="360" height="360" fill="url(#g)"/></svg>'
            % hues[i % 6]).encode()

SEQ = [1]  # the TV's "packages changed" counter
CODE = ["0000"]  # checked as on the TV; GET /mock/code?set=1111 changes it, as "New code" does there
OPEN = ("/", "/font.ttf", "/icon.png", "/manifest.webmanifest", "/sw.js", "/api/hello")
SW = os.path.join(ROOT, "res", "raw", "sw.js")

class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def out(self, body, ctype="application/json", code=200):
        if isinstance(body, (dict, list)): body = json.dumps(body).encode()
        self.send_response(code); self.send_header("Content-Type", ctype); self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body)
    def do_GET(self):
        u = urlparse(self.path); q = parse_qs(u.query); p = u.path
        if p == "/mock/code": CODE[0] = q["set"][0]; return self.out({"ok": True})
        if p == "/mock/install":  # as installing an app on the TV: a new app and a new package counter
            APPS.append(["com.z" + str(len(APPS)), q["name"][0]]); SEQ[0] += 1; return self.out({"ok": True})
        if p not in OPEN and q.get("code") != CODE: return self.out(b"Wrong code", "text/plain", 403)
        if p == "/": return self.out(open(PAGE, "rb").read(), "text/html; charset=utf-8")
        if p == "/font.ttf": return self.out(open(FONT, "rb").read(), "font/ttf")
        if p == "/api/hello": return self.out({"lounge": 1, "fp": "MOCKFP"})
        if p == "/sw.js": return self.out(open(SW, "rb").read().replace(b"__BUILD__", b"dev"), "text/javascript")
        if p == "/icon.png": return self.out(b'<svg xmlns="http://www.w3.org/2000/svg" width="180" height="180"><rect width="180" height="180" fill="#13203A"/><path d="M90 41 139 83v56h-30v-34H71v34H41V83z" fill="#F5B54A"/></svg>', "image/svg+xml")
        if p == "/manifest.webmanifest":  # as on the TV: with the right code the app starts with it
            return self.out({"name": "Lounge", "start_url": "/?code=" + CODE[0] if q.get("code") == CODE else "/"}, "application/manifest+json")
        if p == "/settings": return self.out(STATE)
        if p == "/list": return self.out(["%013d.jpg" % i for i in range(7)])
        if p == "/photo": return self.out(photo(int(q["name"][0][:13])), "image/svg+xml")
        if p == "/api/state": return self.out({"media": {"title": "Midnight City", "artist": "M83", "app": "Spotify", "playing": True}, "volume": {"level": 12, "max": 30, "muted": False}, "look": "auto", "remote": True, "home": True, "apps": SEQ[0]})
        if p == "/api/apps": return self.out(sorted(({"pkg": a[0], "name": a[1], "card": i < 4} for i, a in enumerate(APPS)), key=lambda a: a["name"].lower()))
        if p == "/api/icon": return self.out(svg_icon([a[0] for a in APPS].index(q["pkg"][0])), "image/svg+xml")
        if p == "/api/inputs": return self.out([{"id": 1, "name": "HDMI 1"}, {"id": 2, "name": "HDMI 2"}, {"id": 3, "name": "AV"}])
        self.out(b"Not found", "text/plain", 404)
    def do_POST(self):
        u = urlparse(self.path); q = parse_qs(u.query)
        if q.get("code") != CODE: return self.out(b"Wrong code", "text/plain", 403)
        if u.path == "/settings":
            for k in ("minutes", "birthday", "name", "look"):
                if k in q: STATE[k] = int(q[k][0]) if k == "minutes" else q[k][0]
            return self.out(STATE)
        self.out({"ok": True})

ThreadingHTTPServer(("127.0.0.1", 8799), H).serve_forever()
