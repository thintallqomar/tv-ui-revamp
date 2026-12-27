// Checks that the remote opens from the phone's own copy with the TV off, says so, and comes back by itself.
// Needs tools/mock-server.py running.  Usage: node tools/test-offline.mjs <chrome.exe>
import { spawn } from 'node:child_process';
const B = 'http://127.0.0.1:8799'; // localhost counts as a secure context, so the service worker runs
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const proc = spawn(process.argv[2], ['--headless=new', '--remote-debugging-port=9337', '--user-data-dir=' + process.env.TEMP + '\\chrome-offline-' + Date.now(), '--no-first-run', 'about:blank'], { stdio: 'ignore' });
let ver; for (let i = 0; i < 50 && !ver; i++) { try { ver = await (await fetch('http://127.0.0.1:9337/json/version')).json(); } catch { await sleep(200); } }
const ws = new WebSocket(ver.webSocketDebuggerUrl); await new Promise((r) => ws.addEventListener('open', r));
let id = 0, errors = 0; const pending = new Map();
ws.addEventListener('message', (e) => { const m = JSON.parse(e.data); if (m.method === 'Runtime.exceptionThrown') { errors++; console.log('PAGE ERROR', JSON.stringify(m.params).slice(0, 300)); } pending.get(m.id)?.(m); pending.delete(m.id); });
const send = (method, params = {}, sessionId) => new Promise((r) => { pending.set(++id, r); ws.send(JSON.stringify({ id, method, params, sessionId })); });
const { result: { targetId } } = await send('Target.createTarget', { url: 'about:blank' });
const { result: { sessionId } } = await send('Target.attachToTarget', { targetId, flatten: true });
await send('Page.enable', {}, sessionId); await send('Runtime.enable', {}, sessionId); await send('Network.enable', {}, sessionId);
const js = async (x) => (await send('Runtime.evaluate', { expression: x, returnByValue: true, awaitPromise: true }, sessionId)).result.result?.value;
const until = async (x, ms) => { const end = Date.now() + ms; while (Date.now() < end) { if (await js(x)) return true; await sleep(150); } return false; };
const net = (offline) => send('Network.emulateNetworkConditions', { offline, latency: 0, downloadThroughput: -1, uploadThroughput: -1 }, sessionId);
let bad = 0; const check = (name, ok) => { if (!ok) bad++; console.log((ok ? 'PASS  ' : 'FAIL  ') + name); };

await fetch(`${B}/mock/code?set=0000`);
await send('Page.navigate', { url: B + '/?code=0000' }, sessionId); await sleep(1500);
// The first visit installs the worker; a reload puts the page under its control.
// (ready never settles while no worker is registered, so it races a timeout.)
await js("navigator.serviceWorker ? Promise.race([navigator.serviceWorker.ready.then(() => true), new Promise((r) => setTimeout(() => r(false), 4000))]) : false");
if (!(await js('!!navigator.serviceWorker?.controller'))) { await send('Page.reload', {}, sessionId); await sleep(1500); }
const controlled = await js('!!navigator.serviceWorker?.controller');
// The page points its manifest at ?code=… so a Home Screen app starts with the code. The phone's
// copy must not swap that for the copy fetched without a code.
const start = await js("fetch('/manifest.webmanifest?code=0000').then((r) => r.json()).then((j) => j.start_url)");
check('manifestKeepsCode: start_url carries the code under the worker', controlled && start === '/?code=0000');

await net(true);
await send('Page.reload', {}, sessionId);
check('offlineOpen: the remote opens with the TV unreachable', controlled && await until("!!document.querySelector('#where')", 1500));
check('banner: says the TV is off or asleep', await until(
  "(() => { const b = document.getElementById('offline'); return !!b && !b.hidden && b.offsetParent !== null && b.textContent.includes('TV is off or asleep') && document.body.classList.contains('offline'); })()", 4000));
await js("document.querySelector('#v-remote [data-key]').click()");
check("tapNotSent: a tap says it wasn't sent", await until("document.getElementById('toast').textContent.includes(\"That tap wasn't sent.\")", 1500));
await net(false);
check('reconnects: by itself when the TV answers again', await until(
  "(() => { const b = document.getElementById('offline'); return !!b && b.hidden && !document.body.classList.contains('offline'); })()", 4000));
check('noPageErrors', errors === 0);
console.log(bad ? `${bad} failed` : 'all passed'); proc.kill(); process.exit(bad ? 1 : 0);
