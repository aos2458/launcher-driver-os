package com.rustcar.launcher;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Minimal zero-overhead AccessibilityService used exclusively to trigger
 * Android's native Recent Apps (Overview) screen via GLOBAL_ACTION_RECENTS.
 * Subscribes to zero accessibility events and never inspects screen content.
 */
public class CarAccessibilityService extends AccessibilityService {

    private static volatile CarAccessibilityService sInstance;

    public static boolean isConnected() {
        return sInstance != null;
    }

    public static boolean openRecents() {
        CarAccessibilityService inst = sInstance;
        if (inst == null) return false;
        try {
            return inst.performGlobalAction(GLOBAL_ACTION_RECENTS);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean openHome() {
        CarAccessibilityService inst = sInstance;
        if (inst == null) return false;
        try {
            return inst.performGlobalAction(GLOBAL_ACTION_HOME);
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Intentionally unused (no event types subscribed)
    }

    @Override
    public void onInterrupt() {
        // Intentionally unused
    }

    @Override
    public boolean onUnbind(Intent intent) {
        if (sInstance == this) {
            sInstance = null;
        }
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        if (sInstance == this) {
            sInstance = null;
        }
        super.onDestroy();
    }
}
