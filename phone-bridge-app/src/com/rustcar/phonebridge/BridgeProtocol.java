package com.rustcar.phonebridge;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.UUID;

/**
 * Shared wire protocol & persistence constants for DriveOS Phone Bridge v1.2.
 * Must stay byte-for-byte compatible with com.rustcar.launcher.PhoneBridgeReceiver.
 *
 * Line format:
 *   DRV1|<battery_pct:-1..100>|<signal_bars:-1..4>|<charging:0|1>|<device_name>\n
 */
public final class BridgeProtocol {

    public static final int UDP_CAR_RX_PORT = 45917;
    public static final int UDP_PHONE_PING_PORT = 45918;
    public static final String PROTO_PREFIX = "DRV1|";
    public static final String PING_PREFIX = "DRV1|PING";
    public static final String BYE_PAYLOAD = "DRV1|BYE\n";
    public static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    public static final String SPP_SERVICE_NAME = "DriveOSBridge";

    private static final String PREFS_NAME = "driveos_bridge_prefs";
    private static final String KEY_ENABLED = "bridge_enabled";
    private static final String KEY_AUTO_START = "auto_start";

    private BridgeProtocol() {}

    public static String formatTelemetryLine(int batteryPct, int signalBars, boolean charging, String deviceName) {
        return formatTelemetryLine(batteryPct, signalBars, charging, deviceName, "", "", 0);
    }

    public static String formatTelemetryLine(
            int batteryPct,
            int signalBars,
            boolean charging,
            String deviceName,
            String callDisplay,
            String callDate,
            int callType) {
        int bat = (batteryPct < 0) ? -1 : Math.min(100, batteryPct);
        int sig = (signalBars < 0) ? -1 : Math.min(4, signalBars);
        int chg = charging ? 1 : 0;
        int cType = (callType < 0 || callType > 3) ? 0 : callType;
        String safeName = sanitizeDeviceName(deviceName);
        String safeCall = sanitizeDeviceName(callDisplay);
        String safeDate = sanitizeDeviceName(callDate);
        return PROTO_PREFIX + bat + "|" + sig + "|" + chg + "|" + safeName
                + "|" + safeCall + "|" + safeDate + "|" + cType + "\n";
    }

    public static String sanitizeDeviceName(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), 48));
        for (int i = 0; i < raw.length() && sb.length() < 48; i++) {
            char c = raw.charAt(i);
            if (c >= 0x20 && c != '|' && c != 0x7F) {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }

    public static boolean isValidDeviceName(String raw) {
        if (raw == null) return false;
        String s = sanitizeDeviceName(raw);
        if (s.isEmpty()) return false;
        String low = s.toLowerCase(java.util.Locale.US);
        if ("null".equals(low) || "none".equals(low) || "unknown".equals(low)
                || "<unknown>".equals(low) || "nobody".equals(low)
                || "not provided".equals(low) || "phone connected".equals(low)
                || "android".equals(low) || "no-devices".equals(low)
                || "no device".equals(low) || "disconnected".equals(low)) {
            return false;
        }
        // Reject raw 12-hex-digit MAC strings like AA:BB:CC:DD:EE:FF
        int hexCount = 0;
        boolean macCharsOnly = true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'F') || (c >= 'a' && c <= 'f')) {
                hexCount++;
            } else if (c != ':' && c != '-' && c != ' ') {
                macCharsOnly = false;
                break;
            }
        }
        return !(macCharsOnly && hexCount == 12);
    }

    public static boolean isValidCallDisplay(String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        if (s.isEmpty()) return false;
        String low = s.toLowerCase(java.util.Locale.US);
        if ("nobody".equals(low) || "not provided".equals(low) || "null".equals(low)
                || "none".equals(low) || "unknown".equals(low) || "<unknown>".equals(low)
                || "private".equals(low) || "private number".equals(low)
                || "withheld".equals(low) || "blocked".equals(low)
                || "anonymous".equals(low) || "-1".equals(low)
                || "-2".equals(low) || "-3".equals(low)) {
            return false;
        }
        int letters = 0;
        int digits = 0;
        boolean hasDialSym = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetter(c)) letters++;
            else if (c >= '0' && c <= '9') digits++;
            else if (c == '*' || c == '#') hasDialSym = true;
        }
        return letters >= 1 || digits >= 3 || (hasDialSym && digits >= 1);
    }

    public static boolean isBridgeEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_ENABLED, false);
    }

    public static void setBridgeEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    public static boolean isAutoStartEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_AUTO_START, true);
    }

    public static void setAutoStartEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_AUTO_START, enabled).apply();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }
}
