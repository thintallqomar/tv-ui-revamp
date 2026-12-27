# Phone Remote over HTTPS Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Serve the Lounge phone remote over HTTPS with a certificate the TV issues itself. The iPhone home-screen app then opens instantly with no warning, works with the TV off and shows the connection state, and finds the TV again after an address change.

**Architecture:** A pure-Java certificate builder (`HomeCert`) and key store (`HomeKeys`) run and are tested on the desktop JDK. A thin Android wrapper (`HomeTls`) turns accepted sockets into TLS sockets with a certificate for the address the phone dialled. `PhotoServer` listens on 8765 (HTTP, setup only) and 8766 (HTTPS, everything). The remote page gets a service worker, an offline banner and an address scan.

**Tech Stack:** Java 11 (Android 12 TV, minSdk 26), `java.security` and `javax.net.ssl` only, no new libraries. Build with `build.ps1` and install with `install.ps1` (no Gradle). The remote page is vanilla JS in `res/raw/frame.html`. Tests: the desktop JDK 17 from `build.ps1`'s `$jdk`, node, headless Chrome via CDP (the pattern of `tools/test-code.mjs`) and openssl.

**Spec:** `docs/superpowers/specs/2026-12-27-remote-https-design.md`. Read its "Spike result" section first.

## Before you start

The `tv-home` working tree holds uncommitted work from earlier today (AndroidManifest, HomeActivity, KeyService, TvActivity, TvInputs, PhotoServer, Remote). Committing a task "by path" would sweep those changes in. Ask the owner to commit or approve that work before Task 1's commit.

## Global Constraints

- Never force-stop the app or run `cmd package compile -f` by hand: it disables the Home handler. Install only with `powershell -NoProfile -ExecutionPolicy Bypass -File install.ps1 -Tv 192.168.100.34`.
- Build with `powershell -NoProfile -ExecutionPolicy Bypass -File build.ps1 -VersionCode N -VersionName X` from bash. Each build needs a higher versionCode. The last one used was 97 (v4.77).
- Keep assets at the top level of `assets/`, because `aapt2` on Windows writes subfolders with a backslash. Raw resources go in `res/raw/`.
- No PKCS12 files: Android 12 can't read modern ones. Build key stores in memory: `KeyStore.getInstance(KeyStore.getDefaultType())`, `load(null, null)`, `setKeyEntry`.
- CA: P-256, valid 10 years, subject `CN=Lounge Home CA, O=Lounge`, `basicConstraints=critical,CA:TRUE`, `keyUsage=critical,keyCertSign,cRLSign`, SKI.
- Server certificate: P-256, subject `CN=<ip>`, IP SAN, `extendedKeyUsage=serverAuth`, `keyUsage=critical,digitalSignature`, `basicConstraints=critical,CA:FALSE`, SKI and AKI, valid 365 days. Re-issue it when the address differs or fewer than 30 days remain.
- The signing key never leaves the TV. No route serves key material. `/ca.crt` serves the public CA certificate only.
- The pairing code (`checkCode`) stays required for every control and photo route. The local-address-only check stays on both ports.
- Fingerprint: `fp` = uppercase hex SHA-256 of the CA's DER (64 chars). The short form is its first 16 chars in groups of 4, e.g. `A7C3 F584 CA5C 3F09`. The TV and the setup page show the short form.
- Copy (exact): banner `TV is off or asleep`, sub-line `Reconnecting by itself…`; while scanning `Looking for your TV…`; a tap while offline toasts `TV is off or asleep. That tap wasn't sent.`; after a scan `Found your TV at a new address`.
- Never show the stock TV UI. This work doesn't touch the boot, standby or input code.

## Review Focus

