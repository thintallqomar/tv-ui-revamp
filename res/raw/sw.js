// Keeps the remote on the phone so it opens at once, even with the TV off.
// Only the page itself is kept; every command, photo and setting goes to the TV.
// __BUILD__ is the app version: a new Lounge build gives a new cache, picked up on the next open.
const CACHE = 'lounge-__BUILD__';
// Not the manifest: the TV writes the code into it, and a kept copy would lose that.
const SHELL = ['/', '/icon.png', '/font.ttf'];

self.addEventListener('install', (e) => {
  e.waitUntil(caches.open(CACHE).then((c) => c.addAll(SHELL)));
  self.skipWaiting();
});

self.addEventListener('activate', (e) => {
  e.waitUntil(caches.keys()
    .then((keys) => Promise.all(keys.filter((k) => k.startsWith('lounge-') && k !== CACHE).map((k) => caches.delete(k))))
    .then(() => self.clients.claim()));
});

self.addEventListener('fetch', (e) => {
  const u = new URL(e.request.url);
  if (e.request.method !== 'GET' || u.origin !== location.origin || !SHELL.includes(u.pathname)) return;
  // The TV first, so a new Lounge build shows on the first open; the kept copy only when the TV
  // doesn't answer within FALLBACK_MS (off, asleep or out of reach).
  e.respondWith(fresh(e.request).catch(() =>
    caches.match(e.request, { ignoreSearch: true }).then((hit) => hit || fetch(e.request))));
});

const FALLBACK_MS = 2000;
function fresh(req) {
  const ctl = new AbortController();
  const t = setTimeout(() => ctl.abort(), FALLBACK_MS);
  return fetch(req, { signal: ctl.signal, cache: 'no-store' }).then((r) => {
    clearTimeout(t);
    if (!r.ok) throw new Error('status ' + r.status);
    const keep = r.clone();
    caches.open(CACHE).then((c) => c.put(new URL(req.url).pathname, keep)).catch(() => {});
    return r;
  });
}
