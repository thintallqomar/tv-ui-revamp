package tv.lounge.home;

import android.service.notification.NotificationListenerService;

/**
 * Android only lets an app see which music or video is playing
 * (MediaSessionManager.getActiveSessions) if one of its notification listeners is
 * allowed. install.ps1 allows this one; the slideshow and the phone remote use it for
 * "Now playing". It reads no notifications.
 *
 * It also brings Lounge back after the TV's memory manager (HiRMS RamManager) force-stops
 * it, which it does when a heavy app such as a browser opens. A force-stop switches off
 * the Home button handler (KeyService) and stops the phone page. Android restarts this
 * listener about a second later, and that restart turns both back on.
 */
public class MediaListener extends NotificationListenerService {

    @Override
    public void onCreate() {
        super.onCreate();
        KeyService.ensureEnabled(this);
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        KeyService.ensureEnabled(this);
        android.os.UserManager um = getSystemService(android.os.UserManager.class);
        if (um == null || um.isUserUnlocked()) PhotoServer.get(this);
    }
}