1. **A phone connects during boot, before the user unlocks.** The connection must close cleanly with no crash and no keys written. Pinned in Task 2, step 7.
2. **The key files are missing or corrupt** (data cleared). The TV makes a new CA, shows the new fingerprint, and phones see the remote as untrusted until they reinstall it. It must not crash or loop. Pinned in Task 1, `corruptCa`.
3. **A slow or silent client on 8766** (the scan opens many connections). The handshake must not block other phones. Pinned in Task 2, `silentSocket`.
4. **The old http home-screen icon is opened.** It must show the setup page, not a broken remote. Pinned in Task 3, `oldIcon`.
5. **A foreign web origin calls the API.** It gets no CORS header; only `https://<private IPv4>:8766` origins do. Pinned in Task 3, `corsForeign`.

---

### Task 1: Certificates and key store (pure Java, desktop-tested)

**Files:**
- Create: `src/tv/lounge/home/HomeCert.java`. No `android.*` imports.
- Create: `src/tv/lounge/home/HomeKeys.java`. No `android.*` imports.
- Create test: `tools/CertTest.java`, plus runner `tools/test-cert.ps1`.

**Interfaces:**
- Produces, in `HomeCert` (all `static`, `throws GeneralSecurityException`):
  - `KeyPair newKeyPair()` (EC secp256r1)
  - `X509Certificate ca(KeyPair caKeys, long nowMs)`
  - `X509Certificate server(PrivateKey caKey, X509Certificate ca, PublicKey serverKey, String ipv4, long nowMs)`
  - `String fingerprint(X509Certificate c)` (64 uppercase hex chars) and `String shortFingerprint(X509Certificate c)`
- Produces, in `HomeKeys`:
  - `HomeKeys(File dir)`
  - `synchronized SSLContext contextFor(String ipv4, long nowMs) throws IOException, GeneralSecurityException`
  - `synchronized X509Certificate ca() throws IOException, GeneralSecurityException` (loads, or creates, the CA)
- Files in `dir`: `ca.key` and `srv.key` (PKCS8 DER), `ca.crt` and `srv.crt` (DER). Write each to `*.tmp`, then rename. If `ca.key` or `ca.crt` is missing or unreadable, make a new CA and delete `srv.*`. Each server issue uses a new server key pair. Cache the `SSLContext` per IP until it is re-issued; the chain is `[server, ca]`.

- [ ] **Step 1: Write `tools/CertTest.java`.** It's a `main(String[] args)` (`args[0]` = an empty temp dir) that runs every check below, prints `PASS <name>` or `FAIL <name>: <why>`, exits 1 on any failure, and finally writes `ca.pem` and `srv.pem` (server for `192.168.100.34`) into `args[0]`.
  - `caFields`: `getBasicConstraints() == Integer.MAX_VALUE`; `getKeyUsage()[5] && getKeyUsage()[6]`; critical OIDs contain `2.5.29.19` and `2.5.29.15`; validity is 3650 days ± 2; `verify(ca.getPublicKey())` passes; subject equals `new X500Principal("CN=Lounge Home CA, O=Lounge")`.
  - `serverFields` for `"192.168.100.34"`: SANs contain `[7, "192.168.100.34"]`; EKU contains `1.3.6.1.5.5.7.3.1`; `getBasicConstraints() == -1`; validity is at most 398 days; `verify(caPub)` passes; issuer equals the CA's subject.
  - `pkixPath`: `CertPathValidator.getInstance("PKIX")` with `TrustAnchor(ca, null)` and `setRevocationEnabled(false)` accepts `[server]`.
  - `tlsHandshake`: `HomeKeys.contextFor("127.0.0.1", now)` serves one `HTTP/1.1 200` response from an `SSLServerSocket` on an ephemeral port. `HttpsURLConnection` to `https://127.0.0.1:<port>/`, with a context trusting only `ca()` and the default hostname verifier, gets 200. A client trusting a different, freshly made CA gets an `SSLHandshakeException`.
  - `fingerprintFormat`: `fingerprint` equals uppercase hex of `SHA-256(ca.getEncoded())`; `shortFingerprint` matches `^[0-9A-F]{4}( [0-9A-F]{4}){3}$` and equals the first 16 chars of `fingerprint`, grouped.
  - `keysPersist`: two `HomeKeys` on the same dir give the same `fingerprint(ca())`.
  - `ipChangeReissues`: `contextFor("10.0.0.5", now)`, then `contextFor("10.0.0.6", now)`: `srv.crt` now has SAN `10.0.0.6`, and the CA fingerprint is unchanged.
  - `renewNearExpiry`: `contextFor(ip, now)`, then `contextFor(ip, now + 340 days)`: `srv.crt` notBefore is later than the first one's.
  - `corruptCa`: write 5 junk bytes to `ca.key`. `new HomeKeys(dir).ca()` succeeds with a different fingerprint, and the next `contextFor` gives a server certificate that verifies against the new CA.
