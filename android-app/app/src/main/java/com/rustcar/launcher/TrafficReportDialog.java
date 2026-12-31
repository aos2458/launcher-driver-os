package com.rustcar.launcher;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * Driver-OS Pioneer Smoked-Glass Traffic Reporting & Live Traffic Intelligence Modal (beta gmap 8).
 * - Matches Driver-OS Settings Cockpit & MapSearchDialog 1:1 (smoked sapphire glass + cyan rim)
 * - Displays Google Live Traffic color legend + 1-tap Live Traffic Layer toggle
 * - Big 2x3 automotive 1-tap incident cards (Jam, Crash, Police/Camera, Roadwork, Hazard, Flood)
 * - Lists nearby active incidents with live distance + 1-tap Confirm ("ยังอยู่") / Dismiss ("เคลียร์แล้ว")
 */
public final class TrafficReportDialog {

    public interface Callback {
        void onIncidentReported(int incidentType);
        void onToggleLiveTraffic();
        void onIncidentsMutated();
    }

    private static final String[][] REPORT_CARDS = {
            {"รถติด / ชะลอตัว", "จราจรหนาแน่น", "JAM"},
            {"อุบัติเหตุ", "ชนกัน / กีดขวาง", "CRASH"},
            {"ด่านตรวจ / กล้อง", "จุดตรวจ / ความเร็ว", "POLICE"},
            {"ก่อสร้าง / ซ่อมทาง", "ปิดเลน / เบี่ยงทาง", "WORK"},
            {"รถเสีย / สิ่งกีดขวาง", "จอดเสีย / วัตถุบนทาง", "HAZARD"},
            {"น้ำท่วม / ถนนลื่น", "น้ำขัง / ฝนหนัก", "FLOOD"}
    };

    private TrafficReportDialog() {}

