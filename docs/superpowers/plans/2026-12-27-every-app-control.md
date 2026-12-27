# Every-app control: implementation plan

**Spec:** docs/superpowers/specs/2026-12-27-every-app-control-design.md
**Goal:** the phone's keys, scrolling and pointer taps reach every app as real input.
**Architecture:** Lounge talks adb to 127.0.0.1:5555, starts a helper from its own APK with
`app_process`, and writes one command line per press into that stream. Falls back to the
accessibility way whenever the helper isn't ready.
**Tech:** Java 11, minSdk 26, no Gradle (build.ps1). Desktop tests with the JDK.

## Global constraints

- Never show stock UI except the one-time "Allow USB debugging?" box.
- Never force-stop Lounge; install only with install.ps1.
- No new listening socket. The helper's only input is its adb stream.
- Don't trigger the TV's approval box from tests: desktop tests use the PC's adb key,
  which the TV already trusts.

## Review focus

1. The approval box is never answered: Lounge must not loop on it or show it again and again.
2. adbd restarts or the TV sleeps: the stream dies; presses fall back, then the helper returns.
3. The helper is slow to start (about 2 s): presses meanwhile use the fallback, none are lost.
4. A malformed command line must not crash the helper.
5. The cursor position for taps and scrolls matches what the phone's pointer shows.

## Task 1: AdbClient (pure Java)

- Create `src/tv/lounge/home/AdbClient.java`:
  - `static String publicKey(RSAPublicKey k, String name)`: adb's public key format.
  - `AdbClient(String host, int port, KeyPair key)`.
  - `Result connect(int timeoutMs)`: returns `OK`, `NEEDS_APPROVAL` or `FAILED`.
  - `Stream open(String service)`: a bidirectional stream with `write(byte[])`, `read()`
    and `close()`.
- Test `tools/AdbTest.java` with `tools/test-adb.ps1` (desktop, real TV, the PC's key):
  - `pubKeyMatchesAdb`: our encoding of ~/.android/adbkey equals ~/.android/adbkey.pub.
  - `connects`: connect returns OK.
  - `execEcho`: `exec:echo lounge` reads back "lounge".
  - `stdinRoundTrip`: `exec:cat` echoes a line written to it.

## Task 2: Helper (runs as shell)

- Create `src/tv/lounge/home/Injector.java` with `main`: reads lines from stdin:
  `key <code>`, `tap <x> <y>`, `wheel <x> <y> <dx> <dy>`, `ping`. It answers `ok`, `no` or
  `pong`, one line each, and ignores bad lines with `bad`.
- Test: `tools/test-helper.ps1` pushes the built APK's path to `app_process` through the
  PC's adb and sends `ping`, `key 0` and `bad line`. Expected: `pong`, `ok`, `bad`.

## Task 3: Wiring

- Create `src/tv/lounge/home/Helper.java`: owns the key (filesDir/adb/key), the connection,
  the helper stream, reconnecting with waits of 2, 4 … 60 s, `ready()` and
  `key(int)`, `tap(x,y)`, `wheel(x,y,dx,dy)`, each returning false when not ready.
- `KeyService.onServiceConnected` starts it. `Remote.key`, `Pointer.tap` and
  `Pointer.scroll` try the helper first, then fall back.
- On-device check: after the owner approves, log `helper: ready`; the phone's arrows move
  focus in SmartTube's player, and a two-finger scroll scrolls TV Bro Gecko.
