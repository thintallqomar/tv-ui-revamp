# Lounge phone remote over HTTPS (private certificate)

## Why

The phone remote is served by the TV over plain `http://192.168.100.34:8765`. On the owner's iPhone that causes:

- a "connection not secure" prompt (Continue / Cancel) before the remote opens;
- slow opening and sometimes a blank page, because every launch downloads the whole remote over Wi-Fi (which the Bluetooth speaker makes flaky);
- no way to open the remote while the TV is off, because iOS only lets a web app keep an offline copy of itself on a secure (`https`) origin it trusts.

Goal: the home-screen remote opens instantly, with no prompt, even with the TV off, and shows clearly whether it is connected. Home Wi-Fi only; no internet server.

## Goals

- No security prompt when opening the remote.
- Opens from the phone's own copy in under a second, whether or not the TV is reachable.
- A clear connection state: connected / "TV is off or asleep" / "Looking for your TV…". Buttons that cannot work are shown as unavailable, never silently ignored.
- Survives a change of the TV's address without any action on the phone.
- One-time setup per phone of about a minute.

## Non-goals

- Control from outside the home network (that needs a relay server; rejected).
- A native iPhone app (no Apple Developer account).
- Waking the TV from standby (Wi-Fi is off in standby; separate item).

## Anti-goals

- The TV's signing key must never leave the TV.
- The existing pairing code stays required for every control; HTTPS doesn't replace it.
- Pressing a button must never act on a different TV.

## Approaches considered

| Approach | Trade-off | Decision |
|---|---|---|
| **A. Private certificate authority on the TV** | Free and fully local. Each phone installs and trusts one certificate once. The certificate names the TV's address. | **Chosen by the owner** |
| B. Real domain + public certificate pointing at the TV | No phone setup, but costs a domain, needs 90-day renewals, and some routers block names that point at home addresses | Rejected |
| C. Native iPhone app | Needs a paid Apple Developer account | Not possible |

## Design

### Certificates (on the TV)

- On first start, Lounge creates a **home signing key and certificate** ("Lounge Home CA", P-256, valid 10 years). It is stored only in the app's private files.
- From that, it issues a **server certificate** for the TV's current address (IP SAN), valid 1 year, renewed automatically. iOS rejects longer-lived server certificates.
- When the TV's address changes, it issues a new server certificate for the new address straight away. Phones trust the signing certificate, so nothing changes on them.
- Android has no public API for building certificates, so Lounge encodes the small X.509 structures (DER) itself and signs them with the platform `Signature` (SHA256withECDSA). There is no new library.

### Servers (on the TV)

- **HTTPS on port 8766:** the remote app and the existing `/api/*` (same pairing-code checks) and photo routes.
- **HTTP on port 8765** stays, for first-time setup only. Its page explains the setup and offers:
  1. **Install the Lounge certificate:** downloads the signing certificate (DER, `application/x-x509-ca-cert`). iOS then shows "Profile downloaded".
  2. Step-by-step instructions: Settings → Profile Downloaded → Install, then Settings → General → About → Certificate Trust Settings → turn on "Lounge Home CA".
  3. **Open the remote:** goes to `https://<tv>:8766/`, where you use "Add to Home Screen".
- The HTTP page shows the certificate's short fingerprint, and the TV shows the same fingerprint in Settings, so the owner can check they match.

### Remote app (phone)

- A service worker keeps the app shell (page, font, icon, manifest) on the phone. Launch is cache-first: it opens instantly with no network.
- `/api/*` always goes to the network. The connection state comes from the existing `/api/state` poll:
  - answering: green dot, "Connected";
  - not answering: banner "TV is off or asleep", buttons dimmed; it keeps retrying every few seconds and reconnects by itself.
- When a new version of the remote is served, the phone picks it up quietly on the next launch.

### Address changes

- First line: the owner reserves the TV's address in the router (guided steps).
- Safety net: if the saved address doesn't answer for about 10 s, the app checks the home subnet (`x.x.x.1–254`, a few at a time, short timeouts) at `https://<ip>:8766/api/hello`. It only accepts a TV that answers with the same signing-certificate fingerprint and accepts the saved pairing code. It then switches API calls to the new address (CORS allowed only for Lounge's own HTTPS origins) and shows "Found your TV at a new address".

## Left to the builder

- The exact DER encoding layout and the tests for it.
- Service-worker cache names and versioning.
- The scan's batch size and timeouts.
- The wording of the setup page and the steps.

## Risks

- **The first certificate download is over HTTP on the home network.** Someone on the same Wi-Fi could swap it. The fingerprint check on the TV screen covers this.
- **Certificate generation code is security-relevant.** It needs tests and a review before it ships.
## Spike result (27 December 2026): passed

A throwaway build (v4.76, since removed) served a test app over HTTPS on port 8766, using a P-256 CA and server certificate made with openssl. On the owner's iPhone:

- After the CA was installed and trusted, the test app opened with **no warning**.
- Added to the Home Screen and opened with the TV in standby, it loaded **from the phone's copy in 24 ms** and showed "TV is off or asleep".
- When the TV came back on, it **turned green by itself**.
- TLS 1.3 was negotiated. A new connection plus a ping took about 48 ms on the LAN.

Lessons for the builder:

- **`aapt2` on Windows writes asset subfolders with a backslash** (`assets/spike\file`), so Android can't find them. Keep assets at the top level of `assets/`.
- **Android 12 can't load a PKCS12 file that uses a SHA-256 MAC and AES encryption** ("No installed provider supports this key: PKCS12Key"). Build the key store in memory instead: `KeyStore.getInstance(KeyStore.getDefaultType())`, `load(null, null)`, then `setKeyEntry(key, chain)`. That is what the real build does anyway with keys made on the TV.
- **Git's curl on Windows (schannel) ignores `--cacert`.** Test with node `https` and a `ca` option, or with `openssl s_client -CAfile`.
- **The server needs these certificate fields:** CA with `basicConstraints=critical,CA:TRUE` and `keyUsage=keyCertSign,cRLSign`; server certificate with an IP SAN, `extendedKeyUsage=serverAuth`, `keyUsage=digitalSignature`, valid 365 days. iOS accepted this exact set.
