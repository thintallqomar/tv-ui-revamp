# Every-app control from the phone: design

Approved by the owner in chat on 27 December 2026 ("build the every-app control").

## Intent

The phone remote's arrows, OK, Back, two-finger scrolling and pointer taps should work in
every app, the same way the TV's own remote does. Today they don't work in apps that draw
their own screens (video players, games, some streaming apps). Those apps never describe
their items to Lounge, and this firmware cancels accessibility swipe gestures.

## Why the current way can't do it

Android lets only system apps make real key presses and touches (INJECT_EVENTS). Lounge is
not a system app, so it imitates presses through accessibility: it moves the focus itself,
asks lists to scroll, and clicks items. That only works where an app describes its items.

## Approach

A process started through the TV's debugging service runs as the `shell` user, which is
allowed to inject input. The TV already has network debugging on (port 5555, used to install
Lounge). Measured on this TV: `input keyevent` takes about 150 ms a press. A small helper
that stays running and calls `InputManager.injectInputEvent` takes about 5 ms a press, after
a start of about 2 s.

- **Connection.** Lounge talks the adb protocol to `127.0.0.1:5555` on the TV itself, with
  its own RSA key. The first time, the TV shows the stock "Allow USB debugging?" box; the
  owner ticks "Always allow from this computer" once. This is the only stock screen.
- **Helper.** Lounge starts `app_process` with its own APK as the class path and a helper
  class inside the APK (no extra file). The adb stream is the command channel: Lounge writes
  one line per press; nothing else can reach the helper, and no new port is opened.
- **Presses.**
  - Keys: a real key down and up (arrows, OK, Back, media keys).
  - Pointer tap: a real touch down and up at the cursor.
  - Scroll: a real mouse wheel event at the cursor, so lists scroll without dragging.
- **When it starts:** when Lounge's key service starts (boot, or after Lounge restarts).
  If the connection drops, it reconnects with a growing wait.
- **Fallback.** Whenever the helper isn't ready, the phone uses today's accessibility way,
  so the remote never stops working completely.

## Goals and limits

- Goal: the phone's controls behave like the physical remote in every app.
- Not a goal: making apps that ignore the physical remote's arrows respond to arrows. The
  pointer works in them.
- Anti-goal: anything reachable from Wi-Fi that wasn't before. The helper has no socket.
- Anti-goal: showing stock UI other than the one-time debugging approval.

## Risks

- If network debugging is turned off (factory reset, firmware update), it falls back.
- The approval box is the TV's stock screen, once.
- Lounge holding a shell is a privilege: only Lounge's own code can use it.
