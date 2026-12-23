"""Builds a shareable demo of the phone remote: res/raw/frame.html with a pretend TV inside.

The demo talks to no TV. A small script in the page answers every request the remote makes,
so people can try the whole interface (Remote, Photos, Settings) in any browser.
Run:  python tools/demo.py   ->  build/remote-demo.html
"""
import base64
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
PAGE = ROOT / "res" / "raw" / "frame.html"
FONT = ROOT / "assets" / "jakarta.ttf"
OUT = ROOT / "build" / "remote-demo.html"

ICON = ("data:image/svg+xml," + "%3Csvg xmlns='http://www.w3.org/2000/svg' width='180' height='180'%3E"
        "%3Crect width='180' height='180' fill='%2313203A'/%3E"
        "%3Cpath d='M90 41 139 83v56h-30v-34H71v34H41V83z' fill='%23F5B54A'/%3E%3C/svg%3E")

MOCK = r"""
<script>
// Demo only: a pretend TV that answers the remote's requests inside the page.
(() => {
  let store;
  try { localStorage.setItem('_t', '1'); localStorage.removeItem('_t'); store = localStorage; }
  catch (_) {
    const m = {};
    store = { getItem: (k) => (k in m ? m[k] : null), setItem: (k, v) => { m[k] = String(v); }, removeItem: (k) => { delete m[k]; } };
    try { Object.defineProperty(window, 'localStorage', { value: store }); } catch (_) {}
  }
  if (!store.getItem('frameCode')) store.setItem('frameCode', '0000');

  const apps = [['a', 'SmartTube', '#e53935'], ['b', 'Prime Video', '#1e88e5'], ['c', 'Spotify', '#1db954'],
                ['d', 'TV Bro', '#ff7043'], ['e', 'Netflix', '#b71c1c'], ['f', 'Play Store', '#34a853']];
  const tile = (bg, letter) => 'data:image/svg+xml,' + encodeURIComponent(
    `<svg xmlns="http://www.w3.org/2000/svg" width="128" height="128"><rect width="128" height="128" rx="28" fill="${bg}"/>` +
    `<text x="64" y="84" font-size="56" text-anchor="middle" fill="#fff" font-family="sans-serif" font-weight="700">${letter}</text></svg>`);
  const hues = ['#3b4a6b', '#7a4b3a', '#2f5d50', '#6b5b95', '#a0522d', '#40607a'];
  const shot = (i) => 'data:image/svg+xml,' + encodeURIComponent(
    `<svg xmlns="http://www.w3.org/2000/svg" width="360" height="360"><defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1">` +
    `<stop offset="0" stop-color="${hues[i % 6]}"/><stop offset="1" stop-color="#111"/></linearGradient></defs>` +
    `<rect width="360" height="360" fill="url(#g)"/></svg>`);
  const photos = [0, 1, 2, 3, 4, 5].map((i) => ({ name: String(1700000000000 + i), src: shot(i) }));
  const settings = { minutes: 5, birthday: '', name: 'Sam', look: 'auto' };
  const tv = { playing: true, level: 12, muted: false };

  const json = (x) => new Response(JSON.stringify(x), { headers: { 'content-type': 'application/json' } });
  const ok = () => json({ ok: true });

  window.fetch = async (input, opts = {}) => {
    const u = new URL(String(input), location.href);
    const q = u.searchParams, p = u.pathname.replace(/^.*?(\/(api\/\w+|settings|list|photo|upload|delete))$/, '$1');
    const post = (opts.method || 'GET') === 'POST';
    await new Promise((r) => setTimeout(r, 40));
    switch (p) {
      case '/api/state':
        return json({ media: { title: 'Midnight City', artist: 'M83', app: 'Spotify', playing: tv.playing },
                      volume: { level: tv.level, max: 30, muted: tv.muted }, look: settings.look, remote: true, home: true });
      case '/api/apps': return json(apps.map((a, i) => ({ pkg: a[0], name: a[1], card: i < 4 })));
      case '/api/inputs': return json([{ id: 1, name: 'HDMI 1' }, { id: 2, name: 'HDMI 2' }, { id: 3, name: 'AV' }]);
      case '/api/media':
        if (q.get('a') === 'play' || q.get('a') === 'toggle' || q.get('a') === 'pause') tv.playing = !tv.playing;
        return ok();
      case '/api/volume': {
        const a = q.get('a');
        if (a === 'mute') tv.muted = !tv.muted;
        else if (a === 'up') { tv.level = Math.min(30, tv.level + 1); tv.muted = false; }
        else if (a === 'down') tv.level = Math.max(0, tv.level - 1);
        return ok();
      }
      case '/settings':
        if (post) for (const k of Object.keys(settings)) if (q.has(k)) settings[k] = k === 'minutes' ? +q.get(k) : q.get(k);
        return json(settings);
      case '/list': return json(photos.map((f) => f.name));
      case '/upload': {
        const blob = opts.body instanceof Blob ? opts.body : new Blob([opts.body], { type: 'image/jpeg' });
        photos.unshift({ name: String(Date.now()), src: URL.createObjectURL(blob) });
        return ok();
      }
      case '/delete': {
        const i = photos.findIndex((f) => f.name === q.get('name'));
        if (i >= 0) photos.splice(i, 1);
        return ok();
      }
      default: return ok(); // keys, pointer, tap, scroll, launch, type, input, off
    }
  };

  // Icons and photos are <img> addresses on the TV: point them at pictures made here.
  const desc = Object.getOwnPropertyDescriptor(HTMLImageElement.prototype, 'src');
  Object.defineProperty(HTMLImageElement.prototype, 'src', {
    get() { return desc.get.call(this); },
    set(v) {
      const s = String(v), m = s.match(/\/(api\/icon|photo)\?(.*)$/);
      if (m) {
        const q = new URLSearchParams(m[2]);
        if (m[1] === 'api/icon') { const a = apps.find((x) => x[0] === q.get('pkg')) || apps[0]; v = tile(a[2], a[1][0]); }
        else { const f = photos.find((x) => x.name === q.get('name')); v = f ? f.src : shot(0); }
      }
      desc.set.call(this, v);
    },
  });
})();
</script>
"""

