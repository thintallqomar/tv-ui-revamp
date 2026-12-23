// Renders the phone remote at iPhone 15 size (393x852 @3x) in headless Chrome.
// Usage: node tools/phone-shots.mjs <chrome.exe> <outDir> <baseUrl> <remote,photos,settings> <prefix> [width] [height]
// Prints PAGE ERROR if the page throws. For Settings use the mock server: the real one shows
// the owner's name, birthday and code.
import { spawn } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';

const [chrome, outDir, base, tabsArg, prefix, W = 393, H = 852] = process.argv.slice(2);
const tabs = tabsArg.split(',');
mkdirSync(outDir, { recursive: true });
const port = 9335;
const profile = process.env.TEMP + '\\chrome-phoneshots-' + Date.now();
const proc = spawn(chrome, ['--headless=new', `--remote-debugging-port=${port}`, '--user-data-dir=' + profile, '--no-first-run', '--hide-scrollbars', 'about:blank'], { stdio: 'ignore' });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let ver;
for (let i = 0; i < 50; i++) { try { ver = await (await fetch(`http://127.0.0.1:${port}/json/version`)).json(); break; } catch { await sleep(200); } }
const ws = new WebSocket(ver.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r));
let id = 0; const pending = new Map();
ws.addEventListener('message', (e) => {
  const m = JSON.parse(e.data);
  if (m.method === 'Runtime.exceptionThrown') console.log('PAGE ERROR', JSON.stringify(m.params.exceptionDetails).slice(0, 300));
  if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); }
});
const send = (method, params = {}, sessionId) => new Promise((r) => { const i = ++id; pending.set(i, r); ws.send(JSON.stringify({ id: i, method, params, sessionId })); });
const { result: { targetId } } = await send('Target.createTarget', { url: 'about:blank' });
const { result: { sessionId } } = await send('Target.attachToTarget', { targetId, flatten: true });
const s = (m, p) => send(m, p, sessionId);
await s('Page.enable'); await s('Runtime.enable');
await s('Emulation.setDeviceMetricsOverride', { width: +W, height: +H, deviceScaleFactor: 3, mobile: true });
await s('Emulation.setUserAgentOverride', { userAgent: 'Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1' });
await s('Emulation.setTouchEmulationEnabled', { enabled: true, maxTouchPoints: 5 });
let n = 0;
for (const dark of [false, true]) {
  await s('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
  for (const tab of tabs) {
    const sep = base.includes('?') ? '&' : '?';
    await s('Page.navigate', { url: `${base}${sep}r=${++n}#${tab}` });
    await sleep(3500); // state, apps, icons and photos load
    const over = await s('Runtime.evaluate', { returnByValue: true, expression: 'document.documentElement.scrollHeight - innerHeight + ` px past the screen, pad ` + Math.round(document.getElementById("pad").offsetHeight)' });
    const r = await s('Page.captureScreenshot', { format: 'png' });
    const name = `${prefix}-${tab}-${dark ? 'dark' : 'light'}`;
    writeFileSync(`${outDir}/${name}.png`, Buffer.from(r.result.data, 'base64'));
    console.log('saved', name, over.result.result.value);
  }
}
proc.kill();
process.exit(0);
