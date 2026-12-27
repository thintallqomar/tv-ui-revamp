package tv.lounge.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.ArrayAdapter;

import java.util.ArrayList;
import java.util.List;

/**
 * Control Centre, Pair a remote: finds Bluetooth remotes and keyboards nearby and pairs the one
 * picked, in Lounge's own panel instead of the stock settings screens. Android connects a paired
 * remote by itself, and its buttons then reach the TV like a keyboard's.
 * Needs BLUETOOTH_SCAN and BLUETOOTH_CONNECT (granted by install.ps1); without them it says so.
 */
@SuppressWarnings("MissingPermission") // checked at run time: any SecurityException is caught
final class RemotePairing {

    private static final String TAG = "Lounge";
    private static final long LOOK_MS = 120_000; // stops looking after two minutes

    private final Activity activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<BluetoothDevice> found = new ArrayList<>();
    private final List<String> rows = new ArrayList<>();
    private ArrayAdapter<String> list;
    private AlertDialog dialog;
    private BluetoothAdapter bt;
    private BluetoothLeScanner le;
    private BluetoothDevice pairing;
    private boolean looking, listening;

    private RemotePairing(Activity a) { activity = a; }

    static void show(Activity a) { new RemotePairing(a).open(); }

    private void open() {
        BluetoothManager m = activity.getSystemService(BluetoothManager.class);
        bt = m == null ? null : m.getAdapter();
        list = new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1, rows);
        dialog = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Pair a remote")
                .setMessage(bt == null ? "This TV has no Bluetooth." : "Hold the remote's pairing buttons until its light blinks. Looking…")
                .setAdapter(list, (d, which) -> { }) // replaced on show: picking must not close the panel
                .setNegativeButton("Close", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getListView().setOnItemClickListener((p, v, i, id) -> pick(i)));
        dialog.setOnDismissListener(d -> stop());
        dialog.show();
        if (bt != null) start();
    }

    private void say(String s) { main.post(() -> { if (dialog != null && dialog.isShowing()) dialog.setMessage(s); }); }

    private void start() {
        if (dialog == null || !dialog.isShowing()) return;
        try {
            if (!bt.isEnabled()) {
                say("Turning Bluetooth on…");
                bt.enable();
                main.postDelayed(this::start, 2500);
                return;
            }
            IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_FOUND);
            f.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
            f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
            activity.registerReceiver(events, f);
            listening = true;
            looking = true;
            bt.startDiscovery();
            le = bt.getBluetoothLeScanner();
            if (le != null) le.startScan(scan); // voice remotes often advertise only over Bluetooth LE
            main.postDelayed(timeUp, LOOK_MS);
            Log.i(TAG, "pair: looking");
        } catch (SecurityException e) {
            Log.w(TAG, "pair: no Bluetooth permission", e);
            say("Lounge isn't allowed to use Bluetooth yet. Install Lounge again with install.ps1.");
        }
    }

    private final Runnable timeUp = () -> {
        stopLooking();
        say(found.isEmpty() ? "No remote found. Put it in pairing mode and open Pair a remote again."
                : "Pick your remote. (No longer looking for new ones.)");
    };

    private void stopLooking() {
        if (!looking) return;
        looking = false;
        try {
            bt.cancelDiscovery();
            if (le != null) le.stopScan(scan);
        } catch (RuntimeException ignored) { }
    }

    private void stop() {
        main.removeCallbacksAndMessages(null);
        stopLooking();
        if (listening) {
            listening = false;
            try { activity.unregisterReceiver(events); } catch (IllegalArgumentException ignored) { }
        }
        dialog = null;
    }

    private final ScanCallback scan = new ScanCallback() {
        @Override public void onScanResult(int type, ScanResult r) { add(r.getDevice()); }
    };

    private final BroadcastReceiver events = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (BluetoothDevice.ACTION_FOUND.equals(a)) {
                add(d);
            } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(a)) {
                if (looking) try { bt.startDiscovery(); } catch (RuntimeException ignored) { } // again until time is up
            } else if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(a) && d != null && d.equals(pairing)) {
                int s = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE);
                if (s == BluetoothDevice.BOND_BONDED) {
                    Log.i(TAG, "pair: paired");
                    say("Paired with " + name(d) + ". Press a button on it to try it.");
                    pairing = null;
                } else if (s == BluetoothDevice.BOND_NONE) {
                    Log.i(TAG, "pair: failed");
                    say("Pairing didn't finish. Put the remote in pairing mode again and pick it.");
                    pairing = null;
                }
            }
        }
    };

    private void add(BluetoothDevice d) {
        if (d == null) return;
        main.post(() -> {
            if (dialog == null) return;
            String n;
            try { n = d.getName(); } catch (SecurityException e) { return; }
            int i = found.indexOf(d);
            if (i >= 0) {
                if (n != null && rows.get(i).startsWith("Unnamed")) { rows.set(i, label(d)); list.notifyDataSetChanged(); }
                return;
            }
            boolean remote = likelyRemote(d);
            if (n == null && !remote) return; // nameless phones and beacons: not worth a row
            int at = remote ? 0 : found.size();
            found.add(at, d);
            rows.add(at, label(d));
            list.notifyDataSetChanged();
            if (looking) say("Pick your remote. Still looking…");
        });
    }

    private void pick(int i) {
        if (i < 0 || i >= found.size()) return;
        BluetoothDevice d = found.get(i);
        stopLooking();
        try {
            if (d.getBondState() == BluetoothDevice.BOND_BONDED) {
                say(name(d) + " is already paired. Press a button on it to try it.");
                return;
            }
            pairing = d;
            say("Pairing with " + name(d) + "…");
            if (!d.createBond()) { pairing = null; say("The TV couldn't start pairing. Try again."); }
        } catch (SecurityException e) {
            say("Lounge isn't allowed to use Bluetooth yet. Install Lounge again with install.ps1.");
        }
    }

    /** Remotes, keyboards and other input devices; LE remotes often report no class at all. */
    private static boolean likelyRemote(BluetoothDevice d) {
        try {
            BluetoothClass c = d.getBluetoothClass();
            if (c != null && c.getMajorDeviceClass() == BluetoothClass.Device.Major.PERIPHERAL) return true;
            String n = d.getName();
            return n != null && n.toLowerCase(java.util.Locale.ROOT).matches(".*(remote|\\brc\\b|hisense|erf|keyboard|ble).*");
        } catch (SecurityException e) {
            return false;
        }
    }

    private static String name(BluetoothDevice d) {
        try {
            String n = d.getName();
            return n == null || n.isEmpty() ? "the remote" : n;
        } catch (SecurityException e) {
            return "the remote";
        }
    }

    private static String label(BluetoothDevice d) {
        String n;
        try { n = d.getName(); } catch (SecurityException e) { n = null; }
        String a = d.getAddress();
        String end = a.substring(Math.max(0, a.length() - 5));
        return (n == null || n.isEmpty() ? "Unnamed device" : n) + "   " + end + (likelyRemote(d) ? "   remote" : "");
    }
}
