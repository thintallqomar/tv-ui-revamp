// Checks how the remote looks for the TV after its address changes: which addresses it tries, in what
// order, and which answer it accepts. Needs tools/mock-server.py running.  Usage: node tools/test-scan.mjs <chrome.exe>
import { spawn } from 'node:child_process';
const B = 'http://127.0.0.1:8799';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const proc = spawn(process.argv[2], ['--headless=new', '--remote-debugging-port=9338', '--user-data-dir=' + process.env.TEMP + '\\chrome-scan-' + Date.now(), '--no-first-run', 'about:blank'], { stdio: 'ignore' });
let ver; for (let i = 0; i < 50 && !ver; i++) { try { ver = await (await fetch('http://127.0.0.1:9338/json/version')).json(); } catch { await sleep(200); } }
const ws = new WebSocket(ver.webSocketDebuggerUrl); await new Promise((r) => ws.addEventListener('open', r));
let id = 0, errors = 0; const pending = new Map();
ws.addEventListener('message', (e) => { const m = JSON.parse(e.data); if (m.method === 'Runtime.exceptionThrown') { errors++; console.log('PAGE ERROR', JSON.stringify(m.params).slice(0, 300)); } pending.get(m.id)?.(m); pending.delete(m.id); });
const send = (method, params = {}, sessionId) => new Promise((r) => { pending.set(++id, r); ws.send(JSON.stringify({ id, method, params, sessionId })); });
const { result: { targetId } } = await send('Target.createTarget', { url: 'about:blank' });
const { result: { sessionId } } = await send('Target.attachToTarget', { targetId, flatten: true });
await send('Page.enable', {}, sessionId); await send('Runtime.enable', {}, sessionId);
const js = async (x) => (await send('Runtime.evaluate', { expression: x, returnByValue: true, awaitPromise: true }, sessionId)).result.result?.value;
const until = async (x, ms) => { const end = Date.now() + ms; while (Date.now() < end) { if (await js(x)) return true; await sleep(150); } return false; };
let bad = 0; const check = (name, ok, detail = '') => { if (!ok) bad++; console.log((ok ? 'PASS  ' : 'FAIL  ') + name + (detail ? '  ' + detail : '')); };

await fetch(`${B}/mock/code?set=0000`);
await send('Page.navigate', { url: B + '/?code=0000' }, sessionId); await sleep(1500);

const list = await js("window.LoungeScan ? LoungeScan.candidates('192.168.100.34') : null");
check('candidates: 253 neighbours', Array.isArray(list) && list.length === 253, String(list?.length));
check('candidates: nearest first', list?.[0] === '192.168.100.33' && list?.[1] === '192.168.100.35', `${list?.[0]}, ${list?.[1]}`);
check('candidates: not itself, .0 or .255', !!list && !list.includes('192.168.100.34') && !list.includes('192.168.100.0') && !list.includes('192.168.100.255'));
check('candidates: none for a name', JSON.stringify(await js("window.LoungeScan ? LoungeScan.candidates('localhost') : null")) === '[]');
check('accept: same TV', await js("window.LoungeScan?.accept({ lounge: 1, fp: 'AB' }, 'AB')") === true);
check('accept: other TV refused', await js("window.LoungeScan?.accept({ lounge: 1, fp: 'AC' }, 'AB')") === false);
check('accept: refused before the TV is known', await js("window.LoungeScan?.accept({ lounge: 1, fp: 'AB' }, null)") === false);
check('accept: not a Lounge answer refused', await js("window.LoungeScan?.accept({}, 'AB')") === false);
check('fpStored: remembers this TV', await until("localStorage.getItem('loungeFp') === 'MOCKFP'", 4000), String(await js("localStorage.getItem('loungeFp')")));

// After the TV makes a new certificate (data cleared) and the phone trusts it again, the remote
// must learn the new fingerprint, or it can never find the TV at a new address.
await js("localStorage.setItem('loungeFp', 'OLDFP')");
await send('Page.reload', {}, sessionId); await sleep(1500);
check('fpRefresh: learns a changed fingerprint', await until("localStorage.getItem('loungeFp') === 'MOCKFP'", 4000), String(await js("localStorage.getItem('loungeFp')")));

