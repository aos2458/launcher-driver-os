package com.rustcar.phonebridge;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight background foreground service on the phone that syncs live Battery %
 * and 4G/5G Cellular Signal bars to DriveOS Launcher on the Android Car Stereo via:
 *   1. Hotspot / Wi-Fi LAN UDP (responds instantly to car gateway pings on port 45918
 *      and pushes unicast + subnet broadcast telemetry to port 45917)
 *   2. Bluetooth RFCOMM SPP server (standard SPP UUID for NWD K2401 BTFeature.SppConnect
 *      and generic car head units even when Hotspot is OFF)
 */
public final class BridgeService extends Service {

    public static final String ACTION_START = "com.rustcar.phonebridge.START";
    public static final String ACTION_STOP = "com.rustcar.phonebridge.STOP";
    public static final String ACTION_SEND_NOW = "com.rustcar.phonebridge.SEND_NOW";

    private static final String CHANNEL_ID = "driveos_bridge_channel";
    private static final int NOTIF_ID = 45917;
    private static final long HEARTBEAT_MS = 15_000L;
    private static final long CAR_PEER_TTL_MS = 180_000L;

    public interface UiListener {
        void onBridgeStateUpdated();
    }

    public static final class Status {
        public final boolean running;
        public final int batteryPct;
        public final int signalBars;
        public final boolean charging;
        public final String deviceName;
        public final String transportLabel;
        public final String peerLabel;
        public final String latestCallDisplay;
        public final String latestCallDate;
        public final long lastSendWallMs;

        Status(
                boolean running,
                int batteryPct,
                int signalBars,
                boolean charging,
                String deviceName,
                String transportLabel,
                String peerLabel,
                String latestCallDisplay,
                String latestCallDate,
                long lastSendWallMs) {
            this.running = running;
            this.batteryPct = batteryPct;
            this.signalBars = signalBars;
            this.charging = charging;
            this.deviceName = deviceName;
            this.transportLabel = transportLabel;
            this.peerLabel = peerLabel;
            this.latestCallDisplay = latestCallDisplay;
            this.latestCallDate = latestCallDate;
            this.lastSendWallMs = lastSendWallMs;
        }
    }

    private static volatile boolean sRunning = false;
    private static volatile int sBatPct = -1;
    private static volatile int sSigBars = -1;
    private static volatile boolean sCharging = false;
    private static volatile String sDeviceName = "";
    private static volatile String sTransportLabel = "Stopped";
    private static volatile String sPeerLabel = "";
    private static volatile String sCallDisplay = "";
    private static volatile String sCallDate = "";
    private static volatile int sCallType = 0;
    private static volatile long sLastSendWallMs = 0L;
    private static volatile UiListener sUiListener;

    public static void setUiListener(UiListener l) {
        sUiListener = l;
    }

    public static boolean isRunning() {
        return sRunning;
    }

    public static Status getStatus() {
        return new Status(
                sRunning,
                sBatPct,
                sSigBars,
                sCharging,
                sDeviceName,
                sTransportLabel,
                sPeerLabel,
                sCallDisplay,
                sCallDate,
                sLastSendWallMs);
    }