- [ ] **Step 2: Write `tools/test-cert.ps1`.** It takes `$jdk` as in `build.ps1` and compiles `src/tv/lounge/home/HomeCert.java`, `src/tv/lounge/home/HomeKeys.java` and `tools/CertTest.java` into a new temp folder. It runs `java -cp <tmp> CertTest <tmpdir>`, then `openssl verify -CAfile <tmpdir>/ca.pem <tmpdir>/srv.pem` (expected output `…srv.pem: OK`), and exits non-zero if either fails. `CertTest` is in the default package, so it imports `tv.lounge.home.*`; make `HomeCert` and `HomeKeys` `public`.
- [ ] **Step 3: Run it and confirm it fails.** Run `powershell -NoProfile -ExecutionPolicy Bypass -File tools/test-cert.ps1`. Expected: a compile error (`HomeCert` not found).
- [ ] **Step 4: Implement `HomeCert`.** Hand-written DER encoder: SEQUENCE, SET, INTEGER, OID, BIT STRING, OCTET STRING, BOOLEAN, UTCTime (dates before 2050) or GeneralizedTime, UTF8String, and context tags `[0]` (version), `[3]` (extensions) and SAN `[7]` (iPAddress). Build the TBS, sign it with `Signature.getInstance("SHA256withECDSA")`, then parse it back through `CertificateFactory.getInstance("X.509")`. Serial: 16 random bytes with the top bit cleared. notBefore: `now − 1 day`. Key ids: SHA-1 of the subjectPublicKey bit string.
- [ ] **Step 5: Implement `HomeKeys`.** `KeyManagerFactory` (default algorithm) over the in-memory key store, password `char[0]`.
- [ ] **Step 6: Run the tests and confirm they pass.** Run `tools/test-cert.ps1`. Expected: every line `PASS`, `srv.pem: OK`, exit 0.
- [ ] **Step 7: Commit.** `git add -- <4 files> && git commit -m "Home certificate authority: issue and keep the TV's own certificates" -- <4 files>`

### Task 2: HTTPS listener on 8766

**Files:**
- Create: `src/tv/lounge/home/HomeTls.java` (Android).
- Modify: `src/tv/lounge/home/PhotoServer.java`, in `start()` (about line 191), `handle(Socket)` (about line 219) and the GET routes (about line 243).
- Create test: `tools/test-tls.mjs` (node built-ins only).

**Interfaces:**
- Consumes: `HomeKeys(File)`, `contextFor` and `ca()`; `HomeCert.fingerprint` and `shortFingerprint`.
- Produces, in `HomeTls` (all `static`):
  - `SSLSocket wrap(Context c, Socket plain) throws IOException`: uses `plain.getLocalAddress().getHostAddress()` as the IP; one shared `HomeKeys` on `new File(c.getFilesDir(), "tls")`; `ctx.getSocketFactory().createSocket(plain, ip, plain.getPort(), true)` with `setUseClientMode(false)`. If `!c.getSystemService(UserManager.class).isUserUnlocked()`, it throws `IOException("locked")` before touching `HomeKeys`. `GeneralSecurityException` is wrapped in `IOException`.
  - `byte[] caDer(Context c)`, `String fingerprint(Context c)`, `String shortFingerprint(Context c)`: each returns `null` when the user is locked or on error.
