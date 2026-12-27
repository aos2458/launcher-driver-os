package com.rustcar.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;

/**
 * Brings DriveOS Launcher cleanly back to Home Page 1 on Cold Boot and ACC OFF -> ACC ON wake,
 * preventing stock car stereo apps (such as NWD's com.nwd.bt.music blue screen) from hijacking
 * the foreground every time the ignition key is turned back on.
 */
public class CarBootWakeReceiver extends BroadcastReceiver {

    public static final String EXTRA_ACC_WAKE = "com.rustcar.launcher.EXTRA_ACC_WAKE";
    private static final String PREFS = "car_boot_wake";
    private static final String KEY_MCU_STATE = "mcu_state";
    private static final String ACTION_NWD_MCU_STATE = "com.nwd.action.ACTION_MCU_STATE_CHANGE";
    private static final String ACTION_NWD_BG_MEDIA = "com.nwd.ACTION_BACKGROUND_MEDIA_PLAY";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null || intent.getAction() == null) return;
        String act = intent.getAction();

        if (ACTION_NWD_MCU_STATE.equals(act)) {
            int state = readNumberExtra(intent.getExtras(), "extra_mcu_state", -1);
            if (state < 0) return;
            SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            int prev = prefs.getInt(KEY_MCU_STATE, 1);
            prefs.edit().putInt(KEY_MCU_STATE, state).apply();
            if (prev == 0 && state == 1) {
                launchHomeWithWakeGuard(context);
            }
            return;
        }

        if (Intent.ACTION_BOOT_COMPLETED.equals(act)
                || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(act)
                || "android.intent.action.QUICKBOOT_POWERON".equals(act)
                || ACTION_NWD_BG_MEDIA.equals(act)
                || act.toLowerCase(java.util.Locale.US).contains("acc_on")
                || act.toLowerCase(java.util.Locale.US).contains("acc.on")) {
            launchHomeWithWakeGuard(context);
        }
    }

    public static void launchHomeWithWakeGuard(Context context) {
        try {
            Intent home = new Intent(context, MainActivity.class);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            home.putExtra(EXTRA_ACC_WAKE, true);
            context.startActivity(home);
        } catch (Throwable ignored) {
            CarAccessibilityService.openHome();
        }
    }

    private static int readNumberExtra(Bundle b, String key, int fallback) {
        if (b == null || !b.containsKey(key)) return fallback;
        Object o = b.get(key);
        if (o instanceof Number) return ((Number) o).intValue();
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