// A photo upload to the TV at another address is cross-origin. It must be a simple request
// (no preflight, which the TV doesn't answer), so its content type must be CORS-safelisted.
const upType = await js(`(async () => {
  let seen;
  const real = window.fetch;
  window.fetch = (u, init) => { if (String(u).includes('/upload')) seen = String(new Request(u, init).headers.get('content-type')); return real(u, init); };
  const c = document.createElement('canvas'); c.width = c.height = 8;
  const blob = await new Promise((r) => c.toBlob(r, 'image/png'));
  const dt = new DataTransfer(); dt.items.add(new File([blob], 'a.png', { type: 'image/png' }));
  const pick = document.getElementById('pick'); pick.files = dt.files; pick.dispatchEvent(new Event('change'));
  for (let i = 0; i < 40 && seen === undefined; i++) await new Promise((r) => setTimeout(r, 100));
  window.fetch = real;
  return seen === undefined ? 'no upload' : seen;
})()`);
// 'null' = no content type at all. Otherwise only the three CORS-safelisted types avoid a preflight.
const simple = upType === 'null' || ['text/plain', 'application/x-www-form-urlencoded', 'multipart/form-data'].includes(String(upType).split(';')[0]);
check('uploadNoPreflight: upload is a simple request', simple, String(upType));

// The phone's own look: Light and Dark stick on this phone across reloads; Automatic follows the phone.
const bg = "getComputedStyle(document.body).backgroundColor";
const LIGHT = 'rgb(243, 243, 245)', DARK = 'rgb(11, 12, 14)';
await send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'dark' }] }, sessionId);
await js("document.querySelector('#phone-look [data-phone-look=light]')?.click()");
check('phoneLook: Light turns the page light', await until(`${bg} === '${LIGHT}'`, 1500), String(await js(bg)));
await send('Page.reload', {}, sessionId); await sleep(1500);
check('phoneLook: Light is kept after a reload', await js(bg) === LIGHT, String(await js(bg)));
check('phoneLook: Light button shows as chosen', await js("document.querySelector('#phone-look [data-phone-look=light]')?.getAttribute('aria-pressed')") === 'true');
await js("document.querySelector('#phone-look [data-phone-look=dark]')?.click()");
await send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] }, sessionId);
check('phoneLook: Dark wins over a light phone', await until(`${bg} === '${DARK}'`, 1500), String(await js(bg)));
await js("document.querySelector('#phone-look [data-phone-look=auto]')?.click()");
check('phoneLook: Automatic follows the phone (light)', await until(`${bg} === '${LIGHT}'`, 1500), String(await js(bg)));
await send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'dark' }] }, sessionId);
check('phoneLook: Automatic follows the phone (dark)', await until(`${bg} === '${DARK}'`, 1500), String(await js(bg)));
check('phoneLook: theme colour matches', await js("document.querySelector('meta[name=theme-color]')?.content") === '#0b0c0e');

// Installing an app on the TV shows it on the phone by itself, in its alphabetical place.
const names = "[...document.querySelectorAll('#apps .app-btn span')].map((s) => s.textContent)";
const before = await js(names);
const fresh = 'Apple TV ' + Date.now(); // new each run: the mock keeps apps from earlier runs
await fetch(`${B}/mock/install?name=${encodeURIComponent(fresh)}`);
check('appsRefresh: a new app appears by itself', await until(`${names}.includes('${fresh}')`, 8000), JSON.stringify(await js(names)));
const after = await js(names);
check('appsRefresh: in alphabetical order', JSON.stringify(after) === JSON.stringify([...after].sort((a, b) => a.localeCompare(b, undefined, { sensitivity: 'base' }))), JSON.stringify(after));
check('appsRefresh: none dropped', after.length === before.length + 1, `${before.length} then ${after.length}`);
check('noPageErrors', errors === 0);
console.log(bad ? `${bad} failed` : 'all passed'); proc.kill(); process.exit(bad ? 1 : 0);
