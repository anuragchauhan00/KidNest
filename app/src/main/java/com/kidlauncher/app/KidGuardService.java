package com.kidlauncher.app;

import android.accessibilityservice.AccessibilityService;
import android.app.admin.DevicePolicyManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Blocks the notification shade, Settings, and unauthorized apps while kid lock is on.
 * When the child leaves KidNest (e.g. Home button), this service brings them right back.
 */
public class KidGuardService extends AccessibilityService {

    private static final String PREFS = "kidnest";
    private static final String KEY_KIOSK = "kid_lock";
    private static final String KEY_APPS = "apps";
    private static final String KIDNEST_PKG = "com.kidlauncher.app";
    private static final String YT_KIDS_PKG = "com.google.android.apps.youtube.kids";
    private static final String SYSTEM_UI_PKG = "com.android.systemui";

    // Debounce so a burst of SystemUI windows can never turn into an action storm.
    private static final long SYSTEM_UI_DEBOUNCE_MS = 2000;
    private long lastSystemUiActionAt = 0;
    private static final String SETTINGS_PKG = "com.android.settings";
    /** Last real app seen in front (not SystemUI / keyboard): decides what's underneath the shade. */
    private String lastAppPkg = KIDNEST_PKG;

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
            return;

        if (!kidLockOn()) return;

        CharSequence pkg = event.getPackageName();
        if (pkg == null) return;
        String pkgStr = pkg.toString();
        if (BuildConfig.DEBUG) android.util.Log.i("KidNestGuard", "window changed: " + pkgStr);

        // The on-screen keyboard (e.g. YouTube Kids search) is never a reason to bounce.
        if (pkgStr.equals(currentImePkg())) return;

        // Always allow KidNest itself
        if (KIDNEST_PKG.equals(pkgStr)) { lastAppPkg = pkgStr; return; }

        // A grown-up is in Settings from the grown-up menu: stand aside until the deadline.
        int pause = pauseState();
        if (pause == PAUSE_ALL) return;
        if (pause == PAUSE_SETTINGS && (SETTINGS_PKG.equals(pkgStr) || SYSTEM_UI_PKG.equals(pkgStr)))
            return;   // the PIN / pattern check runs in Settings and SystemUI

        // Block notification shade / quick settings / power menu: always close it. Only bring
        // KidNest forward if something not allowed was underneath, so the volume panel or a
        // shade pull inside YouTube Kids doesn't yank the child out of their video.
        if (SYSTEM_UI_PKG.equals(pkgStr)) {
            if (pinDialogPending()) return;   // let the one-time "app is pinned" dialog complete
            performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE);
            if (KIDNEST_PKG.equals(lastAppPkg) || allowedApps().contains(lastAppPkg)) return;
            long now = SystemClock.elapsedRealtime();
            if (now - lastSystemUiActionAt < SYSTEM_UI_DEBOUNCE_MS) return;
            lastSystemUiActionAt = now;
            bringBackKidNest();
            return;
        }

        // Allow parent-chosen apps
        if (allowedApps().contains(pkgStr)) { lastAppPkg = pkgStr; return; }

        // Everything else: bring back KidNest
        lastAppPkg = pkgStr;
        bringBackKidNest();
    }

    /**
     * True while HomeActivity says a screen-pin is in flight. The system's one-time
     * "app is pinned" confirmation is a SystemUI window; dismissing it cancels the pin,
     * which re-triggers the dialog — an endless flash loop — so the guard steps aside
     * until the pin either completes (lock task on) or the window expires.
     */
    private boolean pinDialogPending() {
        long left = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong("pin_pending_until", 0) - SystemClock.elapsedRealtime();
        // The window is at most 10 s; anything further ahead is left over from before a reboot
        // (elapsedRealtime restarts at zero), and must not switch the guard off for hours.
        return left > 0 && left <= 15_000;
    }

    private static final int PAUSE_NONE = 0, PAUSE_SETTINGS = 1, PAUSE_ALL = 2;

    /** HomeActivity.pauseGuard(): a wall-clock deadline, cleared when KidNest is back in front. */
    private int pauseState() {
        SharedPreferences p = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long left = p.getLong("guard_paused_until", 0) - System.currentTimeMillis();
        if (left <= 0 || left > 15 * 60_000L) return PAUSE_NONE;   // expired, or clock jumped
        return p.getBoolean("guard_pause_settings_only", false) ? PAUSE_SETTINGS : PAUSE_ALL;
    }

    private String currentImePkg() {
        try {
            String id = android.provider.Settings.Secure.getString(getContentResolver(),
                    android.provider.Settings.Secure.DEFAULT_INPUT_METHOD);
            if (id == null) return "";
            int slash = id.indexOf('/');
            return slash > 0 ? id.substring(0, slash) : id;
        } catch (Exception e) {
            return "";
        }
    }

    private boolean kidLockOn() {
        SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (prefs.getBoolean(KEY_KIOSK, true)) return true;
        // Device-owner mode is a hard kiosk: the guard stays active even if the
        // kid_lock pref was flipped off.
        try {
            DevicePolicyManager d =
                    (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
            return d != null && d.isDeviceOwnerApp(getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    private Set<String> allowedApps() {
        SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> apps = new HashSet<>(prefs.getStringSet(KEY_APPS, Collections.emptySet()));
        // Videos are opt-in: YouTube Kids is allowed only once a grown-up turns Videos on.
        if (prefs.getBoolean("videos_on", false)) apps.add(YT_KIDS_PKG);
        else apps.remove(YT_KIDS_PKG);
        return apps;
    }

    private void bringBackKidNest() {
        Intent i = new Intent(this, HomeActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(i);
    }

    @Override
    public void onInterrupt() { }
}