- Produces, in `PhotoServer`:
  - `static final int TLS_PORT = 8766`.
  - `private void listen(int port, boolean tls)` holds the old `start()` loop. `start()` runs `listen(PORT, false)` and `listen(TLS_PORT, true)` on two daemon threads.
  - `handle(Socket s, boolean tls)`: when `tls`, it calls `HomeTls.wrap` and `startHandshake()` inside the worker, after `setSoTimeout(5000)`, never on the accept thread. A handshake failure closes the socket and logs one line (tag `Lounge`).
  - New HTTP and HTTPS route `GET /ca.crt` → `HomeTls.caDer(app)`, type `application/x-x509-ca-cert`; 503 if `null`.
  - In this task, both ports serve every route.

- [ ] **Step 1: Write `tools/test-tls.mjs <ip> <code> [--full]`.** It downloads `http://<ip>:8765/ca.crt` (DER), converts it to PEM, and uses it as `ca` for HTTPS requests. Checks:
  - `hello`: `GET https://<ip>:8766/api/state?code=<code>` gives 200 JSON.
  - `untrusted`: the same request without `ca` fails with code `SELF_SIGNED_CERT_IN_CHAIN` or `UNABLE_TO_VERIFY_LEAF_SIGNATURE`.
  - `wrongCode`: `?code=` set to another 4-digit code gives 403. Do it once only, so it doesn't trigger the lockout.
  - `certFields`: the peer certificate's `subjectaltname === 'IP Address:<ip>'`, and `valid_to − valid_from` is at most 398 days.
  - `silentSocket`: open a raw TCP socket to 8766 and send nothing. While it's open, `hello` finishes in under 2000 ms.
  - It prints `PASS`/`FAIL` per check and exits 1 on any failure.
- [ ] **Step 2: Run it and confirm it fails.** Run `node tools/test-tls.mjs 192.168.100.34 <code>` against the installed v4.77. Expected: the CA download gets 404 and every check `FAIL`s.
- [ ] **Step 3: Implement `HomeTls` and the `PhotoServer` changes.**
- [ ] **Step 4: Build v4.78 (code 98) and install.**
- [ ] **Step 5: Run the tests and confirm they pass.** Run `node tools/test-tls.mjs 192.168.100.34 <code>`. Expected: all `PASS`.
- [ ] **Step 6: Run the existing check.** Run `powershell -ExecutionPolicy Bypass -File tools/test-tv.ps1 -Tv 192.168.100.34 -Code <code>`. Expected: no FAILs (HTTP still serves everything).
- [ ] **Step 7: Locked-boot check.** Run `adb reboot`. While the black "Back to …" label shows, run `curl -m 3 -k https://192.168.100.34:8766/` repeatedly. Expected: these connections fail; `adb logcat -d | grep -iE "FATAL EXCEPTION|AndroidRuntime"` shows nothing from `tv.lounge.home`; and Step 5 passes within 15 s of unlock.
- [ ] **Step 8: Commit** `HomeTls.java`, `PhotoServer.java` and `tools/test-tls.mjs` by path: "Serve the phone remote over HTTPS on 8766".

### Task 3: HTTP becomes setup-only; hello, CORS and the fingerprint on the TV

**Files:**
- Create: `res/raw/setup.html` (served at `R.raw.setup`).
- Modify: `src/tv/lounge/home/PhotoServer.java` (routing in `handle`, and `send`).
- Modify: `src/tv/lounge/home/HomeActivity.java`, in `updateQr()` (about line 2291).
- Modify: `tools/test-tls.mjs`; `tools/test-tv.ps1`.

