package com.rustcar.launcher;

import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * Ultra-lightweight NotificationListenerService used solely to obtain
 * MediaSessionManager active playback metadata (Track, Artist, Album Art)
 * from Spotify, YouTube Music, Bluetooth AVRCP, and local music players.
 */
public class CarNotificationListener extends NotificationListenerService {

    public interface ListenerCallback {
        void onMediaSessionsMaybeChanged();
    }

    private static volatile ListenerCallback sCallback;
    private static volatile boolean sConnected = false;

    public static void setCallback(ListenerCallback cb) {
        sCallback = cb;
    }

    public static boolean isConnected() {
        return sConnected;
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        sConnected = true;
        ListenerCallback cb = sCallback;
        if (cb != null) {
            cb.onMediaSessionsMaybeChanged();
        }
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        sConnected = false;
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        ListenerCallback cb = sCallback;
        if (cb != null) {
            cb.onMediaSessionsMaybeChanged();
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        ListenerCallback cb = sCallback;
        if (cb != null) {
            cb.onMediaSessionsMaybeChanged();
        }
    }
}
