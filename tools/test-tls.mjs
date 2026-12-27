// Checks the phone remote's HTTPS server on a real TV.
// Usage: node tools/test-tls.mjs <tv ip> [code]
// Without the code it still checks TLS, the certificate and that the code is required, using
// at most 2 wrong-code requests per run (10 lock this PC out for a minute).
import https from 'node:https';
import http from 'node:http';
import net from 'node:net';
import crypto from 'node:crypto';

const [ip, code] = process.argv.slice(2).filter((a) => !a.startsWith('--'));
if (!ip) { console.log('Usage: node tools/test-tls.mjs <tv ip> [code]'); process.exit(2); }
const H = `http://${ip}:8765`, S = `https://${ip}:8766`;
let fails = 0;
const result = (name, ok, detail = '') => { if (!ok) fails++; console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}  ${detail}`); };

function req(url, opts = {}) {
  const mod = url.startsWith('https') ? https : http;
  return new Promise((resolve) => {
    const r = mod.request(url, { method: opts.method || 'GET', headers: opts.headers || {}, ca: opts.ca, agent: false, timeout: 8000 }, (res) => {
      const chunks = [];
      res.on('data', (d) => chunks.push(d));
      res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, body: Buffer.concat(chunks), cert: res.socket.getPeerCertificate?.() }));
    });
    r.on('timeout', () => r.destroy(new Error('timeout')));
    r.on('error', (e) => resolve({ error: e }));
    r.end();
  });
}

const pem = (der) => '-----BEGIN CERTIFICATE-----\n' + der.toString('base64').match(/.{1,64}/g).join('\n') + '\n-----END CERTIFICATE-----\n';

const caRes = await req(`${H}/ca.crt`);
result('caDownload', caRes.status === 200 && caRes.headers['content-type'] === 'application/x-x509-ca-cert', `${caRes.status ?? caRes.error?.code} ${caRes.headers?.['content-type'] ?? ''}`);
if (caRes.status !== 200) { console.log(`${fails} FAILED`); process.exit(1); }
const ca = pem(caRes.body);
const caFp = crypto.createHash('sha256').update(caRes.body).digest('hex').toUpperCase();

const icon = await req(`${S}/icon.png`, { ca });
result('tlsServes', icon.status === 200 && icon.headers['content-type'] === 'image/png', `${icon.status ?? icon.error?.code}`);

const bare = await req(`${S}/icon.png`);
result('untrusted', ['SELF_SIGNED_CERT_IN_CHAIN', 'UNABLE_TO_VERIFY_LEAF_SIGNATURE', 'UNABLE_TO_GET_ISSUER_CERT_LOCALLY'].includes(bare.error?.code), bare.error?.code ?? `status ${bare.status}`);

const c = icon.cert || {};
const days = (Date.parse(c.valid_to) - Date.parse(c.valid_from)) / 86400000;
result('certFields', c.subjectaltname === `IP Address:${ip}` && days <= 398, `${c.subjectaltname} ${days} days`);

const noCode = await req(`${S}/api/state`, { ca }); // wrong-code request 1 of 2
// 429 means this PC is locked out after earlier runs: the code is still required.
result('codeRequired', noCode.status === 403 || noCode.status === 429, `${noCode.status ?? noCode.error?.code}`);

if (code) {
  const st = await req(`${S}/api/state?code=${code}`, { ca });
  result('hello', st.status === 200 && String(st.headers['content-type']).includes('json'), `${st.status}`);
  const wrong = String((Number(code) + 1) % 10000).padStart(4, '0');
  const w = await req(`${S}/api/state?code=${wrong}`, { ca }); // wrong-code request 2 of 2
  result('wrongCode', w.status === 403, `${w.status}`);
} else {
  console.log('SKIP  hello, wrongCode  (no code given)');
}

// ---- setup over HTTP, control over HTTPS only
const hello = await req(`${S}/api/hello`, { ca });
let hj = {};
try { hj = JSON.parse(hello.body); } catch { /* checked below */ }
result('helloNoCode', hello.status === 200 && Object.keys(hj).sort().join(',') === 'fp,lounge' && hj.lounge === 1, `${hello.status} ${hello.body}`);
result('caMatchesHello', hj.fp === caFp, `${hj.fp?.slice(0, 16)} vs ${caFp.slice(0, 16)}`);

const old = await req(`${H}/?code=0000`); // the setup page: routed before any code check
result('oldIcon', old.status === 200 && old.body.toString().includes('Install the Lounge certificate'), `${old.status}`);

const g = await req(`${H}/api/state?code=0000`);
const p = await req(`${H}/api/key?k=up&code=0000`, { method: 'POST' });
result('httpControlsGone', g.status === 404 && p.status === 404, `GET ${g.status}, POST ${p.status}`);

const good = await req(`${S}/api/hello`, { ca, headers: { Origin: 'https://192.168.100.99:8766' } });
result('corsAllowed', good.headers?.['access-control-allow-origin'] === 'https://192.168.100.99:8766', `${good.headers?.['access-control-allow-origin']}`);
const evil = await req(`${S}/api/hello`, { ca, headers: { Origin: 'https://evil.example' } });
result('corsForeign', evil.status === 200 && evil.headers['access-control-allow-origin'] === undefined, `${evil.headers?.['access-control-allow-origin']}`);

// A client that connects and says nothing must not hold up other phones.
const silent = net.connect(8766, ip);
await new Promise((r) => silent.on('connect', r));
const t0 = Date.now();
const during = await req(`${S}/icon.png`, { ca });
const ms = Date.now() - t0;
silent.destroy();
result('silentSocket', during.status === 200 && ms < 2000, `${ms} ms`);

// A client that trickles its handshake (one byte every 2 s) must still be cut off after about 5 s,
// or a dozen of them would take every connection slot.
const slow = net.connect(8766, ip);
await new Promise((r) => slow.on('connect', r));
const hello5 = Buffer.from([0x16, 0x03, 0x01, 0x02, 0x00, 0x01, 0x00, 0x01, 0xfc, 0x03, 0x03]);
let sent = 0;
const drip = setInterval(() => { if (sent < hello5.length && !slow.destroyed) slow.write(hello5.subarray(sent, ++sent)); }, 2000);
const s0 = Date.now();
const closedMs = await new Promise((r) => {
  const done = () => r(Date.now() - s0);
  slow.on('close', done); slow.on('error', done);
  setTimeout(() => r(-1), 15000);
});
clearInterval(drip); slow.destroy();
result('slowHandshake', closedMs > 0 && closedMs < 8000, closedMs < 0 ? 'still open after 15 s' : `${closedMs} ms`);

export { caFp };
console.log(fails ? `${fails} FAILED` : 'test-tls: all passed');
process.exit(fails ? 1 : 0);