**Interfaces:**
- Consumes: `HomeTls.caDer`, `fingerprint` and `shortFingerprint`.
- Produces:
  - **HTTP (8765)** serves only: `GET /` → `setup.html`, with `{{FP}}` replaced by the short fingerprint and `{{HTTPS}}` by `https://<socket local ip>:8766/`; `GET /ca.crt`; `/icon.png` and `/font.ttf`. Anything else gets 404 with the text body `Open https://<ip>:8766/`.
  - **HTTPS (8766)** serves every existing route, plus `GET /api/hello` (no code) → `{"lounge":1,"fp":"<64 hex>"}`.
  - **CORS:** if the request's `Origin` matches `^https://(10\.\d+|172\.(1[6-9]|2\d|3[01])|192\.168)\.\d+\.\d+:8766$`, every HTTPS response adds `Access-Control-Allow-Origin: <origin>` and `Vary: Origin`. Use a `ThreadLocal<String>` set in `handle` and read by `send`. The page sends only simple GET and POST requests with no custom headers, so there are no preflights.
- `setup.html`, matching the remote's look (font from `/font.ttf`; light and dark):
  - A button **Install the Lounge certificate** (`/ca.crt`).
  - The steps "Settings → Profile Downloaded → Install", then "Settings → General → About → Certificate Trust Settings → turn on Lounge Home CA".
  - The line "Check this code matches the one on your TV: `{{FP}}`".
  - A button **Open the remote** (`{{HTTPS}}`), with the line "Then Share → Add to Home Screen, and delete the old Lounge icon."
  - On load, `fetch('{{HTTPS}}api/hello', {mode: 'no-cors'})` with a 2 s abort. If it resolves, the certificate is trusted: show "Certificate installed" and move **Open the remote** to the top.
- TV: `updateQr()` text becomes `"Scan, or open " + address + "\nCheck code " + shortFp`. Compute `shortFp` once per process on a background thread with `HomeTls.shortFingerprint`, then post `updateQr()`. Until then, or if it's `null`, show the first line only. This replaces the spec's "in Settings": Lounge has no settings screen of its own, so the code sits by the QR code. Tell the owner.
- `test-tv.ps1` keeps only checks that still apply over HTTP: the setup page, icon and font. Its control checks move to `test-tls.mjs --full`, with the same rule as before: refuse to run while the TV is in use unless `--force`.

- [ ] **Step 1: Extend `tools/test-tls.mjs`:**
  - `caMatchesHello`: SHA-256 of `/ca.crt` equals `fp` from `GET https://<ip>:8766/api/hello`.
  - `helloNoCode`: `/api/hello` without a code gives 200, and its JSON keys are exactly `lounge` and `fp`.
  - `oldIcon`: `GET http://<ip>:8765/?code=<code>` gives 200 HTML containing `Install the Lounge certificate`.
  - `httpControlsGone`: `GET http://<ip>:8765/api/state?code=<code>` gives 404, and so does `POST http://<ip>:8765/api/key?k=up&code=<code>`.
  - `corsAllowed`: `/api/hello` with header `Origin: https://192.168.100.99:8766` returns `access-control-allow-origin: https://192.168.100.99:8766`.
  - `corsForeign`: `Origin: https://evil.example` returns no `access-control-allow-origin` header.
  - `--full`: port the control checks from `test-tv.ps1 -Full` (key, volume, media, input round trip) to HTTPS.
- [ ] **Step 2: Run it and confirm the new checks fail.** Expected: `helloNoCode`, `oldIcon`, `httpControlsGone` and `cors*` `FAIL`.
- [ ] **Step 3: Implement the routing, CORS, `setup.html`, `updateQr` and the `test-tv.ps1` trim.**
- [ ] **Step 4: Build v4.79 (code 99), install, and run `test-tls.mjs` and `test-tv.ps1`.** Expected: all `PASS`. Take a screenshot of the TV with `adb exec-out screencap -p > tv.png` and confirm the "Check code" line under the QR code matches the first 16 chars of `fp`.
- [ ] **Step 5: Commit** by path: "Phones set up over HTTP, control only over HTTPS".