    public static void startCompat(Context ctx) {
        Intent i = new Intent(ctx.getApplicationContext(), BridgeService.class);
        i.setAction(ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.getApplicationContext().startForegroundService(i);
            } else {
                ctx.getApplicationContext().startService(i);
            }
        } catch (Throwable ignored) {}
    }

    public static void stopCompat(Context ctx) {
        Intent i = new Intent(ctx.getApplicationContext(), BridgeService.class);
        i.setAction(ACTION_STOP);
        try {
            ctx.getApplicationContext().startService(i);
        } catch (Throwable ignored) {}
    }

    public static void sendNowCompat(Context ctx) {
        if (!sRunning) return;
        Intent i = new Intent(ctx.getApplicationContext(), BridgeService.class);
        i.setAction(ACTION_SEND_NOW);
        try {
            ctx.getApplicationContext().startService(i);
        } catch (Throwable ignored) {}
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExec = Executors.newSingleThreadExecutor();
    private TelemetryReader telemetry;

    private volatile boolean active = false;
    private volatile DatagramSocket pingSocket;
    private volatile InetAddress lastCarIp;
    private volatile long lastCarPingElapsedMs = 0L;

    private volatile BluetoothServerSocket btServerSocket;
    private volatile BluetoothSocket activeSppClient;
    private volatile OutputStream activeSppOut;
    private volatile String activeSppPeerName = "";

    private final Runnable debouncedPushRunnable = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            ioExec.execute(() -> transmitCurrentTelemetry(false));
        }
    };

    private final Runnable heartbeatRunnable = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            ioExec.execute(() -> {
                if (telemetry != null) {
                    telemetry.refreshAllNow();
                }
                transmitCurrentTelemetry(false);
            });
            mainHandler.postDelayed(this, HEARTBEAT_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        ensureNotificationChannel();
        telemetry = new TelemetryReader(this, () -> {
            mainHandler.removeCallbacks(debouncedPushRunnable);
            mainHandler.postDelayed(debouncedPushRunnable, 450L);
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String act = (intent != null) ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(act)) {
            BridgeProtocol.setBridgeEnabled(this, false);
            stopBridgeInternal();
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!active) {
            BridgeProtocol.setBridgeEnabled(this, true);
            startForegroundSafe();
            startBridgeInternal();
        } else if (ACTION_SEND_NOW.equals(act)) {
            ioExec.execute(() -> {
                if (telemetry != null) telemetry.refreshAllNow();
                transmitCurrentTelemetry(true);
            });
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        stopBridgeInternal();
        ioExec.shutdownNow();
        super.onDestroy();
    }

    private void startBridgeInternal() {
        active = true;
        sRunning = true;
        telemetry.start(ioExec);
        syncStaticTelemetryFields();

        Thread udpResponder = new Thread(this::runUdpPingResponderLoop, "DriveOS-PhoneUDP");
        udpResponder.setDaemon(true);
        udpResponder.start();

        Thread sppServer = new Thread(this::runBtSppServerLoop, "DriveOS-PhoneSPP");
        sppServer.setDaemon(true);
        sppServer.start();

        ioExec.execute(() -> transmitCurrentTelemetry(true));
        mainHandler.removeCallbacks(heartbeatRunnable);
        mainHandler.postDelayed(heartbeatRunnable, HEARTBEAT_MS);
        notifyUiAndNotification();
    }

    private void stopBridgeInternal() {
        active = false;
        sRunning = false;
        sTransportLabel = "Stopped";
        sPeerLabel = "";
        mainHandler.removeCallbacks(debouncedPushRunnable);
        mainHandler.removeCallbacks(heartbeatRunnable);
        if (telemetry != null) {
            telemetry.stop();
        }
        DatagramSocket ps = pingSocket;
        pingSocket = null;
        if (ps != null) {
            try { ps.close(); } catch (Throwable ignored) {}
        }
        final InetAddress peerToNotify = lastCarIp;
        final BluetoothSocket sppClientToClose = activeSppClient;
        final OutputStream sppOutToNotify = activeSppOut;
        activeSppOut = null;
        activeSppPeerName = "";
        activeSppClient = null;
        if (peerToNotify != null || sppOutToNotify != null) {
            Thread byeThread = new Thread(() -> sendByePacket(peerToNotify, sppOutToNotify, sppClientToClose), "DriveOS-Bye");
            byeThread.setDaemon(true);
            byeThread.start();
        } else if (sppClientToClose != null) {
            try { sppClientToClose.close(); } catch (Throwable ignored) {}
        }
        BluetoothServerSocket ss = btServerSocket;
        btServerSocket = null;
        if (ss != null) {
            try { ss.close(); } catch (Throwable ignored) {}
        }
        try {
            stopForeground(true);
        } catch (Throwable ignored) {}
        notifyUiOnly();
    }

    private void runUdpPingResponderLoop() {
        byte[] buf = new byte[128];
        while (active) {
            DatagramSocket sock = null;
            try {
                sock = new DatagramSocket(null);
                sock.setReuseAddress(true);
                sock.setBroadcast(true);
                sock.setSoTimeout(3000);
                sock.bind(new InetSocketAddress(BridgeProtocol.UDP_PHONE_PING_PORT));
                pingSocket = sock;

                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                while (active) {
                    try {
                        pkt.setLength(buf.length);
                        sock.receive(pkt);
                        if (pkt.getLength() <= 0) continue;
                        String msg = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.UTF_8).trim();
                        if (msg.startsWith(BridgeProtocol.PING_PREFIX)) {
                            lastCarIp = pkt.getAddress();
                            lastCarPingElapsedMs = SystemClock.elapsedRealtime();
                            ioExec.execute(() -> {
                                if (telemetry != null) telemetry.refreshAllNow();
                                transmitCurrentTelemetry(true);
                            });
                        }
                    } catch (SocketTimeoutException ignored) {
                        // Normal wake cycle
                    }
                }
            } catch (Throwable ignored) {
                if (active) SystemClock.sleep(3000L);
            } finally {
                if (pingSocket == sock) pingSocket = null;
                if (sock != null) {
                    try { sock.close(); } catch (Throwable ignored) {}
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private void runBtSppServerLoop() {
        while (active) {
            BluetoothServerSocket server = null;
            try {
                if (!hasBluetoothConnectPermission()) {
                    SystemClock.sleep(5000L);
                    continue;
                }
                BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                if (adapter == null || !adapter.isEnabled()) {
                    SystemClock.sleep(5000L);
                    continue;
                }
                server = adapter.listenUsingInsecureRfcommWithServiceRecord(
                        BridgeProtocol.SPP_SERVICE_NAME,
                        BridgeProtocol.SPP_UUID);
                btServerSocket = server;

                while (active) {
                    BluetoothSocket client = server.accept();
                    if (client == null) continue;
                    closeActiveSppClient();
                    activeSppClient = client;
                    activeSppOut = client.getOutputStream();
                    try {
                        String remote = (client.getRemoteDevice() != null && client.getRemoteDevice().getName() != null)
                                ? client.getRemoteDevice().getName().trim()
                                : "Car Stereo";
                        activeSppPeerName = remote.isEmpty() ? "Car Stereo" : remote;
                    } catch (Throwable ignored) {
                        activeSppPeerName = "Car Stereo";
                    }

                    // Immediately push fresh telemetry over newly accepted BT SPP link
                    ioExec.execute(() -> {
                        if (telemetry != null) telemetry.refreshAllNow();
                        transmitCurrentTelemetry(true);
                    });

                    // Hold read loop until remote side closes SPP link
                    try {
                        InputStream in = client.getInputStream();
                        byte[] drain = new byte[64];
                        while (active && in.read(drain) >= 0) {
                            // Ignore incoming keepalive bytes
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        closeActiveSppClient();
                        updateTransportLabels();
                        notifyUiAndNotification();
                    }
                }
            } catch (Throwable ignored) {
                if (active) SystemClock.sleep(5000L);
            } finally {
                if (btServerSocket == server) btServerSocket = null;
                if (server != null) {
                    try { server.close(); } catch (Throwable ignored) {}
                }
            }
        }
    }

    private void sendByePacket(InetAddress peer, OutputStream sppOut, BluetoothSocket sppClient) {
        byte[] payload = BridgeProtocol.BYE_PAYLOAD.getBytes(StandardCharsets.UTF_8);
        DatagramSocket udp = null;
        try {
            udp = new DatagramSocket();
            udp.setBroadcast(true);
            if (peer != null) {
                try {
                    udp.send(new DatagramPacket(payload, payload.length, peer, BridgeProtocol.UDP_CAR_RX_PORT));
                } catch (Throwable ignored) {}
            }
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (nif == null || !nif.isUp() || nif.isLoopback()) continue;
                for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    InetAddress bcast = ia.getBroadcast();
                    if (bcast != null) {
                        try {
                            udp.send(new DatagramPacket(payload, payload.length, bcast, BridgeProtocol.UDP_CAR_RX_PORT));
                        } catch (Throwable ignored) {}
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (udp != null) {
                try { udp.close(); } catch (Throwable ignored) {}
            }
        }
        if (sppOut != null) {
            try {
                sppOut.write(payload);
                sppOut.flush();
            } catch (Throwable ignored) {}
        }
        if (sppClient != null) {
            try { sppClient.close(); } catch (Throwable ignored) {}
        }
    }

    private void closeActiveSppClient() {
        activeSppOut = null;
        activeSppPeerName = "";
        BluetoothSocket c = activeSppClient;
        activeSppClient = null;
        if (c != null) {
            try { c.close(); } catch (Throwable ignored) {}
        }
    }

    private void transmitCurrentTelemetry(boolean manualOrPing) {
        if (!active || telemetry == null) return;
        syncStaticTelemetryFields();

        String line = BridgeProtocol.formatTelemetryLine(
                sBatPct,
                sSigBars,
                sCharging,
                sDeviceName,
                sCallDisplay,
                sCallDate,
                sCallType);
        byte[] payload = line.getBytes(StandardCharsets.UTF_8);

        boolean sentAny = false;
        long now = SystemClock.elapsedRealtime();

        // 1. Direct unicast to discovered DriveOS head unit IP + subnet broadcasts (Hotspot / Wi-Fi / USB tether)
        DatagramSocket udp = null;
        try {
            udp = new DatagramSocket();
            udp.setBroadcast(true);

            InetAddress peer = lastCarIp;
            if (peer != null && (now - lastCarPingElapsedMs) <= CAR_PEER_TTL_MS) {
                try {
                    udp.send(new DatagramPacket(payload, payload.length, peer, BridgeProtocol.UDP_CAR_RX_PORT));
                    sentAny = true;
                } catch (Throwable ignored) {}
            }

            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (nif == null || !nif.isUp() || nif.isLoopback()) continue;
                for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    InetAddress bcast = ia.getBroadcast();
                    if (bcast != null) {
                        try {
                            udp.send(new DatagramPacket(payload, payload.length, bcast, BridgeProtocol.UDP_CAR_RX_PORT));
                            sentAny = true;
                        } catch (Throwable ignored) {}
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (udp != null) {
                try { udp.close(); } catch (Throwable ignored) {}
            }
        }

        // 2. Active Bluetooth SPP client link (works even when Hotspot is OFF!)
        OutputStream spp = activeSppOut;
        if (spp != null) {
            try {
                spp.write(payload);
                spp.flush();
                sentAny = true;
            } catch (Throwable ignored) {
                closeActiveSppClient();
            }
        }

        if (sentAny || manualOrPing) {
            sLastSendWallMs = System.currentTimeMillis();
        }
        updateTransportLabels();
        notifyUiAndNotification();
    }

    private void syncStaticTelemetryFields() {
        if (telemetry == null) return;
        sBatPct = telemetry.getBatteryPct();
        sSigBars = telemetry.getSignalBars();
        sCharging = telemetry.isCharging();
        sDeviceName = telemetry.getDeviceName();
        sCallDisplay = telemetry.getLatestCallDisplay();
        sCallDate = telemetry.getLatestCallDate();
        sCallType = telemetry.getLatestCallType();
    }

    private void updateTransportLabels() {
        long now = SystemClock.elapsedRealtime();
        boolean hasWifiPeer = (lastCarIp != null && (now - lastCarPingElapsedMs) <= CAR_PEER_TTL_MS);
        boolean hasSpp = (activeSppOut != null);
        if (hasWifiPeer && hasSpp) {
            sTransportLabel = "Connected (Wi-Fi + BT SPP)";
            sPeerLabel = lastCarIp.getHostAddress();
        } else if (hasWifiPeer) {
            sTransportLabel = "Connected (Wi-Fi)";
            sPeerLabel = lastCarIp.getHostAddress();
        } else if (hasSpp) {
            sTransportLabel = "Connected (BT SPP)";
            sPeerLabel = activeSppPeerName;
        } else {
            sTransportLabel = "Waiting for DriveOS";
            sPeerLabel = "Hotspot / Wi-Fi / BT SPP ready";
        }
    }

    private boolean hasBluetoothConnectPermission() {
        return Build.VERSION.SDK_INT < 31
                || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    private void ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) {
                    NotificationChannel ch = new NotificationChannel(
                            CHANNEL_ID,
                            "DriveOS Bridge",
                            NotificationManager.IMPORTANCE_LOW);
                    ch.setShowBadge(false);
                    ch.setSound(null, null);
                    ch.enableVibration(false);
                    nm.createNotificationChannel(ch);
                }
            } catch (Throwable ignored) {}
        }
    }

    @SuppressWarnings("deprecation")
    private Notification buildNotification() {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent, piFlags);

        String batText = (sBatPct >= 0) ? (sBatPct + "%" + (sCharging ? " (Charging)" : "")) : "--%";
        String sigText = (sSigBars >= 0) ? (sSigBars + "/4 bars") : "--";
        String content = batText + "  |  Signal " + sigText + "  |  " + sTransportLabel;

        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_stat_bridge)
                .setContentTitle("DriveOS Bridge")
                .setContentText(content)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        return b.build();
    }

    private void startForegroundSafe() {
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
                return;
            } catch (SecurityException ignored) {
                try {
                    startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                    return;
                } catch (Throwable ignored2) {}
            }
        }
        try {
            startForeground(NOTIF_ID, n);
        } catch (Throwable ignored) {}
    }

    private void notifyUiAndNotification() {
        mainHandler.post(() -> {
            if (active) {
                try {
                    NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                    if (nm != null) {
                        nm.notify(NOTIF_ID, buildNotification());
                    }
                } catch (Throwable ignored) {}
            }
            UiListener l = sUiListener;
            if (l != null) l.onBridgeStateUpdated();
        });
    }

    private void notifyUiOnly() {
        mainHandler.post(() -> {
            UiListener l = sUiListener;
            if (l != null) l.onBridgeStateUpdated();
        });
    }
}
