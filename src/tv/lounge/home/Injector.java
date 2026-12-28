package tv.lounge.home;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.lang.reflect.Method;

/**
 * The input helper. Lounge starts it as the shell user (app_process, through its own adb
 * connection), because only shell may send keys, taps and scrolls to every app.
 * It reads one command a line from stdin and answers one line each:
 *   key <code>              press and release a key        -> ok | no
 *   tap <x> <y>             touch down and up at a point     -> ok | no
 *   wheel <x> <y> <dx> <dy> mouse wheel scroll at a point    -> ok | no
 *   power off | power restart   turn the TV off, or restart it -> ok
 *   home                    make Lounge the Home app again   -> ok | no
 *   ping                                                     -> pong
 * Anything else answers "bad"; a blank line gets no answer. It prints "ready" first and exits
 * when stdin ends.
 * Not used inside the Lounge app process itself.
 */
public final class Injector {

    private static Object manager;
    private static Method inject;

    public static void main(String[] args) throws Exception {
        PrintStream out = new PrintStream(System.out, true, "UTF-8");
        Class<?> im = Class.forName("android.hardware.input.InputManager");
        manager = im.getMethod("getInstance").invoke(null);
        inject = im.getMethod("injectInputEvent", InputEvent.class, int.class);
        out.println("ready");
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, "UTF-8"));
        String line;
        while ((line = in.readLine()) != null) {
            line = line.trim();
            if (!line.isEmpty()) out.println(answer(line)); // blank lines get no answer
        }
    }

    static String answer(String line) {
        String[] p = line.split("\\s+");
        try {
            switch (p[0]) {
                case "ping":
                    return p.length == 1 ? "pong" : "bad";
                case "key":
                    if (p.length != 2) return "bad";
                    return key(Integer.parseInt(p[1])) ? "ok" : "no";
                case "tap":
                    if (p.length != 3) return "bad";
                    return tap(Float.parseFloat(p[1]), Float.parseFloat(p[2])) ? "ok" : "no";
                case "wheel":
                    if (p.length != 5) return "bad";
                    return wheel(Float.parseFloat(p[1]), Float.parseFloat(p[2]),
                            Float.parseFloat(p[3]), Float.parseFloat(p[4])) ? "ok" : "no";
                case "power": // the power menu's Power off and Restart (shell may do both)
                    if (p.length != 2 || !(p[1].equals("off") || p[1].equals("restart"))) return "bad";
                    new ProcessBuilder("svc", "power", p[1].equals("off") ? "shutdown" : "reboot").start();
                    return "ok";
                case "home": // make Lounge the TV's Home again (the stock launcher is switched off)
                    if (p.length != 1) return "bad";
                    try {
                        Process proc = new ProcessBuilder("cmd", "package", "set-home-activity",
                                "tv.lounge.home/.HomeActivity").redirectErrorStream(true).start();
                        try {
                            // Never longer than Lounge waits for the answer, so the command loop can't stick.
                            if (!proc.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) return "no";
                            return proc.exitValue() == 0 ? "ok" : "no";
                        } finally {
                            proc.destroy();
                        }
                    } catch (java.io.IOException | InterruptedException e) {
                        return "no";
                    }
                default:
                    return "bad";
            }
        } catch (NumberFormatException e) {
            return "bad";
        } catch (Exception e) {
            return "no";
        }
    }

    private static boolean send(InputEvent e) throws Exception {
        return (Boolean) inject.invoke(manager, e, 0); // 0: don't wait for the app
    }

    static boolean key(int code) throws Exception {
        if (code < 0) return false;
        long now = SystemClock.uptimeMillis();
        KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, 0,
                android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
        KeyEvent up = new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, 0,
                android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
        return send(down) && send(up);
    }


    static boolean tap(float x, float y) throws Exception {
        long now = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0);
        down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        MotionEvent up = MotionEvent.obtain(now, now + 40, MotionEvent.ACTION_UP, x, y, 0);
        up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            return send(down) && send(up);
        } finally {
            down.recycle();
            up.recycle();
        }
    }

    /** dy > 0 scrolls the content up (wheel away from you), as a mouse wheel does. */
    static boolean wheel(float x, float y, float dx, float dy) throws Exception {
        long now = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties[] props = { new MotionEvent.PointerProperties() };
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] coords = { new MotionEvent.PointerCoords() };
        coords[0].x = x;
        coords[0].y = y;
        coords[0].setAxisValue(MotionEvent.AXIS_VSCROLL, dy);
        coords[0].setAxisValue(MotionEvent.AXIS_HSCROLL, dx);
        MotionEvent e = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, props, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            return send(e);
        } finally {
            e.recycle();
        }
    }
}