### Task 4: Remote page opens offline and shows the connection

**Files:**
- Create: `res/raw/sw.js`.
- Modify: `src/tv/lounge/home/PhotoServer.java` (HTTPS `GET /sw.js`).
- Modify: `res/raw/frame.html` (`online()` at about line 600, `send()` at about line 611, and the markup by `#dot` at about line 374).
- Modify: `tools/mock-server.py` (adds `/sw.js`).
- Create test: `tools/test-offline.mjs <chrome.exe>` (the pattern of `test-code.mjs`; needs `python tools/mock-server.py` running).

**Interfaces:**
- `GET /sw.js` (HTTPS, and in the mock): `res/raw/sw.js` with `__BUILD__` replaced by `getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode()` (the mock uses `dev`). Type `text/javascript`, `Cache-Control: no-cache`.
- `sw.js`:
  - Cache name `lounge-__BUILD__`. Install: `addAll(['/', '/manifest.webmanifest', '/icon.png', '/font.ttf'])`, then `skipWaiting()`. Activate: delete other caches whose names start with `lounge-`, then `clients.claim()`.
  - Fetch: only same-origin GETs whose path is in that list get cache-first with `ignoreSearch: true`, falling back to the network. Every other request (`/api/*`, `/list`, `/photo`, `/settings`, cross-origin) is not intercepted.
- `frame.html`:
  - Register `/sw.js` when `isSecureContext && 'serviceWorker' in navigator`.
  - `online(ok)` toggles `document.body.classList` `offline` and shows or hides `#offline`, a banner below the header with the exact copy from Global Constraints. Remove the "Lost the TV…" toast.
  - In `.offline`, control buttons get `opacity: .4`.
  - `send()` while offline doesn't queue: it toasts `TV is off or asleep. That tap wasn't sent.`
  - `reconnectCheck` keeps its 2500 ms cadence.

- [ ] **Step 1: Write `tools/test-offline.mjs`.** It opens `http://127.0.0.1:8799/?code=0000` (localhost counts as a secure context) and waits for `navigator.serviceWorker.controller` (reloading once if needed). Then:
  - `offlineOpen`: CDP `Network.emulateNetworkConditions {offline: true, latency: 0, downloadThroughput: -1, uploadThroughput: -1}`, then reload. `#where` is present within 1500 ms.
  - `banner`: within 4000 ms, `#offline` is visible with text containing `TV is off or asleep`, and `body` has class `offline`.
  - `tapNotSent`: click the first `[data-key]` button. The visible toast text contains `That tap wasn't sent.`
  - `reconnects`: set `offline: false`. Within 4000 ms, `#offline` is hidden and `body` lacks `offline`.
  - `noPageErrors`: there were no `Runtime.exceptionThrown` events.
- [ ] **Step 2: Run it and confirm it fails.** Run `node tools/test-offline.mjs "<chrome path>"`. Expected: `FAIL offlineOpen` (no controller).
- [ ] **Step 3: Implement `sw.js`, the route, the page changes and the mock route.**
- [ ] **Step 4: Run `test-offline.mjs` and `test-code.mjs`.** Expected: all `PASS`.
- [ ] **Step 5: Commit** by path: "Remote opens from the phone's copy and shows when the TV is off".

### Task 5: Find the TV after an address change

**Files:**
- Modify: `res/raw/frame.html` (`url()` at about line 571, plus a new scan section).
- Modify: `tools/mock-server.py` (adds `/api/hello` → `{"lounge":1,"fp":"MOCKFP"}`).
- Create test: `tools/test-scan.mjs <chrome.exe>`.