BANNER = ('<p style="margin:0;padding:calc(env(safe-area-inset-top) + 6px) 16px 6px;text-align:center;'
          'font:600 13px/1.4 Lounge,system-ui,sans-serif;color:var(--faint,#888)">'
          'Demo. Not connected to a TV.</p>')

SEARCH = ('<meta name="claude:search" content="A demo of a phone remote for a smart TV home screen. '
          'Try the touch pad, volume, media keys, app row, photo uploads and settings; nothing is sent to a TV. '
          'Dark, photo-led iPhone app style, like a TV remote app.">')


def must_replace(text, old, new):
    if old not in text:
        sys.exit("demo.py: frame.html changed, cannot find: " + old[:60])
    return text.replace(old, new, 1)


def main():
    html = PAGE.read_text(encoding="utf-8")
    font = "data:font/ttf;base64," + base64.b64encode(FONT.read_bytes()).decode()
    html = must_replace(html, '<link rel="manifest" href="/manifest.webmanifest">\n', "")
    html = must_replace(html, '<link rel="preload" href="/font.ttf" as="font" type="font/ttf" crossorigin>\n', "")
    html = must_replace(html, "url(/font.ttf)", "url(" + font + ")")
    html = must_replace(html, '<img class="mark" src="/icon.png"', '<img class="mark" src="' + ICON + '"')
    html = must_replace(html, "<title>Lounge</title>", "<title>Lounge remote demo</title>\n" + SEARCH)
    # No address or manifest to carry in the demo.
    html = must_replace(html, "history.replaceState(null, '', '/' + q + location.hash);", "void q;")
    html = must_replace(html, "$('link[rel=manifest]').href = '/manifest.webmanifest' + q;", "")
    # The banner takes 31px at the top, so the one-screen Remote tab gives that much up.
    html = must_replace(html, "</head>", MOCK + "<style>.app { min-height: calc(100% - 31px); } "
                        "#v-remote.on { min-height: calc(100dvh - var(--top) - var(--bot) - 31px); }</style>\n</head>")
    html = must_replace(html, "<body>", "<body>\n" + BANNER)
    OUT.parent.mkdir(exist_ok=True)
    OUT.write_text(html, encoding="utf-8")
    print("Built", OUT, len(html) // 1024, "KB")


if __name__ == "__main__":
    main()
