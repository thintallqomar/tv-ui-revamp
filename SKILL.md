---
name: tv-ui-revamp
description: TV UI revamp. Install and maintain "Lounge", the custom Android TV home screen, on a generic smart TV (CVTE/HiSilicon and similar Android 9-12 boards) over network ADB, so the stock UI never shows, plus its iPhone web remote (the page the TV serves on port 8765). Use when the user wants to set up another TV, fix Home/Sources going to the stock screen, debloat a TV, keep music playing in the background, change, test or demo the phone remote, or change Lounge itself.
---

# TV UI revamp: Lounge, a custom home screen and phone remote for generic Android TVs

The project is the folder this file is in (package `tv.lounge.home`); run every command from
there. Windows with PowerShell. Read `README.md` first:
it records every feature, every firmware quirk found so far and why the code works the
way it does. Everything below is the order of work and the rules learnt the hard way.

adb is not on PATH: use `$env:LOCALAPPDATA\Android\platform-tools\adb.exe`. TVs are on
port 5555 (`<ip>:5555`). Home Wi-Fi drops ADB often: wrap installs in a
disconnect/connect retry loop (3-4 tries) and re-check before assuming a step failed.

## Rules that are not negotiable

1. **Never force-stop Lounge** (`am force-stop`, `cmd package compile -f tv.lounge.home`
   outside `install.ps1`). On Android 12 that removes its accessibility service, Home goes
   to the firmware, and the user is stuck on the stock screen. To restart Lounge use
   `am start -n tv.lounge.home/.HomeActivity`.
2. **Never send test key presses while the user is using the TV.** Check
   `dumpsys activity activities | grep mResumedActivity` first; if another app is in
   front, ask the user to test instead. Also check `/proc/net/tcp` and `tcp6` for port
   8765 (`:223D`): an address there other than this PC's is the user's phone on the remote.
3. **`input keyevent HOME` over ADB skips accessibility services** and goes to the
   firmware (HDMI or stock). It cannot test the Home button. Ask the user to press the
   real remote, then read `logcat -b events` (`wm_set_resumed_activity`) and
   `logcat | grep "START u0"`.
4. **Keep the stock launcher enabled.** The firmware sends Home to it by name; disabled,
   Home freezes whenever Lounge's handler is off. Hide it, never disable it.
5. **Factory menu:** only the DEBUG item may be touched. Never Shipping Init, Board Init,
   Panel Setting, SW Upgrade or Aging Mode.
6. **Turning ADB off is the very last step** and needs the user's go-ahead. After it,
   nothing can be changed until the user turns DEBUG back on in the factory menu. Before
   turning it off, have the user note how they open the factory menu.
7. Confirm before removing apps (debloat), before any step that interrupts playback
   (`tune.ps1` compiles and force-stops apps), and before anything irreversible.
8. Ask before reading firmware config files the user has not approved.

## New TV: the order of work

1. **Find it.** Ask for the IP, or look on the LAN for port 5555 (`adb connect`).
   Generic TVs usually ship with network debugging on, or behind the factory menu's
   DEBUG item. If it asks for authorisation, the user accepts on screen.
2. **Probe** (read-only):
   `powershell -ExecutionPolicy Bypass -File probe.ps1 -Tv <ip>`.
   It reports Android level, the stock home activity, CVTE parts, remote key names, the
   GPU and RAM, and a Fits/Check verdict.
   - Not CVTE: set `STOCK_LAUNCHER`, `STOCK_HOME_CLASS` and `STOCK_TV` in
     `KeyService.java` to that firmware's stock home and input activities (watch
     `logcat | grep "START u0"` while the user presses Home and Sources on the stock UI),
     and check the Sources key name (`KEYCODE_KEY_SOURCE` / `KEYCODE_TV_INPUT`).
   - `TvInputs.java` uses the CVTE library `cn.cvte.tv.api` by reflection; on other
     boards input switching quietly does nothing until adapted.
