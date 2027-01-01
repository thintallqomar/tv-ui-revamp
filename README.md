# TV UI revamp: a home screen and phone remote for generic Android TVs

"Lounge" replaces the stock home screen on cheap CVTE / HiSilicon Android TVs without
rooting, and serves an iPhone-friendly remote from the TV itself. This repository is also
a [Claude Code](https://claude.com/claude-code) skill that sets it up and maintains it.

Built and tested on one TV: board TP.SK529T.PB816A, Android 12. Other boards may need
changes; `probe.ps1` checks yours and changes nothing.

## Install the skill

On Windows, in PowerShell:

    git clone https://github.com/thintallqomar/tv-ui-revamp "$env:USERPROFILE\.claude\skills\tv-ui-revamp"

Or choose Code, Download ZIP, and unzip it to that folder (so that `SKILL.md` is directly
inside `tv-ui-revamp`). Restart Claude Code, then type `/tv-ui-revamp`.

You also need the Android tools listed under "Build and install", and network debugging
(ADB) turned on in the TV. Read the rules at the top of `SKILL.md` first: this changes the
TV's home screen and can remove apps. Use it on your own TV, at your own risk. While ADB is
on, anyone on your network may be able to control the TV, so turn it off when you finish.

Your signing key is made on the first build, in `keys\`. Keep it, and never share it.

## Connect a phone

1. The first time Lounge runs, a banner on Home shows a QR code and a 4-digit code.
2. On a phone on the same Wi-Fi, scan the QR code. It opens the setup page at
   `http://<tv>:8765`.
3. Tap **Install the Lounge certificate**, then on an iPhone: Settings → Profile Downloaded →
   Install, and Settings → General → About → Certificate Trust Settings → turn on
   **Lounge Home CA**. Check the code on the page matches **Check code** under the QR on the TV.
4. Tap **Open the remote** (`https://<tv>:8766`), type the 4-digit code, then Share → Add to
   Home Screen.

The remote is served over HTTPS with a certificate the TV issues itself (`HomeCert`,
`HomeKeys`, `HomeTls`; keys in the app's private files, never sent anywhere). So the phone
shows no security warning, keeps its own copy of the remote (it opens at once, even with the
TV off, and says "TV is off or asleep"), and reconnects by itself. Plain HTTP serves only the
setup page and the public certificate; every control needs HTTPS and the code.

Reserve the TV's address in the router (DHCP reservation), so it keeps the same address. If
it changes anyway, the TV issues a certificate for the new address, and the remote looks for
the TV nearby and switches only to a TV with the same home certificate that accepts its code.

Tests: `tools/test-cert.ps1` (certificates, on this PC), `node tools/test-tls.mjs <tv> [code]`
(the TV's HTTPS server), and with `python tools/mock-server.py` running,
`node tools/test-offline.mjs <chrome>` and `node tools/test-scan.mjs <chrome>`.

**The TV shows a code only once.** The banner goes when the first phone connects or you
close it; the code then stays in Settings on that phone, where you find it to add another.
Scanning alone gives no control, so a visitor needs the code from you.

Lost the code, or want to remove a phone? Hold Home on the TV remote, choose **Phone
remote**, then **Make a new code**. Every phone is disconnected until it is typed again.

## What it does

- **Home:** your photos fill the background; time, greeting, date and weather on
  the left; favourite apps as cards on the right; Apps, TV inputs, Wi-Fi and
  Settings along the top; a QR code bottom right for the phone remote.
- **Light and dark:** dark after sunset, light after sunrise (times from the
  weather forecast; 07:00 to 18:30 until the first forecast). The words over the
  photo are white in both looks, as on the iPhone lock screen and Apple TV: dark
  words would need the photo covered in white, which looks milky. By day the photo
  is lifted a little (`sunlit()`: a dark photo's mid-tones on a curve, bright
  photos left as they are, a touch of warmth), a lighter warm shade sits only
  behind the words and is gone three quarters of the way across, the words get a
  soft shadow, the top-bar buttons are light chips with dark icons (dark when
  selected), and the app cards and the music card are frosted glass (owner's choice,
  31 December 2026; an app card's banner runs edge to edge along its bottom as at night,
  its top colour fading up into the glass in the gap under the words and never under
  them, `bannerFade`): the photo behind each card, blurred, under a warm milk on the
  music card or in the banner's colour on an app card (below), with a line of light
  along the top edge (`Glass`). Live blur is far too much
  for this TV's graphics chip, so each photo is blurred once, small (`frostOf`: an eighth of
  the screen, three box-blur passes, about 18 dp soft), and each card draws the part behind
  it through a colour filter that folds the milk in (one textured pass and the rim, twice
  while the photos cross-fade). The milk is
  set per card from the darkest spot behind it, just enough for luminance 0.6 there and
  never under 35%, so the faintest words (72% ink) keep 4.5:1, on a card sitting back too
  (`GlassMath`, checked on the PC). Over a dark photo that milk hid the photo (a flat
  pale grey card), so there the glass turns dark instead (owner's choice, 31 December
  2026): a warm smoke (the day ink's near-black; on the music card touched by the cover)
  set from the brightest spot behind it, just enough for luminance 0.09 there and never
  under 40%, with white words, the faint ones at 78%, which keep 4.5:1 on a card sitting
  back too. The music card takes whichever needs less, by more than 0.05 so mid tones keep
  the light glass (`GlassMath.dark`); its words, line, buttons and hairline follow the
  glass and cross-fade with the photo (`inkGlass`). The app cards instead take their
  banner's colour, as at night (owner's choice, 31 December 2026: the photo's own colour
  beside a banner's, red lockers beside Prime Video's blue, looked muddy): the photo's
  light and shade under the card drawn in two tones of the banner's top colour, one
  colour-matrix pass (`Glass.toned`, `GlassMath.bannerTones`; the filter is kept per
  photo, so the photo fade doesn't rebuild it every frame). Under white words the tones
  run from a deep shade up to luminance 0.08 (saturated reds and blues keep less contrast
  under white, so lower than the smoke's 0.09); under dark words from luminance 0.6 up
  toward white. Light banners get dark words and dark ones white, as at night
  (`GlassMath.lightBanner`: gamma-encoded weights over 0.45, so a sky blue or a mid green
  counts as light). GlassTest sweeps every banner colour in steps of 15 and checks the
  faintest words keep 4.5:1 anywhere between the two tones, sitting back too (it prints
  the closest: 4.66, a mid green under dark ink). A sliding card's glass is lined up with where it comes
  to rest, so it lands exactly in place; the glass fades to the next photo with the photo
  (a card mid-slide is left as its picture and drawn anew when it lands).
  By night the photo fades into a dark veil and the cards take their apps' colours. The top-bar button
  after TV inputs steps through Automatic (half circle), Always light (sun) and
  Always dark (moon); pref `look_mode`, default automatic. The shade behind the
  words is set per photo so the text keeps WCAG contrast: 4.5:1 for small text,
  3:1 for the top-bar icons.
- **App cards:** a loop, centred on the screen's height (the words on the left sit higher). At rest they are one pile
  against the right margin: the selected card in front, thin edges of the next two
  under it. Left or right opens them and steps in the same press: the selected card
  stands in the first place, the others follow to its right, and after the last app
  the first ones come round again. They stack again on moving to the top bar, on Back
  or Home, or after 5 seconds without a press (`CARDS_CLOSE_MS`). OK on the pile opens
  the front app. A mouse opens them by moving over them and closes them by leaving;
  its wheel steps through the apps. While a card is being moved it says its place. By
  night each card takes the colour of its app's banner, with white or dark text to suit;
  by day it is glass with the banner set in (see Light and dark).
  Hold OK on a card to move or remove it. Each card has one animator
  (`layoutCards`), so fast presses never leave a card half-moved.
  Apps installed later can be added once by package (`ADDED_LATER`; both TV Bro builds). `LABELS` renames a card when two apps share a name.
- **Now playing:** while a music app or Apple TV is playing, or has paused a song or
  film, a glass card sits beside the current weather, bottom left: the cover,
  "Now playing on" the app, the song and artist, a thin line for how far it has got,
  and previous, play or pause, next. The hourly forecast steps aside while it shows
  (`fitWeather`). Down from the app cards goes to its play button; left and right move
  along the cover and the three buttons; Up goes back to the cards. OK on the cover
  opens the app at its own now-playing screen (the session's activity). Previous or
  next is dimmed and skipped when the app does not offer it. Home takes the cover's
  colour: by night the card's glass and a wash rising from the bottom left (`glow`, in
  the background layer) use a deep shade of it, dark enough (relative luminance 0.05 at
  most) that the white words stay readable; by day the wash does the same and the
  glass's milk takes 12% of the cover's colour (its smoke the night glass's deep
  shade), though the glass shows the photo without the wash. A grey or black cover
  leaves Home as it is. A paused song keeps its card for 15 minutes (`PAUSED_SHOW_MS`), then it is put
  away until the music plays again. Only music and Apple TV show it (owner's choice,
  31 December 2026): the apps in `MUSIC_APPS`, any app Android files as an audio app, and
  `APPLE_TV`; other video apps never do (`MediaListener.showsOnHome`). Needs the media
  listener allowed (`install.ps1`). The cover is square and as tall as the words beside it,
  so the glass shows the same 14 dp above, below and to its left, and its corners (12 dp)
  curve round the same centres as the card's (26 dp less the 14 dp gap); the amber ring
  follows them, its radius set so the stroke's outer edge matches the cover's corner
  (`buildHomeNow`, sized in its `onMeasure`). Spotify sends a 300 px cover;
  drawn straight into the box, the graphics chip shrank it in one step that skips pixels
  (jagged lettering, blocky shadows). It is now cropped square, halved while it is at
  least twice the size, then shrunk by area, each new pixel the average of exactly the pixels it
  covers (`Shrink`, checked on the PC), to the size it shows at, 8% larger for the selected
  zoom (`sharpCover`), once per song. A hairline edge keeps dark covers off the night glass,
  and a new song's cover fades in over the last in a quarter second (`showCover`).
- **Music comes back after the internet does** (owner's choice, 31 December 2026): the
  router's internet sometimes stalls for minutes; Spotify runs out of data, stops, and
  never starts again by itself (seen in the TV's logs: data dwindling, "suspected data
  stall", then the router dropping the TV). When a music app or Apple TV stops, Lounge
  asks the internet (`https://www.google.com/generate_204`; this TV has Android's own
  check off). If there is no answer, it asks again every 5 seconds and presses play once
  the internet is back. Never when the screen is off, never for a stop within 5 seconds
  of a key press on the remote or the phone page, and cancelled by any key press after
  the stop (the owner is then in charge: they may have paused, or moved to another app or
  input). The stop must be under 5 minutes old; at most 3 restarts per app in 15
  minutes. Rules in `AutoResume` (checked on the PC: `tools\test-units.ps1`), fed
  by `MediaListener`, which stays bound whatever is on screen. Logged as `auto-resume:`.
- **Home button:** opens this screen. Hold it for Control Centre.
- **Power button** (Hisense remote; `key.xml` maps it to F12): a menu with Standby
  and Restart (`PowerMenu`). There is no Power off: after a full power-off, and after
  a power cut, the TV's start-up firmware ignores the Hisense remote (tested 31
  December 2026), so Standby is the off it can wake from. With the factory menu's
  Power Mode on On, the TV starts by itself when the power comes back, and Lounge puts
  it back into standby 3 seconds later, unless a key was pressed, the start came from
  the menu's Restart, or the power mode reads anything but On (`KeyService`).
- **Sources button** (`KEYCODE_KEY_SOURCE`, and `KEYCODE_TV_INPUT`): opens this
  app's input list (HDMI, AV, aerial). Inputs play full screen in a see-through
  screen; Back returns to Android and Home.
- **TV setup button** (`KEYCODE_KEY_TVSETUP`): opens Control Centre.
- **Photos:** on a connected phone, open the Photos tab. The page lists the **Wallpaper** album (behind
  Home, folder `frame`) with a picker and a Remove button per photo, and sets how
  often the photo changes: 1, 5 (default), 15 or 30 minutes, or 1 hour (pref
  `slide_min`, endpoint `/settings`). Every photo shows whole and fills the
  screen (`wholeScreen`): stretched by 8% at most, never cropped. Where its shape still
  leaves room, the picture is carried on past its edges, mirrored at the join and
  melting into a soft blur; square and tall photos stand at the right, so that part
  lies behind the greeting. Wide photos (16:9) need none of this. Photos are kept on the TV only, newest
  60 per album.
- **Phone app:** the same address is a web app made for the iPhone (Share, Add to
  Home Screen runs it full screen). Three tabs:
  - **Remote:** a touch pad (swipe moves, tap is OK), Back, Home, play/pause,
    volume, the apps row, what is playing, Type (sends text to the text box on
    screen), Mute, TV inputs, and Turn off (standby; turning on still needs the
    remote, as the TV cannot wake over Wi-Fi).
    Everything fits one screen without scrolling: the touch pad takes the height left over.
  - **Photos** and **Settings** (look, name, birthday).

  **Pointer** (button at the top of the Remote tab): for apps that draw their own
  screen and ignore the arrows (Spotify). The phone moves a cursor drawn on the TV;
  a tap presses the item under it, two fingers scroll the list under it. This
  firmware cancels accessibility touch gestures, so the press goes to the item
  itself (`Pointer.clickAt`); a screen that describes no items cannot be pressed. Spotify describes only its
  top bar (Home, Search, Your Library, profile), so its tiles are chosen from the
  Spotify app on the phone instead (Spotify Connect: pick the TV as the device).

  The QR code holds the address only. The code is random and made on the TV
  (pref `frame_code`). `code_unused` stays true until a phone uses it or the owner closes
  the banner (`showCodeBanner`), so a power cut before then brings the banner back.

  On Home the phone's keys act like the remote. In other apps they move focus
  through the accessibility service, so they work where the app uses normal
  Android focus; apps that draw their own screen (some players and games) ignore
  them, and the page says so. Real key injection needs a system app, so it is not
  used. The routes are under `/api/` (`state`, `apps`, `icon`, `inputs`, and POST
  `key`, `media`, `volume`, `launch`, `input`, `type`, `off`, `pointer`, `tap`,
  `scroll`), each needing the code. Wrong codes are counted per phone: after 10, that phone
  waits 1 minute, then 2, 4 ... up to an hour, so guessing never pays and one
  device cannot lock out another. Only devices on the home network are answered.
- **Name:** set on the phone page (pref `name`, endpoint `/settings?name=`); the
  greeting becomes "Good morning," with the name on the next line. It never takes a third
  line, which would run into the weather: one size fits the widest greeting, and a long
  name makes it smaller (`setHeadline`).
- **Birthday:** set on the phone page (day and month only, pref `birthday` as
  `MM-DD`, endpoint `/settings?birthday=`). On that day the greeting reads "Happy
  birthday", with confetti.
- **Special days:** `Holidays` works out the greeting for any year, so there is no list to
  update: New Year, Valentine's Day, Mother's Day (Mothering Sunday), Good Friday, Easter,
  Workers' Day, Children's Day, Democracy Day, Father's Day, Independence Day, Christmas,
  Boxing Day, New Year's Eve, both Eids and Maulud. The Islamic days come from Android's
  Umm al-Qura calendar (to 2077) and show for two days each, because Nigeria goes by the
  moon. One-off holidays the government declares are not known. Confetti (`Confetti`, every
  day but Good Friday) falls all day while Home is on screen (owner's choice, 1 January
  2027): thick when Home first shows that day and at most once an hour, gentle otherwise.
  It has a half-size surface of its own, so Home is not redrawn for it, and stops while
  All apps, Control or the slideshow shows. It hides while the owner moves through the
  cards (their choice: it made those frames 45 ms instead of 32) and goes on 1.5 s later. Other days greet by the hour: morning from 5:00, afternoon from 12:00,
  evening from 17:00, night from midnight. Test with `--es date 2027-12-25` on the
  `am start` below, then `--es date today`.
- **Testing the look:** `am start -n tv.lounge.home/.HomeActivity --es look day`
  (or `night`, or `auto`) forces light or dark until the app restarts.
- **Screensaver:** built but switched off (`SCREENSAVER = false` in
  `HomeActivity`), as it did not render well enough. The code, the `show` album
  and the lock-screen layout (date, clock, weather, now playing) are kept.
- **Top bar:** Apps, TV inputs and the light/dark button on the left; Wi-Fi and Settings on the right.
  One row sized to its content, so a selected button opens out and pushes the
  others along rather than covering them. No Home button: you are already there.
- **Wi-Fi status:** an icon beside Settings shows signal bars; selected, it names
  the network and signal; with no internet the words stay on. OK opens Wi-Fi
  settings.
- **Weather:** approximate location from the internet connection (ipapi.co,
  fallback ipwho.is), forecast from Open-Meteo. No accounts.
- **Type:** Plus Jakarta Sans (SIL Open Font License, `assets/jakarta-OFL.txt`).

## Why it works this way

- The firmware sends Home straight to the stock launcher
  (`CvteHomeManager.startTVOrHome`), whatever the default home app is. An
  accessibility service (`KeyService`) sees keys first, so it takes Home, Sources
  and TV setup. The stock launcher stays enabled: if the service is ever off, Home
  still works, it just opens the stock screen. Disabling the stock launcher is
  what made Home freeze before.
- At power-on Android picks the home screen about 9 seconds before the user is
  unlocked, and then only considers apps marked `directBootAware`. The stock
  launcher is; `HomeActivity` now is too. Until the unlock it shows only the dark
  backdrop (saved data cannot be read yet), then rebuilds itself.
- Android removes an app's accessibility service from the enabled list whenever
  the app is force-stopped (an update, `cmd package compile -f`, `am force-stop`).
  Home then goes to the firmware: HDMI, then the stock screen. So `install.ps1`
  compiles before it turns the service on, and grants `WRITE_SECURE_SETTINGS`
  so `HomeActivity` turns the service back on each time it shows
  (`KeyService.ensureEnabled`). Never force-stop Lounge when testing; use
  `am start -n tv.lounge.home/.HomeActivity`.
- Android waits only about 0.5 s for the service to answer a key, then hands it
  to the firmware. Starting an activity inside `onKeyEvent` took longer than that
  while Spotify played, so the firmware opened HDMI, took the sound, and the
  music stopped. `onKeyEvent` now answers at once and opens screens just after
  (`handler.post`). Backup: if the firmware's input screen still appears within
  5 s of a Home press, the service switches back to Android and reopens Home.
- The GPU is a Mali-450. Drawing the backdrop, two photos and three full-screen
  veils took about 80 ms a frame, so card moves showed two or three frames (a
  flash, no slide). They now sit in one hardware layer (redrawn only when the
  photo or veil changes), each card is a hardware layer while it slides, the
  window background is off, and the photo's slow zoom (`DRIFT`) is off. About
  48 ms a frame now; measure with `dumpsys gfxinfo tv.lounge.home`. By day the soft
  shadows of the words over the photo were blurred again every frame; the greeting and
  the box on the right are now part of the background layer, and each block of words is
  a layer (`onePicture`): 53 ms a frame by day became 34 (night: 29), timed with
  `--ei slide 12`, which steps along the cards by itself. The now-playing
  wash is in that layer too, so it costs nothing while the cards move; the card's
  progress line moves by scaling only, about one 25 ms frame a second while music plays.
- `ADB` key events (`input keyevent HOME`) skip accessibility services, so they
  go to the firmware. Test with `am start` instead.
- `MediaListener` is a notification listener. Android shares what is playing
  only with an allowed one; `install.ps1` allows it.
- The firmware's memory manager (`com.hisilicon.rmservice`) force-stops apps,
  Lounge and Spotify included, when a heavy app opens (TV Bro). That also drops
  `KeyService` from the enabled list and stops the phone server. Android restarts
  an allowed notification listener about a second later, so `MediaListener`
  turns the service back on and restarts the server when it starts.
- The firmware itself opens the stock launcher (or the last HDMI input) at
  power-on, whatever the home app. So `KeyService` is `directBootAware` too: it
  starts about a second before the screen lights, opens Home at once on a fresh
  start, and Home switches the TV back to the Android source. `KeyService.onCreate` also
  opens Home when the TV has been up for less than 2 minutes, before Android connects the
  service, to close a short flash of the stock screen (not yet confirmed on a power cycle).
- Switching the TV on, the firmware may still open the stock launcher before the
  service runs. For 45 seconds after the service starts, and 20 seconds after
  every screen-on, it checks what is on screen and replaces the stock launcher.
- Input video is drawn on a hardware layer behind all apps. `TvActivity` is
  see-through and switches inputs through the firmware's shared library
  `cn.cvte.tv.api` (by reflection; optional).
- The TV's "current input" answer can be stale, so the app tracks the input it
  switched to (`input_on` in its settings) and switches back to the Android
  source (13, "MEDIA") when leaving.
- Files in `assets\` stay at the top level: the Windows `aapt2` writes paths in
  sub-folders with a backslash, and Android then cannot find them.

## Build and install

Needs the Android tools in `%LOCALAPPDATA%\Android` (JDK 17, SDK platform 34,
build-tools 34.0.0, platform-tools). No Gradle.

    powershell -ExecutionPolicy Bypass -File probe.ps1 -Tv <tv-ip>     # checks the TV fits; changes nothing
    powershell -ExecutionPolicy Bypass -File build.ps1 -VersionCode 161 -VersionName 5.1.27   # the current build; raise both
    powershell -ExecutionPolicy Bypass -File install.ps1 -Tv <tv-ip>
    powershell -ExecutionPolicy Bypass -File tune.ps1 -Tv <tv-ip>      # keep-alive for Spotify, animations 0.5, compile apps

`tune.ps1` force-stops the apps it compiles, so run it when nothing is playing.

Raise the version code each build. `install.ps1` installs, compiles Lounge ahead
of time (Home opens in about 0.8 s instead of 1.2 s), grants its permissions,
turns on the Home button service and sets the default home. The app list loads
on a background thread. The signing key is `keys\lounge.jks`; keep it, or updates will not install
over the old version.

## Tools

- `tools\test-tv.ps1 -Tv <ip> -Code <code>`: checks the TV and remote, read-only. `-Full`
  also presses keys, pauses music and switches inputs; it stops if the TV is in use.
- `tools\mock-server.py`: the phone page with made-up data, no TV needed.
- `tools\phone-shots.mjs`: pictures of the phone page at any size, and whether it scrolls.
- `tools\test-code.mjs`: checks that scanning alone gives no control, and code changes.
- `tools\demo.py`: `build\remote-demo.html`, a copy to share that talks to no TV.

## Clean-up done on <tv-ip>

- `debloat.ps1` removed for the TV's user: the third-party app store and its
  pushed apps, a phone-remote server, a browser, weather, "cleaner" and ad
  wallpaper apps, and the official YouTube app (it refuses to run on this
  uncertified firmware). Undo with `debloat.ps1 -Tv <ip> -Restore`.
- Removed the earlier launcher attempt `io.freemytv` (APK kept in `backup\`).
- Installed SmartTube stable (official GitHub release) in place of YouTube.
- Installed TV Bro 3.2.0, GeckoView build for armeabi-v7a (official GitHub
  release, signer CN=Fedir Tsapana). It brings its own Firefox engine because the
  TV's built-in WebView is version 91 from 2021.
- Installed TV Bro Lite beside it (`com.phlox.tvwebbrowser`, same release, built without
  that engine): much lighter, but it uses the old WebView, so for trusted sites only.
- Spotify keeps playing in the background: on the Doze allowlist
  (`cmd deviceidle whitelist +com.spotify.tv.android`), standby bucket `active`,
  `RUN_ANY_IN_BACKGROUND` allowed. The bucket can drift back over time; set it
  again if music stops after Home.
- SmartTube, Spotify, Prime Video, TV Bro and Play Store compiled ahead of time
  (`cmd package compile -m speed-profile -f`).
- Window, transition and animator speeds all set to 0.5 (`settings put global
  ..._scale 0.5`).
- SmartTube tips for this TV: VP9 or AVC (never AV1; it has no hardware decoder
  here), 720p cap, larger buffer.

## Known limits

- Widevine is Level 3 on this TV, so Netflix and Prime Video play in standard
  definition at most. The Netflix TV app is only offered to certified TVs.
- Debug access over the network is open with no prompt on this firmware. Turn
  it off after changes (Factory menu, DEBUG).

## Licence

MIT, see `LICENSE`. The Plus Jakarta Sans font has its own licence (SIL Open Font License,
`assets/jakarta-OFL.txt`).
