package tv.lounge.home;

import android.app.AlertDialog;
import android.util.Log;
import android.view.WindowManager;

/**
 * The power menu: one press of the Hisense remote's Power button (mapped to F12 in the TV's
 * /vendor/etc/key.xml) asks Standby, Power off or Restart. It is drawn by the accessibility
 * service as an overlay, so an HDMI picture or an app behind it keeps playing.
 * Standby is Android's sleep, as the TV's own Power button does. Power off and Restart go through
 * the input helper (the shell user may do both); they wait a few seconds for it to start.
 */
final class PowerMenu {

    private PowerMenu() { }

    private static AlertDialog showing;

    static void open(KeyService s) {
        if (showing != null && showing.isShowing()) { showing.dismiss(); return; } // Power again closes it
        Helper.wanted(); // start the helper now, while the choice is being made
        String[] labels = {"Standby", "Power off", "Restart", "Cancel"};
        AlertDialog d = new AlertDialog.Builder(s, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Power")
                .setItems(labels, (dlg, which) -> {
                    if (which == 0) Remote.off();
                    else if (which == 1) shell("off");
                    else if (which == 2) shell("restart");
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

    private static void shell(String what) {
        new Thread(() -> {
            if (!Helper.power(what, 8000)) {
                Log.w("Lounge", "power menu: helper not ready for " + what);
                Remote.off(); // at least put the TV to sleep
            }
        }, "lounge-power").start();
    }
}
