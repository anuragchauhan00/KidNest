package com.kidlauncher.app;

import android.content.Intent;
import android.content.SharedPreferences;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings tile (Android 7.1+; minSdk is 31), the equivalent of the "quick start
 * switch for Kid Space in the control centre" that ChildrenSpace offers on ColorOS.
 *
 * Tap while kid lock is OFF: switches kid lock on and opens KidNest.
 * Tap while kid lock is ON: opens KidNest (the grown-up uses the hidden PIN gate inside
 * to switch it off again - a tile can't show a PIN prompt).
 */
public class KidsTile extends TileService {

    private static final String PREFS = "kidnest";
    private static final String KEY_KIOSK = "kid_lock";

    @Override
    public void onStartListening() {
        super.onStartListening();
        Tile t = getQsTile();
        if (t == null) return;
        boolean on = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_KIOSK, true);
        t.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setLabel("KidNest");
        t.setContentDescription(on
                ? "KidNest is on. Tap to open."
                : "KidNest is off. Tap to switch it on.");
        t.updateTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        if (!getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_KIOSK, true)) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_KIOSK, true).apply();
        }
        Intent i = new Intent(this, HomeActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            // Android 14+ throws on the Intent form; it wants a PendingIntent.
            startActivityAndCollapse(android.app.PendingIntent.getActivity(this, 0, i,
                    android.app.PendingIntent.FLAG_IMMUTABLE
                            | android.app.PendingIntent.FLAG_UPDATE_CURRENT));
        } else {
            startActivityAndCollapse(i);
        }
    }
}