**Interfaces:**
- Consumes: `GET /api/hello` and CORS from Task 3.
- Produces, in `frame.html`:
  - `base` comes from `localStorage.loungeBase`; `''` means same origin. `url(path, q)` prefixes `base`.
  - After the first successful `call`, if `localStorage.loungeFp` is empty, fetch `base + '/api/hello'` and store its `fp`.
  - `window.LoungeScan = { candidates(host), accept(hello, knownFp) }`.
  - `candidates('a.b.c.d')` returns `a.b.c.1` to `a.b.c.254` except `d`, sorted by `|n − d|` and then ascending. It returns `[]` for a host that isn't a dotted IPv4 address.
  - `accept(hello, knownFp)` is true only when `hello.lounge === 1 && typeof knownFp === 'string' && hello.fp === knownFp`.
- Scan behaviour:
  - It starts after 10 s of continuous offline, only with `isSecureContext` and `loungeFp` set; then it repeats every 60 s while still offline. The banner shows `Looking for your TV…` during a scan.
  - Hosts come from `candidates(new URL(base || location.origin).hostname)`. Batches of 16 parallel `fetch('https://<ip>:8766/api/hello')`, each with a 1500 ms abort.
  - On `accept`, it confirms with `GET https://<ip>:8766/api/state?code=<code>`, which must give 200. On success: set `base` to `https://<ip>:8766` (or `''` if that equals `location.origin`), save it, call `online(true)`, and toast `Found your TV at a new address`. It stops at the first confirmed TV.

- [ ] **Step 1: Write `tools/test-scan.mjs`.** It evaluates in the mock page:
  - `candidates('192.168.100.34').length === 253`; the first two are `192.168.100.33` and `192.168.100.35`; the list includes neither `192.168.100.34` nor `.0` nor `.255`.
  - `candidates('localhost')` is `[]`.
  - `accept({lounge: 1, fp: 'AB'}, 'AB') === true`; `accept({lounge: 1, fp: 'AC'}, 'AB') === false`; `accept({lounge: 1, fp: 'AB'}, null) === false`; `accept({}, 'AB') === false`.
  - `fpStored`: after load with the right code, `localStorage.loungeFp === 'MOCKFP'`.
- [ ] **Step 2: Run it and confirm it fails.** Expected: `LoungeScan is not defined`.
- [ ] **Step 3: Implement the scan.**
- [ ] **Step 4: Run `test-scan.mjs`, `test-offline.mjs` and `test-code.mjs`.** Expected: all `PASS`.
- [ ] **Step 5: Commit** by path: "Remote finds the TV again after its address changes".

### Task 6: On the TV and the owner's iPhone

**Files:**
- Modify: `README.md` (the phone-remote section: setup over `http://<tv>:8765`, then the remote at `https://<tv>:8766`, and reserving the address in the router).

- [ ] **Step 1: Build v4.80 (code 100) and install. Run `node tools/test-tls.mjs 192.168.100.34 <code> --full`, `tools/test-cert.ps1` and the three browser tests.** Expected: all `PASS`.
- [ ] **Step 2: Code review.** Run a fresh code-review agent over `HomeCert`, `HomeKeys`, `HomeTls`, the `PhotoServer` routing and the scan. Fix the findings it confirms, then re-run Step 1.
- [ ] **Step 3: Owner check on the iPhone.** Remove the "Lounge Home CA (test)" profile (Settings → General → VPN & Device Management) and delete the "Lounge test" and old "Lounge" icons. Scan the TV's QR code, install and trust the certificate, and check that the code on the page matches the TV. Open the remote and Add to Home Screen. Expected: no warning; with the TV in standby it opens and shows `TV is off or asleep`; it turns live by itself when the TV wakes; every button works.
- [ ] **Step 4: Update `README.md`, then commit by path:** "Document the secure phone remote".
- [ ] **Step 5: Owner action:** reserve `192.168.100.34` for the TV in the router (DHCP reservation).
