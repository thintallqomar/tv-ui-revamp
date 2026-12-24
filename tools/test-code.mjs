// Checks that scanning alone gives no control, and what happens when the TV gets a new code.
// Needs tools/mock-server.py running.  Usage: node tools/test-code.mjs <chrome.exe>
import { spawn } from 'node:child_process';
const B = 'http://127.0.0.1:8799';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const proc = spawn(process.argv[2], ['--headless=new', '--remote-debugging-port=9336', '--user-data-dir=' + process.env.TEMP + '\\chrome-code-' + Date.now(), '--no-first-run', 'about:blank'], { stdio: 'ignore' });
let ver; for (let i = 0; i < 50 && !ver; i++) { try { ver = await (await fetch('http://127.0.0.1:9336/json/version')).json(); } catch { await sleep(200); } }
const ws = new WebSocket(ver.webSocketDebuggerUrl); await new Promise((r) => ws.addEventListener('open', r));
let id = 0, errors = 0; const pending = new Map();
ws.addEventListener('message', (e) => { const m = JSON.parse(e.data); if (m.method === 'Runtime.exceptionThrown') { errors++; console.log('PAGE ERROR', JSON.stringify(m.params).slice(0, 300)); } pending.get(m.id)?.(m); pending.delete(m.id); });
const send = (method, params = {}, sessionId) => new Promise((r) => { pending.set(++id, r); ws.send(JSON.stringify({ id, method, params, sessionId })); });
const { result: { targetId } } = await send('Target.createTarget', { url: 'about:blank' });
const { result: { sessionId } } = await send('Target.attachToTarget', { targetId, flatten: true });
await send('Page.enable', {}, sessionId); await send('Runtime.enable', {}, sessionId);
const js = async (x) => (await send('Runtime.evaluate', { expression: x, returnByValue: true, awaitPromise: true }, sessionId)).result.result.value;
const open = async (path) => { await send('Page.navigate', { url: 'about:blank' }, sessionId); await send('Page.navigate', { url: B + path }, sessionId); await sleep(1200); };
const view = () => js("document.querySelector('.view.on')?.id");
const type = async (c) => { await js(`(() => { const d = document.querySelector('.digits input'); d.value = '${c}'; d.dispatchEvent(new Event('input')); })()`); await sleep(1200); };
let bad = 0; const check = (name, ok) => { if (!ok) bad++; console.log((ok ? 'PASS  ' : 'FAIL  ') + name); };
const setCode = (c) => fetch(`${B}/mock/code?set=${c}`);

await setCode('0000');
await open('/'); check('a visitor who scans is asked for the code', await view() === 'v-gate');
check('no remote, photos or settings tabs before the code', await js("document.getElementById('tabs').hidden"));
check('a command without the code is refused', (await fetch(B + '/api/key?k=home', { method: 'POST' })).status === 403);
check('changing a setting without the code is refused', (await fetch(B + '/settings?look=dark', { method: 'POST' })).status === 403);
await type('1234'); check('a wrong code stays at the code screen', await view() === 'v-gate' && (await js("document.getElementById('gate-hint').textContent")).includes("isn't right"));
await type('0000'); check('the right code opens the remote', await view() === 'v-remote');
await open('/'); check('this phone is remembered, even when it scans again', await view() === 'v-remote');
await setCode('1111');
await open('/?code=0000'); check('after a new code, a connected phone is locked out', await view() === 'v-gate');
await type('1111'); check('typing the new code connects it again', await view() === 'v-remote');
await open('/?code=0000'); check('a Home Screen app that starts with the old code still opens connected', await view() === 'v-remote');
await setCode('0000');
await open('/'); check('locked out by a second new code', await view() === 'v-gate');
await type('0000'); check('a code that comes round again works', await view() === 'v-remote');
await open('/?code=0000'); check('and keeps working from the Home Screen', await view() === 'v-remote');
check('no page errors', errors === 0);
console.log(bad ? `${bad} failed` : 'all passed'); proc.kill(); process.exit(bad ? 1 : 0);