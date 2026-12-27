package com.rustcar.phonebridge;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Single-screen companion control UI for DriveOS Car Stereo v1.2.
 * Displays live real Battery %, 4G/5G Signal bars, connection transport, and missing permissions.
 */
public final class MainActivity extends Activity implements BridgeService.UiListener {

    private static final int REQ_PERMS = 1001;

    private static final int COL_BG = 0xFF0D1016;
    private static final int COL_CARD = 0xFF161B24;
    private static final int COL_BORDER = 0xFF263040;
    private static final int COL_ACCENT = 0xFF0EDCF7;
    private static final int COL_TEXT = 0xFFF2F6FA;
    private static final int COL_MUTED = 0xFF8FA0B5;
    private static final int COL_GREEN = 0xFF4ADE80;
    private static final int COL_AMBER = 0xFFFFB74D;
    private static final int COL_RED = 0xFFFF5252;

    private TextView statusPill;
    private TextView phoneNameText;
    private TextView batteryValueText;
    private TextView batterySubText;
    private TextView signalValueText;
    private TextView signalSubText;
    private TextView linkDetailText;
    private Button toggleBtn;
    private Button syncNowBtn;
    private Switch autoStartSwitch;
    private LinearLayout permCard;
    private Button grantPermsBtn;
    private Button batteryOptBtn;
    private TextView otaStatusText;
    private Button otaActionBtn;
    private GitHubOtaUpdater otaUpdater;

    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        otaUpdater = new GitHubOtaUpdater(this, (st, prog, curVer, latVer, msg) ->
                runOnUiThread(this::renderOtaState));
        buildUi();
        BridgeService.setUiListener(this);
        if (BridgeProtocol.isBridgeEnabled(this) && !BridgeService.isRunning()) {
            BridgeService.startCompat(this);
        }
        renderState();
        renderOtaState();
        otaUpdater.checkQuietlyIfDue();
    }

    @Override
    protected void onResume() {
        super.onResume();
        BridgeService.setUiListener(this);
        renderState();
        renderOtaState();
        if (otaUpdater != null) {
            otaUpdater.onActivityResumed(this);
        }
    }

    @Override
    protected void onPause() {
        BridgeService.setUiListener(null);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (otaUpdater != null) {
            otaUpdater.destroy();
        }
        super.onDestroy();
    }

    @Override
    public void onBridgeStateUpdated() {
        renderState();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMS && BridgeService.isRunning()) {
            BridgeService.sendNowCompat(this);
        }
        renderState();
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(COL_BG);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(28));
        scroll.addView(root, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        // 1. Header Row: Brand title + live connection state pill
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText("DriveOS Bridge");
        title.setTextColor(COL_TEXT);
        title.setTextSize(22f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleBox.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Phone Telemetry Companion  v" + otaUpdater.getCurrentVersionDisplay());
        sub.setTextColor(COL_MUTED);
        sub.setTextSize(13f);
        titleBox.addView(sub);

        header.addView(titleBox, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        statusPill = new TextView(this);
        statusPill.setTextSize(12f);
        statusPill.setTypeface(Typeface.DEFAULT_BOLD);
        statusPill.setPadding(dp(12), dp(6), dp(12), dp(6));
        header.addView(statusPill);
        root.addView(header);

        // 2. Live Telemetry Card (Real values sent to Car Stereo)
        LinearLayout teleCard = makeCard();
        LinearLayout.LayoutParams teleLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        teleLp.topMargin = dp(20);
        root.addView(teleCard, teleLp);

        phoneNameText = new TextView(this);
        phoneNameText.setTextColor(COL_TEXT);
        phoneNameText.setTextSize(17f);
        phoneNameText.setTypeface(Typeface.DEFAULT_BOLD);
        teleCard.addView(phoneNameText);

        LinearLayout metricsRow = new LinearLayout(this);
        metricsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams mrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mrLp.topMargin = dp(16);
        teleCard.addView(metricsRow, mrLp);

        // Battery Column
        LinearLayout batCol = new LinearLayout(this);
        batCol.setOrientation(LinearLayout.VERTICAL);
        TextView batLbl = new TextView(this);
        batLbl.setText("BATTERY");
        batLbl.setTextColor(COL_MUTED);
        batLbl.setTextSize(11f);
        batCol.addView(batLbl);

        batteryValueText = new TextView(this);
        batteryValueText.setTextSize(30f);
        batteryValueText.setTypeface(Typeface.DEFAULT_BOLD);
        batteryValueText.setTextColor(COL_TEXT);
        batCol.addView(batteryValueText);

        batterySubText = new TextView(this);
        batterySubText.setTextColor(COL_MUTED);
        batterySubText.setTextSize(12f);
        batCol.addView(batterySubText);
        metricsRow.addView(batCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // Cellular Signal Column
        LinearLayout sigCol = new LinearLayout(this);
        sigCol.setOrientation(LinearLayout.VERTICAL);
        TextView sigLbl = new TextView(this);
        sigLbl.setText("CELLULAR SIGNAL");
        sigLbl.setTextColor(COL_MUTED);
        sigLbl.setTextSize(11f);
        sigCol.addView(sigLbl);

        signalValueText = new TextView(this);
        signalValueText.setTextSize(30f);
        signalValueText.setTypeface(Typeface.DEFAULT_BOLD);
        signalValueText.setTextColor(COL_TEXT);
        sigCol.addView(signalValueText);

        signalSubText = new TextView(this);
        signalSubText.setTextColor(COL_MUTED);
        signalSubText.setTextSize(12f);
        sigCol.addView(signalSubText);
        metricsRow.addView(sigCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        View divider = new View(this);
        divider.setBackgroundColor(COL_BORDER);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        divLp.topMargin = dp(16);
        divLp.bottomMargin = dp(12);
        teleCard.addView(divider, divLp);

        linkDetailText = new TextView(this);
        linkDetailText.setTextColor(COL_MUTED);
        linkDetailText.setTextSize(13f);
        teleCard.addView(linkDetailText);

        // 3. Primary Controls (Start/Stop + Send Now)
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(16);
        root.addView(btnRow, brLp);

        toggleBtn = new Button(this);
        toggleBtn.setAllCaps(false);
        toggleBtn.setTextSize(15f);
        toggleBtn.setTypeface(Typeface.DEFAULT_BOLD);
        toggleBtn.setMinHeight(dp(50));
        toggleBtn.setOnClickListener(v -> {
            if (BridgeService.isRunning()) {
                BridgeService.stopCompat(this);
            } else {
                requestMissingPermissionsIfNeeded();
                BridgeService.startCompat(this);
            }
            toggleBtn.postDelayed(this::renderState, 200L);
        });
        btnRow.addView(toggleBtn, new LinearLayout.LayoutParams(0, dp(52), 1.4f));

        syncNowBtn = new Button(this);
        syncNowBtn.setText("Sync Now");
        syncNowBtn.setAllCaps(false);
        syncNowBtn.setTextSize(14f);
        syncNowBtn.setTextColor(COL_TEXT);
        syncNowBtn.setBackground(makeRoundedBg(COL_CARD, COL_BORDER, 10));
        syncNowBtn.setOnClickListener(v -> BridgeService.sendNowCompat(this));
        LinearLayout.LayoutParams snLp = new LinearLayout.LayoutParams(0, dp(52), 0.9f);
        snLp.leftMargin = dp(10);
        btnRow.addView(syncNowBtn, snLp);

        // 4. Auto-start Card
        LinearLayout autoCard = makeCard();
        LinearLayout.LayoutParams acLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        acLp.topMargin = dp(14);
        root.addView(autoCard, acLp);

        LinearLayout swRow = new LinearLayout(this);
        swRow.setOrientation(LinearLayout.HORIZONTAL);
        swRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView swTxt = new TextView(this);
        swTxt.setText("Auto-start on boot & car Bluetooth");
        swTxt.setTextColor(COL_TEXT);
        swTxt.setTextSize(14f);
        swRow.addView(swTxt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        autoStartSwitch = new Switch(this);
        autoStartSwitch.setChecked(BridgeProtocol.isAutoStartEnabled(this));
        autoStartSwitch.setOnCheckedChangeListener((btn, checked) -> BridgeProtocol.setAutoStartEnabled(this, checked));
        swRow.addView(autoStartSwitch);
        autoCard.addView(swRow);

        // 4.5 Software Update (GitHub OTA) Card
        LinearLayout otaCard = makeCard();
        LinearLayout.LayoutParams otaLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        otaLp.topMargin = dp(14);
        root.addView(otaCard, otaLp);

        TextView otaTitle = new TextView(this);
        otaTitle.setText("Software Update (GitHub OTA)");
        otaTitle.setTextColor(COL_TEXT);
        otaTitle.setTextSize(14f);
        otaTitle.setTypeface(Typeface.DEFAULT_BOLD);
        otaCard.addView(otaTitle);

        otaStatusText = new TextView(this);
        otaStatusText.setTextColor(COL_MUTED);
        otaStatusText.setTextSize(12.5f);
        LinearLayout.LayoutParams osLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        osLp.topMargin = dp(4);
        otaCard.addView(otaStatusText, osLp);

        otaActionBtn = new Button(this);
        otaActionBtn.setAllCaps(false);
        otaActionBtn.setTextSize(14f);
        otaActionBtn.setTypeface(Typeface.DEFAULT_BOLD);
        otaActionBtn.setOnClickListener(v -> {
            if (otaUpdater != null) {
                otaUpdater.onUserTrigger(this);
            }
        });
        LinearLayout.LayoutParams obLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        obLp.topMargin = dp(10);
        otaCard.addView(otaActionBtn, obLp);

        // 5. Missing Permissions / Background Reliability Card (auto-hides once all granted)
        permCard = makeCard();
        LinearLayout.LayoutParams pcLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pcLp.topMargin = dp(14);
        root.addView(permCard, pcLp);

        TextView permTitle = new TextView(this);
        permTitle.setText("Permissions Needed for Full Accuracy");
        permTitle.setTextColor(COL_AMBER);
        permTitle.setTextSize(14f);
        permTitle.setTypeface(Typeface.DEFAULT_BOLD);
        permCard.addView(permTitle);

        grantPermsBtn = new Button(this);
        grantPermsBtn.setText("Allow Signal, Bluetooth & Call Log Permissions");
        grantPermsBtn.setAllCaps(false);
        grantPermsBtn.setTextColor(COL_TEXT);
        grantPermsBtn.setBackground(makeRoundedBg(0xFF1F2A3A, COL_BORDER, 8));
        grantPermsBtn.setOnClickListener(v -> requestMissingPermissionsIfNeeded());
        LinearLayout.LayoutParams gpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        gpLp.topMargin = dp(10);
        permCard.addView(grantPermsBtn, gpLp);

        batteryOptBtn = new Button(this);
        batteryOptBtn.setText("Allow Background Running (Battery Unrestricted)");
        batteryOptBtn.setAllCaps(false);
        batteryOptBtn.setTextColor(COL_TEXT);
        batteryOptBtn.setBackground(makeRoundedBg(0xFF1F2A3A, COL_BORDER, 8));
        batteryOptBtn.setOnClickListener(v -> openBatteryOptimizationExemption());
        LinearLayout.LayoutParams boLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        boLp.topMargin = dp(8);
        permCard.addView(batteryOptBtn, boLp);

        // 6. Concise Setup Note (Thai + English)
        TextView note = new TextView(this);
        note.setText("โหมดประหยัดพลังงาน: เปิด Start Bridge ทิ้งไว้ได้ตลอด แอพจะหลับใช้ไฟเกือบ 0% เมื่ออยู่นอกรถ และจะตื่นซิงค์แบต สัญญาณ และสายล่าสุดเข้าจอ DriveOS อัตโนมัติทันทีเมื่อขึ้นรถ (แนะนำเปิด Battery Unrestricted เพื่อไม่ให้ระบบปิดแอพ)");
        note.setTextColor(COL_MUTED);
        note.setTextSize(13f);
        note.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        nLp.topMargin = dp(18);
        root.addView(note, nLp);

        setContentView(scroll);
    }

    private void renderState() {
        BridgeService.Status st = BridgeService.getStatus();

        boolean connected = st.running && st.transportLabel.startsWith("Connected");
        statusPill.setText(st.running ? st.transportLabel : "Stopped");
        if (connected) {
            statusPill.setTextColor(0xFF06161C);
            statusPill.setBackground(makeRoundedBg(COL_ACCENT, COL_ACCENT, 16));
        } else if (st.running) {
            statusPill.setTextColor(COL_TEXT);
            statusPill.setBackground(makeRoundedBg(0xFF1E293B, COL_BORDER, 16));
        } else {
            statusPill.setTextColor(COL_MUTED);
            statusPill.setBackground(makeRoundedBg(COL_CARD, COL_BORDER, 16));
        }

        phoneNameText.setText(st.deviceName.isEmpty() ? Build.MODEL : st.deviceName);

        if (st.running && st.batteryPct >= 0) {
            batteryValueText.setText(st.batteryPct + "%");
            int batCol = (st.batteryPct <= 20) ? COL_RED : (st.batteryPct <= 40 ? COL_AMBER : COL_GREEN);
            batteryValueText.setTextColor(batCol);
            batterySubText.setText(st.charging ? "Charging" : "On Battery");
        } else {
            batteryValueText.setText("--%");
            batteryValueText.setTextColor(COL_MUTED);
            batterySubText.setText(st.running ? "Reading..." : "Bridge stopped");
        }

        if (st.running && st.signalBars >= 0) {
            signalValueText.setText(st.signalBars + " / 4");
            signalValueText.setTextColor(st.signalBars == 0 ? COL_RED : COL_TEXT);
            signalSubText.setText(st.signalBars == 0 ? "No Service" : "Active Cellular");
        } else {
            signalValueText.setText("-- / 4");
            signalValueText.setTextColor(COL_MUTED);
            signalSubText.setText(hasPhonePerm() ? (st.running ? "Waiting for signal" : "Bridge stopped") : "Needs Phone permission");
        }

        if (!st.running) {
            linkDetailText.setText("Tap Start Bridge to begin sharing battery, cellular signal & latest call with DriveOS.");
        } else {
            String lastTime = (st.lastSendWallMs > 0L) ? timeFmt.format(new Date(st.lastSendWallMs)) : "--:--:--";
            String peer = st.peerLabel.isEmpty() ? "Scanning LAN / Hotspot / BT SPP" : st.peerLabel;
            String callInfo = st.latestCallDisplay.isEmpty()
                    ? ""
                    : ("\nLatest Call: " + st.latestCallDisplay + (st.latestCallDate.isEmpty() ? "" : (" (" + st.latestCallDate + ")")));
            linkDetailText.setText("Target: " + peer + "   |   Last sync: " + lastTime + callInfo);
        }

        if (st.running) {
            toggleBtn.setText("Stop Bridge");
            toggleBtn.setTextColor(COL_TEXT);
            toggleBtn.setBackground(makeRoundedBg(0xFF2B1B1F, 0xFF6B2D36, 10));
            syncNowBtn.setEnabled(true);
            syncNowBtn.setAlpha(1f);
        } else {
            toggleBtn.setText("Start Bridge");
            toggleBtn.setTextColor(0xFF06161C);
            toggleBtn.setBackground(makeRoundedBg(COL_ACCENT, COL_ACCENT, 10));
            syncNowBtn.setEnabled(false);
            syncNowBtn.setAlpha(0.45f);
        }

        boolean missingPerms = !getMissingPermissions().isEmpty();
        boolean missingBatOpt = !isIgnoringBatteryOptimizations();
        grantPermsBtn.setVisibility(missingPerms ? View.VISIBLE : View.GONE);
        batteryOptBtn.setVisibility(missingBatOpt ? View.VISIBLE : View.GONE);
        permCard.setVisibility((missingPerms || missingBatOpt) ? View.VISIBLE : View.GONE);
    }

    private void renderOtaState() {
        if (otaUpdater == null || otaStatusText == null || otaActionBtn == null) return;
        int st = otaUpdater.getStatus();
        int prog = otaUpdater.getProgress();
        String lat = otaUpdater.getLatestVersion();
        String msg = otaUpdater.getStatusMessage();

        otaStatusText.setText(msg);
        boolean highlight = (st == GitHubOtaUpdater.STATUS_AVAILABLE
                || st == GitHubOtaUpdater.STATUS_READY_TO_INSTALL);
        boolean busy = (st == GitHubOtaUpdater.STATUS_CHECKING
                || st == GitHubOtaUpdater.STATUS_DOWNLOADING);
        boolean err = (st == GitHubOtaUpdater.STATUS_ERROR);

        otaStatusText.setTextColor(err ? COL_RED : (highlight ? COL_ACCENT : COL_MUTED));
        otaActionBtn.setEnabled(!busy);
        otaActionBtn.setAlpha(busy ? 0.7f : 1f);

        if (st == GitHubOtaUpdater.STATUS_CHECKING) {
            otaActionBtn.setText("Checking GitHub...");
            otaActionBtn.setTextColor(COL_TEXT);
            otaActionBtn.setBackground(makeRoundedBg(0xFF1F2A3A, COL_BORDER, 8));
        } else if (st == GitHubOtaUpdater.STATUS_AVAILABLE) {
            otaActionBtn.setText(lat.isEmpty() ? "Download & Install Update" : ("Download & Install v" + lat));
            otaActionBtn.setTextColor(0xFF06161C);
            otaActionBtn.setBackground(makeRoundedBg(COL_ACCENT, COL_ACCENT, 8));
        } else if (st == GitHubOtaUpdater.STATUS_DOWNLOADING) {
            otaActionBtn.setText("Downloading... " + prog + "%");
            otaActionBtn.setTextColor(COL_TEXT);
            otaActionBtn.setBackground(makeRoundedBg(0xFF1F2A3A, COL_ACCENT, 8));
        } else if (st == GitHubOtaUpdater.STATUS_READY_TO_INSTALL) {
            otaActionBtn.setText("Install Update Now");
            otaActionBtn.setTextColor(0xFF06161C);
            otaActionBtn.setBackground(makeRoundedBg(COL_ACCENT, COL_ACCENT, 8));
        } else if (st == GitHubOtaUpdater.STATUS_UP_TO_DATE) {
            otaActionBtn.setText("Check for Update");
            otaActionBtn.setTextColor(COL_TEXT);
            otaActionBtn.setBackground(makeRoundedBg(0xFF1F2A3A, COL_BORDER, 8));
        } else if (err) {
            otaActionBtn.setText("Retry Update Check");
            otaActionBtn.setTextColor(COL_TEXT);
            otaActionBtn.setBackground(makeRoundedBg(0xFF2B1B1F, 0xFF6B2D36, 8));
        } else {
            otaActionBtn.setText("Check for Update");
            otaActionBtn.setTextColor(COL_TEXT);
            otaActionBtn.setBackground(makeRoundedBg(0xFF1F2A3A, COL_BORDER, 8));
        }
    }

    private boolean hasPhonePerm() {
        return checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED;
    }

    private List<String> getMissingPermissions() {
        List<String> req = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            req.add(Manifest.permission.READ_PHONE_STATE);
        }
        if (checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            req.add(Manifest.permission.READ_CALL_LOG);
        }
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            req.add(Manifest.permission.READ_CONTACTS);
        }
        if (Build.VERSION.SDK_INT >= 31
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            req.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            req.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        return req;
    }

    private void requestMissingPermissionsIfNeeded() {
        List<String> missing = getMissingPermissions();
        if (!missing.isEmpty()) {
            requestPermissions(missing.toArray(new String[0]), REQ_PERMS);
        }
    }

    private boolean isIgnoringBatteryOptimizations() {
        if (Build.VERSION.SDK_INT < 23) return true;
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable ignored) {
            return true;
        }
    }

    private void openBatteryOptimizationExemption() {
        if (Build.VERSION.SDK_INT < 23) return;
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable ignored) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable ignored2) {}
        }
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.setBackground(makeRoundedBg(COL_CARD, COL_BORDER, 12));
        return card;
    }

    private GradientDrawable makeRoundedBg(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setStroke(dp(1), strokeColor);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
