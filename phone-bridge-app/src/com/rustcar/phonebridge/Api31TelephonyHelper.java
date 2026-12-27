package com.rustcar.phonebridge;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.os.Build;
import android.telephony.ServiceState;
import android.telephony.SignalStrength;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;

import java.util.concurrent.Executor;

/**
 * Isolated Android 12+ (API 31+) TelephonyCallback wrapper so Android 7.1–11 ART
 * never triggers class-verification failures when loading TelemetryReader.
 */
@TargetApi(Build.VERSION_CODES.S)
final class Api31TelephonyHelper {

    static final int MODE_NONE = 0;
    static final int MODE_SIGNAL_ONLY = 1;
    static final int MODE_FULL = 2;

    interface Callback {
        void onSignalLevel(int level0to4);
        void onServiceInService(boolean inService);
    }

    private static final class FullTelephonyCallback extends TelephonyCallback
            implements TelephonyCallback.SignalStrengthsListener, TelephonyCallback.ServiceStateListener {

        private final Callback cb;

        FullTelephonyCallback(Callback cb) {
            this.cb = cb;
        }

        @Override
        public void onSignalStrengthsChanged(SignalStrength signalStrength) {
            if (signalStrength != null) {
                cb.onSignalLevel(Math.max(0, Math.min(4, signalStrength.getLevel())));
            }
        }

        @Override
        public void onServiceStateChanged(ServiceState serviceState) {
            if (serviceState != null) {
                cb.onServiceInService(serviceState.getState() == ServiceState.STATE_IN_SERVICE);
            }
        }
    }

    private static final class SignalOnlyTelephonyCallback extends TelephonyCallback
            implements TelephonyCallback.SignalStrengthsListener {

        private final Callback cb;

        SignalOnlyTelephonyCallback(Callback cb) {
            this.cb = cb;
        }

        @Override
        public void onSignalStrengthsChanged(SignalStrength signalStrength) {
            if (signalStrength != null) {
                cb.onSignalLevel(Math.max(0, Math.min(4, signalStrength.getLevel())));
            }
        }
    }

    private TelephonyManager boundTm;
    private TelephonyCallback activeCb;

    @SuppressLint("MissingPermission")
    int register(TelephonyManager tm, Executor exec, Callback cb) {
        if (tm == null || exec == null || cb == null) return MODE_NONE;
        unregister();
        try {
            TelephonyCallback full = new FullTelephonyCallback(cb);
            tm.registerTelephonyCallback(exec, full);
            boundTm = tm;
            activeCb = full;
            return MODE_FULL;
        } catch (Throwable ignored) {}

        // SignalStrengthsListener works on Android 12+ even before READ_PHONE_STATE is granted
        try {
            TelephonyCallback sigOnly = new SignalOnlyTelephonyCallback(cb);
            tm.registerTelephonyCallback(exec, sigOnly);
            boundTm = tm;
            activeCb = sigOnly;
            return MODE_SIGNAL_ONLY;
        } catch (Throwable ignored) {
            return MODE_NONE;
        }
    }

    void unregister() {
        TelephonyManager tm = boundTm;
        TelephonyCallback l = activeCb;
        boundTm = null;
        activeCb = null;
        if (tm != null && l != null) {
            try {
                tm.unregisterTelephonyCallback(l);
            } catch (Throwable ignored) {}
        }
    }
}
