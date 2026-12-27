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
result('codeRequired', noCode.status === 403, `${noCode.status ?? noCode.error?.code}`);

if (code) {
  const st = await req(`${S}/api/state?code=${code}`, { ca });
  result('hello', st.status === 200 && String(st.headers['content-type']).includes('json'), `${st.status}`);
  const wrong = String((Number(code) + 1) % 10000).padStart(4, '0');
  const w = await req(`${S}/api/state?code=${wrong}`, { ca }); // wrong-code request 2 of 2
  result('wrongCode', w.status === 403, `${w.status}`);
} else {
  console.log('SKIP  hello, wrongCode  (no code given)');
}

// A client that connects and says nothing must not hold up other phones.
const silent = net.connect(8766, ip);
await new Promise((r) => silent.on('connect', r));
const t0 = Date.now();
const during = await req(`${S}/icon.png`, { ca });
const ms = Date.now() - t0;
silent.destroy();
result('silentSocket', during.status === 200 && ms < 2000, `${ms} ms`);

export { caFp };
console.log(fails ? `${fails} FAILED` : 'test-tls: all passed');
process.exit(fails ? 1 : 0);