    public static Dialog show(
            final Activity activity,
            final TrafficIncidentManager manager,
            final LiveMapTileRenderer mapRenderer,
            final double carLat,
            final double carLon,
            final Callback callback) {
        if (activity == null || activity.isFinishing() || manager == null) return null;

        final float d = Math.max(1f, activity.getResources().getDisplayMetrics().density);
        final Dialog dlg = new Dialog(activity);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(16f * d);
        root.setPadding(pad, Math.round(14f * d), pad, Math.round(14f * d));

        // Translucent Kenwood + Pioneer Smoked-Glass Modal matching Home Launcher Widgets
        GradientDrawable panelBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xDF101824, 0xEA070B12});
        panelBg.setCornerRadius(18f * d);
        panelBg.setStroke(Math.max(1, Math.round(1.25f * d)), 0x52FFFFFF);
        root.setBackground(panelBg);

        // Header Row ("// รายงานสภาพจราจร" + Live Traffic Toggle + Close)
        LinearLayout hdrRow = new LinearLayout(activity);
        hdrRow.setOrientation(LinearLayout.HORIZONTAL);
        hdrRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleTv = new TextView(activity);
        titleTv.setText("// รายงานสภาพจราจร");
        titleTv.setTextColor(0xFFF4F9FF);
        titleTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD_ITALIC));
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        hdrRow.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final boolean[] trafficOn = { mapRenderer != null && mapRenderer.isTrafficLayerActive() };
        final TextView trafficToggleBtn = makePillBtn(
                activity,
                trafficOn[0] ? "Live Traffic: เปิด" : "Live Traffic: ปิด",
                trafficOn[0] ? 0xFF0E6B40 : 0xFF172438,
                trafficOn[0] ? 0xAA4ADE80 : 0x6652C4FF,
                d);
        trafficToggleBtn.setOnClickListener(v -> {
            if (callback != null) {
                callback.onToggleLiveTraffic();
            }
            trafficOn[0] = (mapRenderer != null && mapRenderer.isTrafficLayerActive());
            trafficToggleBtn.setText(trafficOn[0] ? "Live Traffic: เปิด" : "Live Traffic: ปิด");
            stylePillBg(trafficToggleBtn,
                    trafficOn[0] ? 0xFF0E6B40 : 0xFF172438,
                    trafficOn[0] ? 0xAA4ADE80 : 0x6652C4FF,
                    d);
        });
        hdrRow.addView(trafficToggleBtn);

        TextView closeBtn = makePillBtn(activity, "ปิด", 0xFF162133, 0x52FFFFFF, d);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbLp.leftMargin = Math.round(8f * d);
        closeBtn.setOnClickListener(v -> {
            try { dlg.dismiss(); } catch (Throwable ignored) {}
        });
        hdrRow.addView(closeBtn, cbLp);

        root.addView(hdrRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Google Live Traffic Color Legend Strip
        LinearLayout legendRow = new LinearLayout(activity);
        legendRow.setOrientation(LinearLayout.HORIZONTAL);
        legendRow.setGravity(Gravity.CENTER_VERTICAL);
        legendRow.setPadding(Math.round(10f * d), Math.round(7f * d), Math.round(10f * d), Math.round(7f * d));
        GradientDrawable legBg = new GradientDrawable();
        legBg.setColor(0x99081120);
        legBg.setCornerRadius(10f * d);
        legBg.setStroke(Math.max(1, Math.round(1f * d)), 0x3052C4FF);
        legendRow.setBackground(legBg);
        LinearLayout.LayoutParams legLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        legLp.topMargin = Math.round(10f * d);
        legLp.bottomMargin = Math.round(10f * d);

        addLegendChip(activity, legendRow, 0xFF22C55E, "คล่องตัว", d);
        addLegendChip(activity, legendRow, 0xFFF59E0B, "ปานกลาง", d);
        addLegendChip(activity, legendRow, 0xFFEF4444, "ติดขัด", d);
        addLegendChip(activity, legendRow, 0xFF991B1B, "ติดหนัก", d);
        root.addView(legendRow, legLp);

        // Scrollable Body: 2x3 Big 1-Tap Incident Report Cards + Active Nearby Reports
        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        int gridGap = Math.round(8f * d);
        for (int row = 0; row < 2; row++) {
            LinearLayout rLay = new LinearLayout(activity);
            rLay.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < 3; col++) {
                final int typeIdx = row * 3 + col;
                LinearLayout card = buildIncidentCard(activity, typeIdx, d);
                card.setOnClickListener(v -> {
                    if (callback != null) {
                        callback.onIncidentReported(typeIdx);
                    }
                    try { dlg.dismiss(); } catch (Throwable ignored) {}
                });
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (col > 0) clp.leftMargin = gridGap;
                rLay.addView(card, clp);
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (row > 0) rlp.topMargin = gridGap;
            body.addView(rLay, rlp);
        }

        // Nearby Active Reports List
        final LinearLayout nearbyBox = new LinearLayout(activity);
        nearbyBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nLp.topMargin = Math.round(12f * d);
        body.addView(nearbyBox, nLp);

        populateNearbyList(activity, nearbyBox, manager, carLat, carLon, d, callback);

        scroll.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dlg.setContentView(root);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenW = activity.getResources().getDisplayMetrics().widthPixels;
            int screenH = activity.getResources().getDisplayMetrics().heightPixels;
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = Math.min(Math.round(screenW * 0.84f), Math.round(780f * d));
            lp.height = Math.min(Math.round(screenH * 0.84f), Math.round(500f * d));
            lp.gravity = Gravity.CENTER;
            w.setAttributes(lp);
        }
        dlg.show();
        return dlg;
    }

    private static LinearLayout buildIncidentCard(Context ctx, int type, float d) {
        int accent = TrafficIncidentManager.colorForType(type);
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        int px = Math.round(12f * d);
        int py = Math.round(11f * d);
        card.setPadding(px, py, px, py);
        card.setMinimumHeight(Math.round(62f * d));

        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF132036, 0xFF0B1322});
        bg.setCornerRadius(13f * d);
        bg.setStroke(Math.max(1, Math.round(1.2f * d)), (accent & 0x00FFFFFF) | 0x88000000);
        card.setBackground(bg);

        LinearLayout topRow = new LinearLayout(ctx);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        View dot = new View(ctx);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(accent);
        dot.setBackground(dotBg);
        int dotSz = Math.round(10f * d);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dotSz, dotSz);
        dlp.rightMargin = Math.round(7f * d);
        topRow.addView(dot, dlp);

        TextView t = new TextView(ctx);
        t.setText(REPORT_CARDS[type][0]);
        t.setTextColor(0xFFF4F9FF);
        t.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        topRow.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(topRow);

        TextView sub = new TextView(ctx);
        sub.setText(REPORT_CARDS[type][1]);
        sub.setTextColor(0xFF9AB4D0);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        sub.setMaxLines(1);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Math.round(3f * d);
        card.addView(sub, slp);

        return card;
    }

    private static void populateNearbyList(
            final Context ctx,
            final LinearLayout container,
            final TrafficIncidentManager manager,
            final double carLat,
            final double carLon,
            final float d,
            final Callback callback) {
        container.removeAllViews();
        List<TrafficIncidentManager.Incident> list = manager.getActiveIncidentsSnapshot();

        TextView hdr = new TextView(ctx);
        hdr.setText(list.isEmpty()
                ? "ยังไม่มีเหตุการณ์ที่รายงานบนเส้นทาง — แตะปุ่มด้านบนเพื่อปักหมุดจุดปัจจุบันทันที"
                : ("รายงานที่กำลังแสดงบนแผนที่ (" + list.size() + ")"));
        hdr.setTextColor(0xFF7EC8F8);
        hdr.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        hdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        hdr.setPadding(Math.round(4f * d), 0, 0, Math.round(6f * d));
        container.addView(hdr);

        float[] distBuf = new float[1];
        long now = System.currentTimeMillis();
        for (int i = 0; i < list.size() && i < 6; i++) {
            final TrafficIncidentManager.Incident inc = list.get(i);
            Location.distanceBetween(carLat, carLon, inc.lat, inc.lon, distBuf);
            long minsAgo = Math.max(0L, (now - inc.createdMs) / 60_000L);
            String ageStr = (minsAgo == 0L) ? "เมื่อสักครู่" : (minsAgo + " นาทีที่แล้ว");

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int rx = Math.round(11f * d);
            int ry = Math.round(8f * d);
            row.setPadding(rx, ry, rx, ry);
            GradientDrawable rbg = new GradientDrawable();
            rbg.setColor(0xFF0E1828);
            rbg.setCornerRadius(11f * d);
            rbg.setStroke(Math.max(1, Math.round(1f * d)), 0x3852C4FF);
            row.setBackground(rbg);

            View dot = new View(ctx);
            GradientDrawable dbg = new GradientDrawable();
            dbg.setShape(GradientDrawable.OVAL);
            dbg.setColor(inc.getAccentColor());
            dot.setBackground(dbg);
            int dsz = Math.round(10f * d);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dsz, dsz);
            dlp.rightMargin = Math.round(9f * d);
            row.addView(dot, dlp);

            LinearLayout txtCol = new LinearLayout(ctx);
            txtCol.setOrientation(LinearLayout.VERTICAL);
            TextView tv1 = new TextView(ctx);
            tv1.setText(inc.getTitleTh());
            tv1.setTextColor(0xFFF0F6FF);
            tv1.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            tv1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            txtCol.addView(tv1);

            TextView tv2 = new TextView(ctx);
            tv2.setText("ห่าง " + NativeRouteManager.formatDistanceTh(distBuf[0])
                    + " · " + ageStr + " · ยืนยัน " + inc.confirms);
            tv2.setTextColor(0xFF8FA8C6);
            tv2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            txtCol.addView(tv2);
            row.addView(txtCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView okBtn = makePillBtn(ctx, "ยังอยู่ ✓", 0xFF134832, 0x884ADE80, d);
            okBtn.setOnClickListener(v -> {
                manager.confirmIncident(inc.id);
                if (callback != null) callback.onIncidentsMutated();
                populateNearbyList(ctx, container, manager, carLat, carLon, d, callback);
            });
            row.addView(okBtn);

            TextView delBtn = makePillBtn(ctx, "เคลียร์ ✕", 0xFF3A1620, 0x88F87171, d);
            LinearLayout.LayoutParams dlbLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlbLp.leftMargin = Math.round(6f * d);
            delBtn.setOnClickListener(v -> {
                manager.dismissIncident(inc.id);
                if (callback != null) callback.onIncidentsMutated();
                populateNearbyList(ctx, container, manager, carLat, carLon, d, callback);
            });
            row.addView(delBtn, dlbLp);

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = Math.round(6f * d);
            container.addView(row, rlp);
        }
    }

    private static void addLegendChip(Context ctx, LinearLayout parent, int color, String label, float d) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER);

        View bar = new View(ctx);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(3f * d);
        bar.setBackground(bg);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(Math.round(16f * d), Math.round(6f * d));
        blp.rightMargin = Math.round(5f * d);
        box.addView(bar, blp);

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(0xFFDCEAF8);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        box.addView(tv);

        parent.addView(box, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    }

    private static TextView makePillBtn(Context ctx, String label, int bgColor, int strokeColor, float d) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Math.round(12f * d), Math.round(7f * d), Math.round(12f * d), Math.round(7f * d));
        stylePillBg(tv, bgColor, strokeColor, d);
        return tv;
    }

    private static void stylePillBg(TextView tv, int bgColor, int strokeColor, float d) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(12f * d);
        bg.setStroke(Math.max(1, Math.round(1.1f * d)), strokeColor);
        tv.setBackground(bg);
    }
}
