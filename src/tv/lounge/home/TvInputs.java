package tv.lounge.home;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/**
 * Switches the TV's inputs (HDMI, AV and so on) through the board maker's own
 * library, cn.cvte.tv.api, which the firmware shares with apps. The library is
 * reached by reflection, so this app still builds and runs on a TV without it;
 * there, available() stays false and no input list is shown.
 */
final class TvInputs {

    static final class Input {
        int id;
        String name;
        String category;   // e.g. INPUTSOURCE_HDMI, INPUTSOURCE_APP
    }

    private static volatile Object api;   // ITVApiSystemInputSourceAidl
    private static boolean connecting;
    private static final List<Runnable> waiting = new ArrayList<>();
    private static final Handler main = new Handler(Looper.getMainLooper());

    private static volatile Application app;
    private static volatile Object manager;   // the connected TvApi manager, once it has answered
    private static volatile Object aging;     // ITVApiSystemAgingAidl: the factory Power mode
    private static Object callback;           // strong reference to the connect listener
    private static long connectingAt;

    static boolean available() { return api != null; }

    /** Connects once; runs whenReady on the main thread when connected (or never, if the TV has no such service). */
    static void connect(Application app, Runnable whenReady) {
        // The board's library answers on the thread that asked, through its looper. A server
        // thread has none, so its answer never came and the phone saw no inputs after a fresh start.
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(() -> connect(app, whenReady)); return; }
        connectOnMain(app, whenReady);
    }

    private static synchronized void connectOnMain(Application app, Runnable whenReady) {
        TvInputs.app = app;
        if ((api == null || aging == null) && manager != null) onConnected(manager); // connected earlier, a part was not ready
        if (api != null) { main.post(whenReady); return; }
        waiting.add(whenReady);
        // A connection that never answered (its callback lost) must not block every later request.
        if (connecting && android.os.SystemClock.uptimeMillis() - connectingAt < 5000) return;
        connecting = true;
        connectingAt = android.os.SystemClock.uptimeMillis();
        try {
            Class<?> mgrClass = Class.forName("com.cvte.tv.api.TvApiSDKManager");
            Object mgr = mgrClass.getMethod("init", Application.class).invoke(null, app);
            if (mgr == null) mgr = mgrClass.getMethod("getInstance").invoke(null);
            Class<?> listener = Class.forName("com.cvte.tv.api.TvServiceConnectListener");
            // Kept in a field: the TV's library may hold only a weak reference, and a collected
            // listener never reports the connection.
            callback = Proxy.newProxyInstance(listener.getClassLoader(), new Class<?>[]{listener},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "OnConnected":
                                onConnected(args[0]);
                                return null;
                            case "hashCode": return System.identityHashCode(proxy);
                            case "equals": return proxy == args[0];
                            case "toString": return "TvInputs.listener";
                            default: return null;
                        }
                    });
            mgrClass.getMethod("getTvApi", listener).invoke(mgr, callback);
        } catch (Throwable t) {
            android.util.Log.w("Lounge", "tv inputs: connect failed: " + t);
            connecting = false; // library missing or refused: inputs stay unavailable
            waiting.clear();
        }
    }

    private static void onConnected(Object mgr) {
        manager = mgr;
        try {
            api = mgr.getClass().getMethod("getTVApiSystemInputSource").invoke(mgr);
        } catch (Throwable t) {
            android.util.Log.w("Lounge", "tv inputs: no input part: " + t);
            api = null;
        }
        // Fetched here, on the main thread like the input part; only its calls run elsewhere.
        try { aging = mgr.getClass().getMethod("getTVApiSystemAging").invoke(mgr); } catch (Throwable t) { aging = null; }
        try { if (app != null) KeyService.savePowerMode(app); } catch (Throwable ignored) { } // read by the power-cut check at the next start
        android.util.Log.i("Lounge", "tv inputs: connected, " + (api != null ? "ready" : "not ready"));
        List<Runnable> run;
        synchronized (TvInputs.class) {
            connecting = false;
            run = new ArrayList<>(waiting);
            waiting.clear();
        }
        if (api != null) for (Runnable r : run) main.post(r);
    }

    /** All inputs the TV reports. Call off the main thread. */
    static List<Input> list() {
        List<Input> out = new ArrayList<>();
        Object a = api;
        if (a == null) return out;
        try {
            List<?> raw = (List<?>) call(a, "eventSystemInputSourceGetList");
            if (raw == null) return out;
            for (Object e : raw) {
                Input in = new Input();
                in.id = (Integer) field(e, "id");
                Object name = field(e, "name");
                Object cat = field(e, "category");
                in.name = name == null ? "Input " + in.id : String.valueOf(name);
                in.category = cat == null ? "" : String.valueOf(cat);
                out.add(in);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /** The input on screen now, or null. Call off the main thread. */
    static Input current() {
        Object a = api;
        if (a == null) return null;
        try {
            Object e = call(a, "eventSystemInputSourceGetInputSource");
            if (e == null) return null;
            Input in = new Input();
            in.id = (Integer) field(e, "id");
            Object name = field(e, "name");
            Object cat = field(e, "category");
            in.name = name == null ? "" : String.valueOf(name);
            in.category = cat == null ? "" : String.valueOf(cat);
            return in;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Whether the board's library has answered (its manager is known). */
    static boolean connected() { return manager != null; }

    /** Whether the factory Power mode can be read (powerMode). */
    static boolean powerModeReady() { return aging != null; }

    /**
     * The factory menu's Power mode (General setting): what the TV does when mains power comes
     * back. "AC_POWER_MODE_BOOTUP" (On: it starts), "AC_POWER_MODE_STANDBY" (it stays in
     * standby) or "AC_POWER_MODE_MEMORY" (Last: as it was); null if unknown. Call off the main thread.
     */
    static String powerMode() {
        Object a = aging;
        if (a == null) return null;
        try {
            Object mode = call(a, "eventSystemAgingGetPowerMode");
            if (mode == null) return null;
            // Any other answer is passed on as it is: it is not "BOOTUP", so the TV stays on.
            return mode instanceof Enum ? ((Enum<?>) mode).name() : String.valueOf(mode);
        } catch (Throwable t) {
            android.util.Log.w("Lounge", "tv: power mode unknown: " + t);
            return null;
        }
    }

    static boolean isAndroid(Input in) {
        return in != null && in.category.endsWith("APP");
    }

    /**
     * The source that shows Android itself. It is not in the input list on this
     * TV, so it is remembered whenever it is seen on screen.
     */
    static int androidSource(android.content.SharedPreferences prefs) {
        Input now = current();
        if (isAndroid(now)) {
            prefs.edit().putInt("android_source", now.id).apply();
            return now.id;
        }
        return prefs.getInt("android_source", -1);
    }

    /**
     * Switches to an input and remembers that one is showing. The TV's own
     * "what is on now" answer can be out of date, so this app keeps track itself.
     * Call off the main thread.
     */
    static boolean show(android.content.SharedPreferences prefs, int id) {
        boolean ok = select(id);
        if (ok) {
            prefs.edit().putInt("input_on", id).putInt("last_input", id).remove("resume_input").apply();
            if (app != null) TvActivity.markResume(app, id);
        }
        return ok;
    }

    /** Puts Android back on screen if this app left an input showing. Call off the main thread. */
    static void backToAndroid(android.content.SharedPreferences prefs) {
        if (prefs.getInt("input_on", -1) < 0) return;
        // 13 is "MEDIA", the Android source on this board, used until the real one has been seen.
        if (select(prefs.getInt("android_source", 13))) {
            prefs.edit().remove("input_on").apply();
            if (app != null) TvActivity.markResume(app, -1);
        }
    }

    /** Switches input. Call off the main thread. */
    static boolean select(int id) {
        Object a = api;
        if (a == null) return false;
        try {
            Method m = a.getClass().getMethod("eventSystemInputSourceSetInputSource", int.class);
            Object ok = m.invoke(a, id);
            return !(ok instanceof Boolean) || (Boolean) ok;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Object call(Object target, String name) throws Exception {
        return target.getClass().getMethod(name).invoke(target);
    }

    private static Object field(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }
}
