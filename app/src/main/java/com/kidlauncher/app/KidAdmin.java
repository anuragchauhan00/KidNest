package com.kidlauncher.app;

import android.app.admin.DeviceAdminReceiver;

/**
 * Device-admin receiver. When KidNest is made the tablet's device owner
 * (adb shell dpm set-device-owner com.kidlauncher.app/.KidAdmin), HomeActivity uses it to run a
 * full kid lock: no notification shade / Quick Settings, no power menu, no network changes.
 * Nothing happens here; the policies are applied from HomeActivity.
 */
public class KidAdmin extends DeviceAdminReceiver {
}
