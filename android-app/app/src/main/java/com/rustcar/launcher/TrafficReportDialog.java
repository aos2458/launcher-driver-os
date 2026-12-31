package com.rustcar.launcher;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.location.Location;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * Kenwood + Pioneer Architectural Smoked-Glass Traffic Report Cockpit (beta gmap 14).
 * - Matches Home Launcher Widgets 1:1 (neutral obsidian smoked glass, 14dp architectural corners,
 *   1px hairline crystal borders, single Pioneer sapphire accent, zero rainbow outline noise).
 * - Custom Canvas-rendered automotive vector glyphs (Jam, Crash, Police/Radar, Roadwork, Hazard, Flood)
 *   seated in recessed smoked-glass icon sockets with slim semantic edge bars.
 * - Live Traffic toggle switch, slim traffic-flow telemetry legend, and nearby incident confirm/clear controls.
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
        int padX = Math.round(18f * d);
        int padY = Math.round(15f * d);
        root.setPadding(padX, padY, padX, padY);
        root.setBackground(makeShellBackground(d));

        // 1. Header Row: Pioneer "//" Sapphire Slash + Title | Live Traffic Toggle | Close
        LinearLayout hdrRow = new LinearLayout(activity);
        hdrRow.setOrientation(LinearLayout.HORIZONTAL);
        hdrRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleTv = new TextView(activity);
        SpannableString titleSpan = new SpannableString("//  รายงานสภาพจราจร");
        titleSpan.setSpan(new ForegroundColorSpan(0xFF38B6FF), 0, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        titleSpan.setSpan(new ForegroundColorSpan(0xFFF6FAFF), 2, titleSpan.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        titleTv.setText(titleSpan);
        titleTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD_ITALIC));
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        hdrRow.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final boolean[] trafficOn = { mapRenderer != null && mapRenderer.isTrafficLayerActive() };
        final LinearLayout trafficSwitch = buildTrafficToggleSwitch(activity, trafficOn[0], d);
        trafficSwitch.setOnClickListener(v -> {
            if (callback != null) {
                callback.onToggleLiveTraffic();
            }
            trafficOn[0] = (mapRenderer != null && mapRenderer.isTrafficLayerActive());
            updateTrafficToggleSwitch(trafficSwitch, trafficOn[0], d);
        });
        hdrRow.addView(trafficSwitch);

        TextView closeBtn = makeActionBtn(activity, "ปิด", false, 0, d);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbLp.leftMargin = Math.round(8f * d);
        closeBtn.setOnClickListener(v -> {
            try { dlg.dismiss(); } catch (Throwable ignored) {}
        });
        hdrRow.addView(closeBtn, cbLp);

        root.addView(hdrRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Etched hairline separator beneath header (matches Home Dock & Settings header divider)
        View hdrDiv = new View(activity);
        GradientDrawable divGrad = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x08FFFFFF, 0x36FFFFFF, 0x08FFFFFF});
        hdrDiv.setBackground(divGrad);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(1f * d)));
        divLp.topMargin = Math.round(11f * d);
        divLp.bottomMargin = Math.round(10f * d);
        root.addView(hdrDiv, divLp);

        // 2. Slim Architectural Traffic Flow Telemetry Strip
        LinearLayout legendRow = new LinearLayout(activity);
        legendRow.setOrientation(LinearLayout.HORIZONTAL);
        legendRow.setGravity(Gravity.CENTER_VERTICAL);
        legendRow.setPadding(Math.round(12f * d), Math.round(7f * d), Math.round(12f * d), Math.round(7f * d));
        GradientDrawable legBg = new GradientDrawable();
        legBg.setColor(0x9E0B0F15);
        legBg.setCornerRadius(10f * d);
        legBg.setStroke(Math.max(1, Math.round(1f * d)), 0x26FFFFFF);
        legendRow.setBackground(legBg);

        TextView legTitle = new TextView(activity);
        legTitle.setText("ระดับจราจร");
        legTitle.setTextColor(0xFF94A3B8);
        legTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        legTitle.setPadding(0, 0, Math.round(10f * d), 0);
        legendRow.addView(legTitle);

        addLegendChip(activity, legendRow, 0xFF22C55E, "คล่องตัว", d);
        addLegendChip(activity, legendRow, 0xFFF59E0B, "ปานกลาง", d);
        addLegendChip(activity, legendRow, 0xFFEF4444, "ติดขัด", d);
        addLegendChip(activity, legendRow, 0xFFB91C1C, "ติดหนัก", d);

        LinearLayout.LayoutParams legLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        legLp.bottomMargin = Math.round(11f * d);
        root.addView(legendRow, legLp);

        // 3. Scrollable Body: 2x3 Architectural Incident Tiles + Nearby Active Reports
        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        int gridGap = Math.round(9f * d);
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
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (col > 0) clp.leftMargin = gridGap;
                rLay.addView(card, clp);
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (row > 0) rlp.topMargin = gridGap;
            body.addView(rLay, rlp);
        }

        // 4. Nearby Active Reports Section
        final LinearLayout nearbyBox = new LinearLayout(activity);
        nearbyBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nLp.topMargin = Math.round(14f * d);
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
            lp.width = Math.min(Math.round(screenW * 0.84f), Math.round(800f * d));
            lp.height = Math.min(Math.round(screenH * 0.84f), Math.round(520f * d));
            lp.gravity = Gravity.CENTER;
            w.setAttributes(lp);
        }
        dlg.show();
        return dlg;
    }

    private static Drawable makeShellBackground(float d) {
        GradientDrawable base = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xEE12161E, 0xF40A0D13, 0xF806080D});
        base.setCornerRadius(14f * d);
        base.setStroke(Math.max(1, Math.round(1.15f * d)), 0x42FFFFFF);

        GradientDrawable topSheen = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x1CFFFFFF, 0x05FFFFFF, 0x00FFFFFF});
        topSheen.setCornerRadius(14f * d);
        return new LayerDrawable(new Drawable[]{base, topSheen});
    }

    private static LinearLayout buildTrafficToggleSwitch(Context ctx, boolean active, float d) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(Math.round(11f * d), Math.round(7f * d), Math.round(11f * d), Math.round(7f * d));
        box.setClickable(true);

        View led = new View(ctx);
        int ledSz = Math.round(7.5f * d);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ledSz, ledSz);
        llp.rightMargin = Math.round(7f * d);
        box.addView(led, llp);

        TextView tv = new TextView(ctx);
        tv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        box.addView(tv);

        updateTrafficToggleSwitch(box, active, d);
        return box;
    }

    private static void updateTrafficToggleSwitch(LinearLayout box, boolean active, float d) {
        View led = box.getChildAt(0);
        TextView tv = (TextView) box.getChildAt(1);

        GradientDrawable ledBg = new GradientDrawable();
        ledBg.setShape(GradientDrawable.OVAL);
        ledBg.setColor(active ? 0xFF34D399 : 0xFF64748B);
        led.setBackground(ledBg);

        tv.setText(active ? "Live Traffic · เปิด" : "Live Traffic · ปิด");
        tv.setTextColor(active ? 0xFFE6FFF4 : 0xFFC8D4E2);

        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                active ? new int[]{0xD80D2B22, 0xE2081B16} : new int[]{0xCC161C25, 0xD80E1219});
        bg.setCornerRadius(10f * d);
        bg.setStroke(Math.max(1, Math.round(1.05f * d)), active ? 0x7A34D399 : 0x32FFFFFF);
        box.setBackground(bg);
    }

    private static LinearLayout buildIncidentCard(Context ctx, int type, float d) {
        int accent = TrafficIncidentManager.colorForType(type);
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setClickable(true);
        card.setMinimumHeight(Math.round(68f * d));
        card.setPadding(Math.round(10f * d), Math.round(10f * d), Math.round(11f * d), Math.round(10f * d));
        card.setBackground(makeInteractiveTileBg(d));

        // Slim semantic left status rail (3dp x 32dp) — functional signal only, zero rainbow outline
        View edgeBar = new View(ctx);
        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(accent);
        barBg.setCornerRadius(2f * d);
        edgeBar.setBackground(barBg);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                Math.max(3, Math.round(3f * d)), Math.round(34f * d));
        elp.rightMargin = Math.round(9f * d);
        card.addView(edgeBar, elp);

        // Recessed dark-glass socket with custom Kenwood+Pioneer vector glyph
        ImageView iconView = new ImageView(ctx);
        int sockSz = Math.round(38f * d);
        int icPad = Math.round(7f * d);
        iconView.setPadding(icPad, icPad, icPad, icPad);
        GradientDrawable sockBg = new GradientDrawable();
        sockBg.setColor(0xB8090C11);
        sockBg.setCornerRadius(9f * d);
        sockBg.setStroke(Math.max(1, Math.round(1f * d)), 0x24FFFFFF);
        iconView.setBackground(sockBg);
        iconView.setImageDrawable(new IncidentGlyphDrawable(type, accent, d));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(sockSz, sockSz);
        ilp.rightMargin = Math.round(10f * d);
        card.addView(iconView, ilp);

        // Clean 2-line automotive typography
        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(ctx);
        t.setText(REPORT_CARDS[type][0]);
        t.setTextColor(0xFFF5F9FF);
        t.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.2f);
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(t);

        TextView sub = new TextView(ctx);
        sub.setText(REPORT_CARDS[type][1]);
        sub.setTextColor(0xFF8F9FB2);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        sub.setMaxLines(1);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Math.round(2f * d);
        textCol.addView(sub, slp);

        card.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return card;
    }

    private static Drawable makeInteractiveTileBg(float d) {
        GradientDrawable normal = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xD4171D26, 0xDF0D1118});
        normal.setCornerRadius(12f * d);
        normal.setStroke(Math.max(1, Math.round(1.05f * d)), 0x2CFFFFFF);

        GradientDrawable pressed = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xE4143254, 0xEC0B1E36});
        pressed.setCornerRadius(12f * d);
        pressed.setStroke(Math.max(1, Math.round(1.25f * d)), 0xCC38B6FF);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[]{}, normal);
        return sld;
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
                ? "ยังไม่มีเหตุการณ์บนเส้นทาง · แตะหมวดด้านบนเพื่อปักหมุดตำแหน่งปัจจุบัน"
                : ("เหตุการณ์บนเส้นทาง (" + list.size() + ")"));
        hdr.setTextColor(list.isEmpty() ? 0xFF8B9BAE : 0xFFCBD8E6);
        hdr.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        hdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        hdr.setPadding(Math.round(2f * d), 0, 0, Math.round(7f * d));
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
            int ry = Math.round(9f * d);
            row.setPadding(rx, ry, rx, ry);

            GradientDrawable rbg = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0xC8131821, 0xD40C1016});
            rbg.setCornerRadius(11f * d);
            rbg.setStroke(Math.max(1, Math.round(1f * d)), 0x26FFFFFF);
            row.setBackground(rbg);

            // Vector glyph socket matching the 2x3 tiles
            ImageView iv = new ImageView(ctx);
            int isz = Math.round(32f * d);
            int ipad = Math.round(6f * d);
            iv.setPadding(ipad, ipad, ipad, ipad);
            GradientDrawable ibg = new GradientDrawable();
            ibg.setColor(0xB4090C11);
            ibg.setCornerRadius(8f * d);
            ibg.setStroke(Math.max(1, Math.round(1f * d)), 0x22FFFFFF);
            iv.setBackground(ibg);
            iv.setImageDrawable(new IncidentGlyphDrawable(inc.type, inc.getAccentColor(), d));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(isz, isz);
            ilp.rightMargin = Math.round(10f * d);
            row.addView(iv, ilp);

            LinearLayout txtCol = new LinearLayout(ctx);
            txtCol.setOrientation(LinearLayout.VERTICAL);
            TextView tv1 = new TextView(ctx);
            tv1.setText(inc.getTitleTh());
            tv1.setTextColor(0xFFF3F8FF);
            tv1.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            tv1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            txtCol.addView(tv1);

            TextView tv2 = new TextView(ctx);
            tv2.setText("ห่าง " + NativeRouteManager.formatDistanceTh(distBuf[0])
                    + " · " + ageStr + " · ยืนยัน " + inc.confirms);
            tv2.setTextColor(0xFF8C9DB2);
            tv2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
            txtCol.addView(tv2);
            row.addView(txtCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView okBtn = makeActionBtn(ctx, "ยังอยู่", true, 0xFF34D399, d);
            okBtn.setOnClickListener(v -> {
                manager.confirmIncident(inc.id);
                if (callback != null) callback.onIncidentsMutated();
                populateNearbyList(ctx, container, manager, carLat, carLon, d, callback);
            });
            row.addView(okBtn);

            TextView delBtn = makeActionBtn(ctx, "เคลียร์", true, 0xFFEF4444, d);
            LinearLayout.LayoutParams dlbLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlbLp.leftMargin = Math.round(7f * d);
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
        bg.setCornerRadius(2f * d);
        bar.setBackground(bg);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(Math.round(16f * d), Math.max(3, Math.round(3.5f * d)));
        blp.rightMargin = Math.round(6f * d);
        box.addView(bar, blp);

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(0xFFD6E0EC);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        box.addView(tv);

        parent.addView(box, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    }

    private static TextView makeActionBtn(Context ctx, String label, boolean semanticAccent, int accentColor, float d) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(semanticAccent ? 0xFFF4F9FF : 0xFFE6EEF8);
        tv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Math.round(13f * d), Math.round(7f * d), Math.round(13f * d), Math.round(7f * d));
        tv.setClickable(true);

        int strokeCol = semanticAccent ? ((accentColor & 0x00FFFFFF) | 0x76000000) : 0x36FFFFFF;
        GradientDrawable normal = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xCC191F29, 0xD80F131A});
        normal.setCornerRadius(10f * d);
        normal.setStroke(Math.max(1, Math.round(1.05f * d)), strokeCol);

        GradientDrawable pressed = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xE0143254, 0xEA0B1E36});
        pressed.setCornerRadius(10f * d);
        pressed.setStroke(Math.max(1, Math.round(1.2f * d)), semanticAccent ? accentColor : 0xFF38B6FF);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[]{}, normal);
        tv.setBackground(sld);
        return tv;
    }

    /**
     * Bespoke Kenwood + Pioneer Automotive Vector Incident Glyphs (zero PNG/XML dependencies).
     */
    private static final class IncidentGlyphDrawable extends Drawable {
        private final int type;
        private final int accent;
        private final float density;
        private final Paint strokeP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF arcRect = new RectF();

        IncidentGlyphDrawable(int type, int accent, float density) {
            this.type = type;
            this.accent = accent;
            this.density = density;
            strokeP.setStyle(Paint.Style.STROKE);
            strokeP.setStrokeCap(Paint.Cap.ROUND);
            strokeP.setStrokeJoin(Paint.Join.ROUND);
            fillP.setStyle(Paint.Style.FILL);
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            float r = Math.min(b.width(), b.height()) * 0.45f;
            if (r < 4f) return;

            float sw = Math.max(1.7f * density, r * 0.17f);
            strokeP.setStrokeWidth(sw);

            switch (type) {
                case TrafficIncidentManager.TYPE_JAM: {
                    // Precision 3-lane staggered congestion bars + lead brake pulse
                    strokeP.setColor(0xFFF2F6FC);
                    c.drawLine(cx - r * 0.85f, cy - r * 0.56f, cx + r * 0.35f, cy - r * 0.56f, strokeP);
                    c.drawLine(cx - r * 0.55f, cy, cx + r * 0.72f, cy, strokeP);
                    c.drawLine(cx - r * 0.85f, cy + r * 0.56f, cx + r * 0.25f, cy + r * 0.56f, strokeP);
                    fillP.setColor(accent);
                    c.drawCircle(cx + r * 0.72f, cy - r * 0.56f, r * 0.17f, fillP);
                    c.drawCircle(cx + r * 0.65f, cy + r * 0.56f, r * 0.17f, fillP);
                    break;
                }
                case TrafficIncidentManager.TYPE_CRASH: {
                    // Automotive impact burst diamond + inner cross
                    strokeP.setColor(0xFFF2F6FC);
                    path.reset();
                    path.moveTo(cx, cy - r * 0.92f);
                    path.lineTo(cx + r * 0.92f, cy);
                    path.lineTo(cx, cy + r * 0.92f);
                    path.lineTo(cx - r * 0.92f, cy);
                    path.close();
                    c.drawPath(path, strokeP);

                    strokeP.setColor(accent);
                    float xr = r * 0.34f;
                    c.drawLine(cx - xr, cy - xr, cx + xr, cy + xr, strokeP);
                    c.drawLine(cx + xr, cy - xr, cx - xr, cy + xr, strokeP);
                    break;
                }
                case TrafficIncidentManager.TYPE_POLICE: {
                    // Precision enforcement shield + optical radar core
                    strokeP.setColor(0xFFF2F6FC);
                    path.reset();
                    path.moveTo(cx, cy - r * 0.92f);
                    path.lineTo(cx + r * 0.80f, cy - r * 0.46f);
                    path.lineTo(cx + r * 0.64f, cy + r * 0.44f);
                    path.lineTo(cx, cy + r * 0.94f);
                    path.lineTo(cx - r * 0.64f, cy + r * 0.44f);
                    path.lineTo(cx - r * 0.80f, cy - r * 0.46f);
                    path.close();
                    c.drawPath(path, strokeP);

                    fillP.setColor(accent);
                    c.drawCircle(cx, cy - r * 0.04f, r * 0.24f, fillP);
                    break;
                }
                case TrafficIncidentManager.TYPE_ROADWORK: {
                    // Precision automotive traffic cone + base bar
                    strokeP.setColor(0xFFF2F6FC);
                    path.reset();
                    path.moveTo(cx - r * 0.22f, cy - r * 0.86f);
                    path.lineTo(cx + r * 0.22f, cy - r * 0.86f);
                    path.lineTo(cx + r * 0.64f, cy + r * 0.72f);
                    path.lineTo(cx - r * 0.64f, cy + r * 0.72f);
                    path.close();
                    c.drawPath(path, strokeP);
                    c.drawLine(cx - r * 0.86f, cy + r * 0.76f, cx + r * 0.86f, cy + r * 0.76f, strokeP);

                    strokeP.setColor(accent);
                    c.drawLine(cx - r * 0.34f, cy - r * 0.14f, cx + r * 0.34f, cy - r * 0.14f, strokeP);
                    c.drawLine(cx - r * 0.46f, cy + r * 0.28f, cx + r * 0.46f, cy + r * 0.28f, strokeP);
                    break;
                }
                case TrafficIncidentManager.TYPE_FLOOD: {
                    // Twin sleek wave chevrons + top droplet accent
                    strokeP.setColor(0xFFF2F6FC);
                    path.reset();
                    path.moveTo(cx - r * 0.86f, cy + r * 0.08f);
                    path.quadTo(cx - r * 0.42f, cy - r * 0.32f, cx, cy + r * 0.08f);
                    path.quadTo(cx + r * 0.42f, cy + r * 0.46f, cx + r * 0.86f, cy + r * 0.08f);
                    c.drawPath(path, strokeP);

                    path.reset();
                    path.moveTo(cx - r * 0.86f, cy + r * 0.62f);
                    path.quadTo(cx - r * 0.42f, cy + r * 0.22f, cx, cy + r * 0.62f);
                    path.quadTo(cx + r * 0.42f, cy + r * 0.96f, cx + r * 0.86f, cy + r * 0.62f);
                    c.drawPath(path, strokeP);

                    fillP.setColor(accent);
                    path.reset();
                    path.moveTo(cx, cy - r * 0.94f);
                    path.quadTo(cx + r * 0.36f, cy - r * 0.44f, cx, cy - r * 0.28f);
                    path.quadTo(cx - r * 0.36f, cy - r * 0.44f, cx, cy - r * 0.94f);
                    path.close();
                    c.drawPath(path, fillP);
                    break;
                }
                default: {
                    // Precision architectural caution triangle + amber exclamation
                    strokeP.setColor(0xFFF2F6FC);
                    path.reset();
                    path.moveTo(cx, cy - r * 0.88f);
                    path.lineTo(cx + r * 0.90f, cy + r * 0.74f);
                    path.lineTo(cx - r * 0.90f, cy + r * 0.74f);
                    path.close();
                    c.drawPath(path, strokeP);

                    strokeP.setColor(accent);
                    c.drawLine(cx, cy - r * 0.28f, cx, cy + r * 0.24f, strokeP);
                    fillP.setColor(accent);
                    c.drawCircle(cx, cy + r * 0.50f, Math.max(1.5f * density, r * 0.12f), fillP);
                    break;
                }
            }
        }

        @Override public void setAlpha(int alpha) { strokeP.setAlpha(alpha); fillP.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { strokeP.setColorFilter(cf); fillP.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
