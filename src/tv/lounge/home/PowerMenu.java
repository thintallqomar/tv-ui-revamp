package tv.lounge.home;

import android.app.AlertDialog;
import android.util.Log;
import android.view.WindowManager;

/**
 * The power menu: one press of the Hisense remote's Power button (mapped to F12 in the TV's
 * /atv/etc/key.xml, the file its infrared service reads) asks Standby or Restart. It is drawn by the accessibility
 * service as an overlay, so an HDMI picture or an app behind it keeps playing.
 * Standby is Android's sleep, as the TV's own Power button does. Restart goes through the input
 * helper (the shell user may restart); it waits a few seconds for the helper to start.
 * There is no Power off (removed 31 Dec 2026): from a full power-off, and after a power cut, the
 * TV's start-up firmware ignores the Hisense remote. Standby is the off the Hisense remote can
 * wake from, and after a cut Lounge puts the TV back into it (KeyService, power cuts).
 */
final class PowerMenu {

    private PowerMenu() { }

    private static AlertDialog showing;

    static void open(KeyService s) {
        if (showing != null && showing.isShowing()) { showing.dismiss(); return; } // Power again closes it
        Helper.wanted(); // start the helper now, while the choice is being made
        String[] labels = {"Standby", "Restart", "Cancel"};
        AlertDialog d = new AlertDialog.Builder(s, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Power")
                .setItems(labels, (dlg, which) -> {
                    if (which == 0) Remote.off();
                    else if (which == 1) restart(s);
                })
                .create();
        if (d.getWindow() != null) d.getWindow().setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);
        d.setOnDismissListener(x -> { if (showing == d) showing = null; });
        try {
            d.show();
            showing = d;
        } catch (RuntimeException e) {
            Log.w("Lounge", "power menu: can't show", e);
        }
    }

    /**
     * Says at once what is happening, since the helper may take a few seconds. If it fails,
     * says so: it never does something else instead (sleeping when Restart was chosen).
     */
    private static void restart(KeyService s) {
        say(s, "Restarting…");
        new Thread(() -> {
            s.markPower("off"); // the owner's own restart: the next start stays on
            if (!Helper.power("restart", 8000)) {
                s.markPower("on");
                Log.w("Lounge", "power menu: helper not ready for restart");
                say(s, "Couldn't restart. Try again in a moment.");
            }
        }, "lounge-power").start();
    }

    private static void say(KeyService s, String text) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                android.widget.Toast.makeText(s, text, android.widget.Toast.LENGTH_LONG).show());
    }
}