3. **Build:** `build.ps1 -VersionCode <n> -VersionName <x>` (raise the code each build;
   the current one is in README's Build section). No Gradle. Keep `keys\lounge.jks`.
4. **Install:** `install.ps1 -Tv <ip>`. It installs, compiles Lounge, grants
   `WRITE_SECURE_SETTINGS` and location, turns on the Home handler (keeping the TV's own
   accessibility services), allows the media listener, and sets the default home. Its
   output must list `tv.lounge.home/tv.lounge.home.KeyService` under Accessibility and
   `tv.lounge.home/.HomeActivity` as Home.
5. **Debloat** (with the user's OK on the list): review `debloat.ps1`'s list against
   `pm list packages -3` on this TV, edit it, run it. Reversible with `-Restore`.
6. **Tune** (when nothing is playing): `tune.ps1 -Tv <ip> [-KeepAlive <pkg>...]`:
   keep-alive for music apps, animations 0.5, ahead-of-time compile of everyday apps.
7. **Apps the user wants:** SmartTube (official GitHub release) instead of the
   uncertified YouTube app. Browser: TV Bro, official GitHub release. The GeckoView build
   (`com.phlox.tvwebbrowser.gecko`) has a modern engine but is heavy; the light build
   (`generic-geckoExcluded.apk`, `com.phlox.tvwebbrowser`) is small but uses the TV's own
   WebView (Chrome 91 here, no updates), so trusted sites only. In `HomeActivity`, new
   favourites go in `ADDED_LATER`; two apps with the same name get one in `LABELS`.
   No pirate streaming apps.
8. **Verify** (checklist below), then show the user the phone remote (scan the QR
   code in the first-run banner, type the code beside it, Share, Add to Home Screen; tell
   them the TV shows that code only once and their phone keeps it under Settings)
   and the light/dark button.
9. **ADB off** only when the user says so: `settings put global adb_enabled 0`, then the
   user switches DEBUG off in the factory menu.

## Verify checklist (without key presses)

- `settings get secure enabled_accessibility_services` lists the KeyService.
- `cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME`
  ends in `tv.lounge.home/.HomeActivity`.
- `dumpsys package dexopt` shows `status=speed` for tv.lounge.home.
- `logcat -d -b crash` has nothing from tv.lounge.
- `tools\test-tv.ps1 -Tv <ip> -Code <code>` passes. Read-only by default. `-Full` also
  presses keys, pauses music, switches input and locks this PC out for a minute; it stops
  by itself if the TV is in use. The user reads the code from Settings on their phone.
  Connect their phone first: the first right code, this test's included, closes the banner.
- Frame time: `dumpsys gfxinfo tv.lounge.home reset`, user moves between cards, then
  `dumpsys gfxinfo tv.lounge.home`. Under 50 ms median is the best this class of GPU
  (Mali-450) has managed.
- Screenshots: `screencap -p /sdcard/x.png` then `adb pull`. Force the look for checks
  with `am start -n tv.lounge.home/.HomeActivity --es look day` (`night`, `auto`); always
  put it back to `auto`. Greetings: `--es greeting 'Good afternoon, Sam'` (shown until the
  next minute). Check the longest greeting, a long name and no name.
- With the user: power off at the wall and on (must land on Lounge, never stock/HDMI);
  Home from inside an app with music playing (straight to Lounge, music continues);
  Sources (Lounge's input list); hold Home (Control Centre).

## Firmware facts behind the design (CVTE/HiSilicon, Android 12)

- Firmware Home handling (`CvteHomeManager.startTVOrHome`) ignores the default home app.
  `KeyService` (accessibility) takes Home, Sources and TV setup first.
- Android waits only about 0.5 s for the service's key answer, then gives the key to the
  firmware. Answer at once and start activities afterwards (`handler.post`). A late
  answer made Home open HDMI, which took the audio focus and stopped Spotify.
- At power-on the firmware opens saturn or the last HDMI input itself. Both
  `HomeActivity` and `KeyService` are `directBootAware`; on a fresh boot the service opens
  Home before the screen lights, and Home switches back to the Android source.
  `KeyService.onCreate` also opens Home when the TV has been up under 2 minutes, to close
  the moment where the stock screen flashed. **Not yet confirmed on a real power cycle.**
  To diagnose: `logcat -b events` for `wm_create_activity`, `sf_stop_bootanim`,
  `am_proc_start`.
- Android removes an app's accessibility service when the app is force-stopped.
  `HomeActivity` re-adds it each time it shows (`KeyService.ensureEnabled`), and so does
  `MediaListener` when Android restarts it about 1 s after a force-stop (it also restarts
  the phone server). The RAM manager (`com.hisilicon.rmservice`) force-stops Lounge and
  Spotify when a heavy app such as TV Bro opens.
- The HiSilicon RAM manager kills background apps not on its list; the firmware also
  force-stops "VOD" apps when the stock launcher opens. `tune.ps1` keep-alive covers
  music apps.
- Widevine L3 on these TVs: Netflix/Prime in SD at most; the Netflix TV app is not
  offered to uncertified TVs.
- Mali-450 GPU: avoid continuous animations and stacked full-screen layers; use hardware
  layers for anything that moves.

## Phone remote

One self-contained page, `res/raw/frame.html`, served by the TV over plain http on the home
network. Tabs: Remote, Photos, Settings.

| File | Does |
|---|---|
| `PhotoServer.java` | The server: code check, lockout, photos, settings, `/api/*` |
| `Remote.java` | Keys, media, volume, launch, typing, standby |
| `Pointer.java` | The drawn cursor: move, tap, scroll |
| `TvInputs.java`, `KeyService.java` | Input switching; accessibility actions |

Routes (all need `code`): GET `/api/state|apps|icon|inputs`, `/settings`, `/list`, `/photo`;
POST `/api/key|media|volume|launch|input|type|off|pointer|tap|scroll`, `/settings`, `/upload`,
`/delete`, `/clear`.

**Keep when changing it**
- Security: LAN addresses only; 10 wrong codes lock that phone for 1 minute, doubling to an
  hour; 12 connections at most; settings are all checked before any is saved.
- Never a blank screen: `#boot` shows until the script runs, and shows any script error.
- `carryCode()` puts the code in the address and manifest, because an iPhone Home Screen app
  does not share Safari's storage.
- **Scanning must never give control.** The QR code holds the address only and the code is
  typed, so a visitor needs the owner's go-ahead. Never put the code in the QR code. The
  TV shows a code once, in the banner (`showCodeBanner`), until a phone connects or the
  owner closes it. Control Centre, Phone remote only makes a new code, which disconnects
  every phone; it must never show the current one, or a visitor could quietly read it. After changing this, run `node tools\test-code.mjs
  <chrome.exe>` with the mock server running.
- The Remote tab fits one screen without scrolling: the pad takes the height left over
  (`#v-remote > .pad`). A new row makes the pad smaller, so check short screens.

**Limits to tell the user about, not to "fix"**
- On Home, keys act like the real remote. Elsewhere they move accessibility focus, so apps
  that draw their own screen ignore them. Pointer mode clicks the item under the cursor
  (this firmware cancels `dispatchGesture`). Spotify exposes only its top bar: choose music
  with Spotify Connect.
- `off` is standby. The phone cannot wake the TV, and the page cannot load while it is off.
- "Not Secure" in Safari is only the plain http address.
- After an update, close the Home Screen app fully and reopen it, or the old page stays.
- TV Bro's Back hides its toolbar, so `type` finds no text box until the toolbar shows.

**Test without the TV**
- `python tools\mock-server.py`, then http://127.0.0.1:8799/?code=0000 (made-up data).
- `node tools\phone-shots.mjs <chrome.exe> <outDir> "http://127.0.0.1:8799/?code=0000" remote,photos,settings <prefix> [width] [height]`
  renders light and dark, prints script errors and how far each page runs past the screen.
  Remote should be 0 at 393x793, 393x660 and 375x647.
- `python tools\demo.py` builds `build\remote-demo.html`, a shareable copy that talks to no
  TV. Run it after every `build.ps1` (which empties `build\`). Publish only when asked.

## Changing Lounge

- One build per change set; raise `-VersionCode`; install with `install.ps1`.
- Keep `README.md` in step: features, firmware facts, build numbers.
- New phone settings go through `/settings`, checked on the TV.
- The app cards stack in a pile at rest and open while the user is choosing (`cardsOpen`,
  `layoutCards`). Hidden cards must not take mouse clicks (`cardShows`): they lie over the pile.
- The app cards are centred on the screen's height; the words on the left keep their own
  higher place (the user's choice). The greeting is one line plus the name (`setHeadline`):
  a third line runs into the weather. If the words move, move their zone in `veilFor` too.
- Personal data (name, birthday, photos, code) stays on the TV only; never put it in code,
  docs or this skill. Screenshots to share: blur the QR code, address and town, and take
  Settings from the mock server.
