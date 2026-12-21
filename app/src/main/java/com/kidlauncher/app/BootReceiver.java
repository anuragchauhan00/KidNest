package com.kidlauncher.app;

import android.app.admin.DevicePolicyManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Re-enters KidNest after a full reboot so the kid mode is never left stranded on the
 * normal launcher. (When KidNest is the default HOME app the system already launches it
 * at boot; this is belt-and-braces for the case where it is not.)
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String a = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a)
                && !Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(a)) {
            return;
        }
        boolean on = context.getSharedPreferences("kidnest", Context.MODE_PRIVATE)
                .getBoolean("kid_lock", true) || isDeviceOwnerApp(context);
        if (!on) return;
        Intent i = new Intent(context, HomeActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        try {
            context.startActivity(i);
        } catch (Exception ignored) {
            // Background activity-start restrictions may refuse this; when KidNest is the
            // default HOME app the system launches it at boot anyway.
        }
    }

    private static boolean isDeviceOwnerApp(Context context) {
        try {
            DevicePolicyManager d = (DevicePolicyManager)
                    context.getSystemService(DevicePolicyManager.class);
            return d != null && d.isDeviceOwnerApp(context.getPackageName());
        } catch (Exception e) {
            return false;
        }
    }
}
