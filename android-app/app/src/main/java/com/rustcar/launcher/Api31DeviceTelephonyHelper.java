package com.rustcar.launcher;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.telephony.ServiceState;
import android.telephony.SignalStrength;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;

import java.util.concurrent.Executor;

/**
 * Android 12+ (API 31+) TelephonyCallback helper kept in a separate class so API 25-30 ART
 * never attempts to resolve TelephonyCallback during class verification.
 */
@TargetApi(31)
final class Api31DeviceTelephonyHelper {

    static final int MODE_NONE = 0;
    static final int MODE_SIGNAL_ONLY = 1;
    static final int MODE_FULL = 2;

    interface Callback {
        void onSignalLevel(int level0to4);
        void onServiceInService(boolean inService);
    }

    private TelephonyManager registeredTm;
    private TelephonyCallback registeredCb;

    @SuppressLint("MissingPermission")
    int register(TelephonyManager tm, Executor exec, final Callback cb) {
        unregister();
        if (tm == null || exec == null || cb == null) return MODE_NONE;

        FullCb full = new FullCb(cb);
        try {
            tm.registerTelephonyCallback(exec, full);
            registeredTm = tm;
            registeredCb = full;
            return MODE_FULL;
        } catch (Throwable ignored) {}

        SignalOnlyCb sigOnly = new SignalOnlyCb(cb);
        try {
            tm.registerTelephonyCallback(exec, sigOnly);
            registeredTm = tm;
            registeredCb = sigOnly;
            return MODE_SIGNAL_ONLY;
        } catch (Throwable ignored) {}

        return MODE_NONE;
    }

    void unregister() {
        if (registeredTm != null && registeredCb != null) {
            try {
                registeredTm.unregisterTelephonyCallback(registeredCb);
            } catch (Throwable ignored) {}
        }
        registeredTm = null;
        registeredCb = null;
    }

    private static final class FullCb extends TelephonyCallback
            implements TelephonyCallback.SignalStrengthsListener, TelephonyCallback.ServiceStateListener {
        private final Callback cb;

        FullCb(Callback cb) {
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

    private static final class SignalOnlyCb extends TelephonyCallback
            implements TelephonyCallback.SignalStrengthsListener {
        private final Callback cb;

        SignalOnlyCb(Callback cb) {
            this.cb = cb;
        }

        @Override
        public void onSignalStrengthsChanged(SignalStrength signalStrength) {
            if (signalStrength != null) {
                cb.onSignalLevel(Math.max(0, Math.min(4, signalStrength.getLevel())));
            }
        }
    }
}
