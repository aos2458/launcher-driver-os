package com.rustcar.phonebridge;

import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Automatically starts DriveOS Bridge when the phone boots or connects to car Bluetooth,
 * if the user left auto-start enabled.
 */
public final class BootAndBtReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null || intent.getAction() == null) return;
        String act = intent.getAction();
        if (BridgeService.ACTION_REVIVE.equals(act)) {
            if (BridgeProtocol.isBridgeEnabled(context)) {
                BridgeService.startCompat(context);
            }
            return;
        }
        if (Intent.ACTION_BOOT_COMPLETED.equals(act)
                || "android.intent.action.QUICKBOOT_POWERON".equals(act)
                || BluetoothDevice.ACTION_ACL_CONNECTED.equals(act)) {
            if (BridgeProtocol.isAutoStartEnabled(context) && BridgeProtocol.isBridgeEnabled(context)) {
                BridgeService.startCompat(context);
            }
        }
    }
}
