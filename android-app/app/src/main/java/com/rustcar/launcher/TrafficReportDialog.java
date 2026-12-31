package com.rustcar.launcher;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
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
 * Kenwood + Pioneer Frosted-Matte Traffic Reporting Cockpit (beta gmap 17).
 * - Matches Driver-OS Home Widgets & Settings Cockpit 1:1 (neutral frosted-matte glass,
 *   crisp 1px hairline borders, etched dividers, custom automotive vector icons, zero AI slop)
 * - Live Traffic toggle switch + 4-step traffic flow legend bar
 * - 2x4 architectural incident report tiles (8 real Google Maps warning categories)
 * - Nearby active incidents list with live distance + vector Confirm / Clear controls
 */
public final class TrafficReportDialog {

    public interface Callback {
        void onIncidentReported(int incidentType);
        void onToggleLiveTraffic();
        void onIncidentsMutated();
    }

    private static final String[][] REPORT_CARDS = {
            {"รถติด / ชะลอตัว", "การจราจรหนาแน่น"},
            {"อุบัติเหตุ", "รถชน / กีดขวางเลน"},
            {"ด่านตรวจ", "จุดตรวจจราจรข้างหน้า"},
            {"ก่อสร้าง / ซ่อมทาง", "ซ่อมผิวถนน / เบี่ยงทาง"},
            {"รถเสีย / สิ่งกีดขวาง", "รถจอดเสีย / วัตถุบนถนน"},
            {"น้ำท่วม / ถนนลื่น", "น้ำขัง / ฝนตกหนัก"},
            {"กล้องจับความเร็ว", "จุดตรวจจับความเร็ว"},
            {"ปิดช่องจราจร", "ปิดเลน / บีบทางเข้า"}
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
        root.setBackground(makeShellPanelBg(d));

        // 1. Header Row: Driver-OS "//" Emblem + Title/Subtitle + Live Traffic Switch + Close Tile
        LinearLayout hdrRow = new LinearLayout(activity);
        hdrRow.setOrientation(LinearLayout.HORIZONTAL);
        hdrRow.setGravity(Gravity.CENTER_VERTICAL);

        HeaderSlashView slash = new HeaderSlashView(activity, d);
        LinearLayout.LayoutParams slLp = new LinearLayout.LayoutParams(
                Math.round(15f * d), Math.round(18f * d));
        slLp.rightMargin = Math.round(9f * d);
        hdrRow.addView(slash, slLp);

        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView titleTv = new TextView(activity);
        titleTv.setText("รายงานสภาพจราจร");
        titleTv.setTextColor(0xFFF6F9FC);
        titleTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        titleTv.setSingleLine(true);
        titleCol.addView(titleTv);

        TextView subTitleTv = new TextView(activity);
        subTitleTv.setText("ปักหมุดเหตุการณ์ ณ ตำแหน่งรถปัจจุบัน");
        subTitleTv.setTextColor(0xFF8FA2B8);
        subTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        subTitleTv.setSingleLine(true);
        subTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(subTitleTv);

        hdrRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Real Kenwood + Pioneer Live Traffic Toggle Switch Card
        final boolean[] trafficOn = { mapRenderer != null && mapRenderer.isTrafficLayerActive() };
        LinearLayout trafficToggleCard = new LinearLayout(activity);
        trafficToggleCard.setOrientation(LinearLayout.HORIZONTAL);
        trafficToggleCard.setGravity(Gravity.CENTER_VERTICAL);
        trafficToggleCard.setPadding(Math.round(11f * d), Math.round(7f * d), Math.round(9f * d), Math.round(7f * d));
        trafficToggleCard.setBackground(makeInteractiveTileBg(10f * d, 0x20FFFFFF, 0x16070B12, 0x36FFFFFF, d));

        final TextView trafficLbl = new TextView(activity);
        trafficLbl.setText("Live Traffic");
        trafficLbl.setTextColor(trafficOn[0] ? 0xFFF2F7FC : 0xFFA2B3C6);
        trafficLbl.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        trafficLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        LinearLayout.LayoutParams tlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlLp.rightMargin = Math.round(8f * d);
        trafficToggleCard.addView(trafficLbl, tlLp);

        final ToggleSwitchView switchTrack = new ToggleSwitchView(activity, d, trafficOn[0]);
        trafficToggleCard.addView(switchTrack, new LinearLayout.LayoutParams(
                Math.round(36f * d), Math.round(20f * d)));

        trafficToggleCard.setOnClickListener(v -> {
            if (callback != null) {
                callback.onToggleLiveTraffic();
            }
            trafficOn[0] = (mapRenderer != null && mapRenderer.isTrafficLayerActive());
            switchTrack.setChecked(trafficOn[0]);
            trafficLbl.setTextColor(trafficOn[0] ? 0xFFF2F7FC : 0xFFA2B3C6);
        });
        hdrRow.addView(trafficToggleCard);

        // Precision Square-Rounded Vector Close Button (matches Home widget tiles)
        int closeSz = Math.round(36f * d);
        ActionGlyphView closeBtn = new ActionGlyphView(activity, ActionGlyphView.KIND_CLOSE, 0xFFE8EFF6, d);
        closeBtn.setBackground(makeInteractiveTileBg(10f * d, 0x1EFFFFFF, 0x14070B12, 0x36FFFFFF, d));
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(closeSz, closeSz);
        cbLp.leftMargin = Math.round(8f * d);
        closeBtn.setOnClickListener(v -> {
            try { dlg.dismiss(); } catch (Throwable ignored) {}
        });
        hdrRow.addView(closeBtn, cbLp);

        root.addView(hdrRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Etched Horizontal Frosted Header Divider (matches Settings Cockpit)
        View headerDiv = new View(activity);
        GradientDrawable hDivBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x08FFFFFF, 0x2EFFFFFF, 0x08FFFFFF});
        headerDiv.setBackground(hDivBg);
        LinearLayout.LayoutParams hdLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(1f * d)));
        hdLp.topMargin = Math.round(11f * d);
        hdLp.bottomMargin = Math.round(10f * d);
        root.addView(headerDiv, hdLp);

        // 2. Unified Live Traffic Density Bar (etched vertical separators between 4 flow bands)
        LinearLayout legendRow = new LinearLayout(activity);
        legendRow.setOrientation(LinearLayout.HORIZONTAL);
        legendRow.setGravity(Gravity.CENTER_VERTICAL);
        legendRow.setPadding(Math.round(8f * d), Math.round(7f * d), Math.round(8f * d), Math.round(7f * d));
        GradientDrawable legBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x16FFFFFF, 0x1206090F});
        legBg.setCornerRadius(10f * d);
        legBg.setStroke(Math.max(1, Math.round(1f * d)), 0x24FFFFFF);
        legendRow.setBackground(legBg);

        addLegendSegment(activity, legendRow, 0xFF22C55E, "คล่องตัว", d, false);
        addLegendSegment(activity, legendRow, 0xFFF59E0B, "ปานกลาง", d, true);
        addLegendSegment(activity, legendRow, 0xFFEF4444, "ติดขัด", d, true);
        addLegendSegment(activity, legendRow, 0xFF991B1B, "ติดหนัก", d, true);

        LinearLayout.LayoutParams legLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        legLp.bottomMargin = Math.round(11f * d);
        root.addView(legendRow, legLp);

        // 3. Scrollable Body: 2x4 Architectural Incident Tiles + Active Reports List
        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        int gridGap = Math.round(8f * d);
        for (int row = 0; row < 2; row++) {
            LinearLayout rLay = new LinearLayout(activity);
            rLay.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < 4; col++) {
                final int typeIdx = row * 4 + col;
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
            lp.width = Math.min(Math.round(screenW * 0.84f), Math.round(790f * d));
            lp.height = Math.min(Math.round(screenH * 0.84f), Math.round(505f * d));
            lp.gravity = Gravity.CENTER;
            w.setAttributes(lp);
        }
        dlg.show();
        return dlg;
    }

    private static LinearLayout buildIncidentCard(Context ctx, int type, float d) {
        int accent = TrafficIncidentManager.colorForType(type);
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        int px = Math.round(11f * d);
        int py = Math.round(11f * d);
        card.setPadding(px, py, px, py);
        card.setMinimumHeight(Math.round(64f * d));
        card.setBackground(makeInteractiveTileBg(12f * d, 0x1DFFFFFF, 0x1206090F, 0x2EFFFFFF, d));

        // Recessed smoked-glass icon socket holding bespoke automotive vector icon
        int boxSz = Math.round(38f * d);
        TrafficGlyphView glyph = new TrafficGlyphView(ctx, type, accent, d);
        GradientDrawable socketBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x42090D15, 0x7004070C});
        socketBg.setCornerRadius(9f * d);
        socketBg.setStroke(Math.max(1, Math.round(1f * d)), 0x28FFFFFF);
        glyph.setBackground(socketBg);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(boxSz, boxSz);
        glp.rightMargin = Math.round(10f * d);
        card.addView(glyph, glp);

        LinearLayout txtCol = new LinearLayout(ctx);
        txtCol.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(ctx);
        t.setText(REPORT_CARDS[type][0]);
        t.setTextColor(0xFFF4F8FC);
        t.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        txtCol.addView(t);

        TextView sub = new TextView(ctx);
        sub.setText(REPORT_CARDS[type][1]);
        sub.setTextColor(0xFF91A4BA);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        sub.setMaxLines(1);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Math.round(2f * d);
        txtCol.addView(sub, slp);

        card.addView(txtCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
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
        if (list.isEmpty()) {
            hdr.setText("ยังไม่มีรายงานเหตุการณ์บนเส้นทาง แตะเลือกหัวข้อด้านบนเพื่อปักหมุดจุดปัจจุบัน");
            hdr.setTextColor(0xFF8CA0B6);
            hdr.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        } else {
            hdr.setText("รายงานที่กำลังแสดงบนแผนที่ (" + list.size() + ")");
            hdr.setTextColor(0xFF72CEF8);
            hdr.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        }
        hdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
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
            int rx = Math.round(10f * d);
            int ry = Math.round(8f * d);
            row.setPadding(rx, ry, rx, ry);
            GradientDrawable rbg = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0x18FFFFFF, 0x1006090F});
            rbg.setCornerRadius(11f * d);
            rbg.setStroke(Math.max(1, Math.round(1f * d)), 0x26FFFFFF);
            row.setBackground(rbg);

            int iconSz = Math.round(32f * d);
            TrafficGlyphView glyph = new TrafficGlyphView(ctx, inc.type, inc.getAccentColor(), d);
            GradientDrawable gBg = new GradientDrawable();
            gBg.setColor(0x55060A12);
            gBg.setCornerRadius(8f * d);
            gBg.setStroke(Math.max(1, Math.round(1f * d)), 0x22FFFFFF);
            glyph.setBackground(gBg);
            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(iconSz, iconSz);
            glp.rightMargin = Math.round(10f * d);
            row.addView(glyph, glp);

            LinearLayout txtCol = new LinearLayout(ctx);
            txtCol.setOrientation(LinearLayout.VERTICAL);
            TextView tv1 = new TextView(ctx);
            tv1.setText(inc.getTitleTh());
            tv1.setTextColor(0xFFF2F7FC);
            tv1.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            tv1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            txtCol.addView(tv1);

            TextView tv2 = new TextView(ctx);
            tv2.setText("ห่าง " + NativeRouteManager.formatDistanceTh(distBuf[0])
                    + "  |  " + ageStr + "  |  ยืนยัน " + inc.confirms);
            tv2.setTextColor(0xFF8DA2B8);
            tv2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            txtCol.addView(tv2);
            row.addView(txtCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout okBtn = makeActionChip(ctx, ActionGlyphView.KIND_CHECK, "ยังอยู่", 0xFF4ADE80, 0x36134832, 0x624ADE80, d);
            okBtn.setOnClickListener(v -> {
                manager.confirmIncident(inc.id);
                if (callback != null) callback.onIncidentsMutated();
                populateNearbyList(ctx, container, manager, carLat, carLon, d, callback);
            });
            row.addView(okBtn);

            LinearLayout delBtn = makeActionChip(ctx, ActionGlyphView.KIND_CLOSE, "เคลียร์", 0xFFF87171, 0x383A141E, 0x62F87171, d);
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

    private static void addLegendSegment(
            Context ctx, LinearLayout parent, int color, String label, float d, boolean addLeftDivider) {
        if (addLeftDivider) {
            View div = new View(ctx);
            div.setBackgroundColor(0x1EFFFFFF);
            parent.addView(div, new LinearLayout.LayoutParams(
                    Math.max(1, Math.round(1f * d)), Math.round(14f * d)));
        }
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER);

        View bar = new View(ctx);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(1.5f * d);
        bar.setBackground(bg);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(Math.round(14f * d), Math.round(3.5f * d));
        blp.rightMargin = Math.round(6f * d);
        box.addView(bar, blp);

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(0xFFD6E2EE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        box.addView(tv);

        parent.addView(box, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    }

    private static LinearLayout makeActionChip(
            Context ctx, int glyphKind, String label, int glyphColor, int fillColor, int strokeColor, float d) {
        LinearLayout chip = new LinearLayout(ctx);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(Math.round(10f * d), Math.round(6.5f * d), Math.round(11f * d), Math.round(6.5f * d));
        chip.setBackground(makeInteractiveTileBg(9f * d, fillColor, fillColor, strokeColor, d));

        ActionGlyphView ic = new ActionGlyphView(ctx, glyphKind, glyphColor, d);
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(Math.round(14f * d), Math.round(14f * d));
        icLp.rightMargin = Math.round(5f * d);
        chip.addView(ic, icLp);

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(0xFFF4F8FC);
        tv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        chip.addView(tv);
        return chip;
    }

    private static GradientDrawable makeShellPanelBg(float d) {
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xEA0D121B, 0xF2070A10, 0xF605070C});
        bg.setCornerRadius(16f * d);
        bg.setStroke(Math.max(1, Math.round(1.2f * d)), 0x3EFFFFFF);
        return bg;
    }

    private static StateListDrawable makeInteractiveTileBg(
            float radiusPx, int topCol, int botCol, int strokeCol, float d) {
        GradientDrawable normal = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{topCol, botCol});
        normal.setCornerRadius(radiusPx);
        normal.setStroke(Math.max(1, Math.round(1.05f * d)), strokeCol);

        GradientDrawable pressed = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x521B62B8, 0x420A2C5C});
        pressed.setCornerRadius(radiusPx);
        pressed.setStroke(Math.max(1, Math.round(1.2f * d)), 0xCC38B6FF);

        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        states.addState(new int[]{}, normal);
        return states;
    }

    // -------------------------------------------------------------------------
    // Bespoke Automotive Vector Draw Views (Zero Dependencies, 100% Matching Launcher DNA)
    // -------------------------------------------------------------------------

    private static final class HeaderSlashView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        HeaderSlashView(Context ctx, float d) {
            super(ctx);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF38B6FF);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth();
            float h = getHeight();
            float barW = w * 0.24f;
            float skew = w * 0.26f;
            path.reset();
            path.moveTo(skew, 0f);
            path.lineTo(skew + barW, 0f);
            path.lineTo(barW, h);
            path.lineTo(0f, h);
            path.close();
            paint.setColor(0xFF5CE0FF);
            c.drawPath(path, paint);

            float off = w * 0.44f;
            path.reset();
            path.moveTo(off + skew, 0f);
            path.lineTo(off + skew + barW, 0f);
            path.lineTo(off + barW, h);
            path.lineTo(off, h);
            path.close();
            paint.setColor(0xFF148DF8);
            c.drawPath(path, paint);
        }
    }

    private static final class ToggleSwitchView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final float density;
        private boolean checked;

        ToggleSwitchView(Context ctx, float d, boolean initial) {
            super(ctx);
            this.density = d;
            this.checked = initial;
            stroke.setStyle(Paint.Style.STROKE);
        }

        void setChecked(boolean v) {
            this.checked = v;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth();
            float h = getHeight();
            float pad = 1.2f * density;
            rect.set(pad, pad, w - pad, h - pad);
            float rad = rect.height() * 0.5f;

            paint.setColor(checked ? 0xFF178AE8 : 0x48FFFFFF);
            c.drawRoundRect(rect, rad, rad, paint);
            stroke.setColor(checked ? 0xAA78DCFF : 0x38FFFFFF);
            stroke.setStrokeWidth(Math.max(1f, density));
            c.drawRoundRect(rect, rad, rad, stroke);

            float thumbR = rect.height() * 0.37f;
            float thumbCx = checked ? (rect.right - rad) : (rect.left + rad);
            paint.setColor(0xFFFFFFFF);
            c.drawCircle(thumbCx, rect.centerY(), thumbR, paint);
        }
    }

    private static final class ActionGlyphView extends View {
        static final int KIND_CLOSE = 0;
        static final int KIND_CHECK = 1;

        private final int kind;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final float density;

        ActionGlyphView(Context ctx, int kind, int color, float d) {
            super(ctx);
            this.kind = kind;
            this.density = d;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setColor(color);
            stroke.setStrokeCap(Paint.Cap.BUTT);
            stroke.setStrokeJoin(Paint.Join.MITER);
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float s = Math.min(getWidth(), getHeight());
            stroke.setStrokeWidth(Math.max(1.7f, 1.85f * density));
            if (kind == KIND_CLOSE) {
                float r = s * 0.22f;
                c.drawLine(cx - r, cy - r, cx + r, cy + r, stroke);
                c.drawLine(cx + r, cy - r, cx - r, cy + r, stroke);
            } else {
                stroke.setStrokeCap(Paint.Cap.SQUARE);
                float r = s * 0.32f;
                path.reset();
                path.moveTo(cx - r, cy + r * 0.04f);
                path.lineTo(cx - r * 0.22f, cy + r * 0.72f);
                path.lineTo(cx + r, cy - r * 0.66f);
                c.drawPath(path, stroke);
            }
        }
    }

    private static final class TrafficGlyphView extends View {
        private final int type;
        private final int accentColor;
        private final float density;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rf = new RectF();

        TrafficGlyphView(Context ctx, int type, int accentColor, float d) {
            super(ctx);
            this.type = type;
            this.accentColor = accentColor;
            this.density = d;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.BUTT);
            stroke.setStrokeJoin(Paint.Join.MITER);
            fill.setStyle(Paint.Style.FILL);
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float r = Math.min(getWidth(), getHeight()) * 0.29f;
            float sw = Math.max(1.65f, 1.75f * density);
            stroke.setStrokeWidth(sw);

            switch (type) {
                case TrafficIncidentManager.TYPE_JAM: {
                    // 3 staggered queue bars + highlighted amber bottleneck segment
                    stroke.setColor(0xFFEAF2FA);
                    c.drawLine(cx - r, cy - r * 0.62f, cx + r * 0.40f, cy - r * 0.62f, stroke);
                    stroke.setColor(accentColor);
                    c.drawLine(cx - r * 0.45f, cy, cx + r, cy, stroke);
                    stroke.setColor(0xFFEAF2FA);
                    c.drawLine(cx - r, cy + r * 0.62f, cx + r * 0.55f, cy + r * 0.62f, stroke);
                    fill.setColor(accentColor);
                    c.drawRect(cx + r * 0.62f, cy - r * 0.78f, cx + r, cy - r * 0.46f, fill);
                    break;
                }
                case TrafficIncidentManager.TYPE_CRASH: {
                    // Precision crimson impact cross inside subtle structural ring
                    stroke.setColor(0x46FFFFFF);
                    stroke.setStrokeWidth(Math.max(1.1f, 1.2f * density));
                    c.drawCircle(cx, cy, r * 0.96f, stroke);
                    stroke.setStrokeWidth(Math.max(2.0f, 2.1f * density));
                    stroke.setColor(accentColor);
                    float cr = r * 0.58f;
                    c.drawLine(cx - cr, cy - cr, cx + cr, cy + cr, stroke);
                    c.drawLine(cx + cr, cy - cr, cx - cr, cy + cr, stroke);
                    break;
                }
                case TrafficIncidentManager.TYPE_POLICE: {
                    // Machined hexagonal enforcement shield + ice-blue optical sensor core
                    path.reset();
                    path.moveTo(cx, cy - r * 0.98f);
                    path.lineTo(cx + r * 0.84f, cy - r * 0.48f);
                    path.lineTo(cx + r * 0.66f, cy + r * 0.54f);
                    path.lineTo(cx, cy + r * 1.00f);
                    path.lineTo(cx - r * 0.66f, cy + r * 0.54f);
                    path.lineTo(cx - r * 0.84f, cy - r * 0.48f);
                    path.close();
                    stroke.setColor(0xFFEAF2FA);
                    c.drawPath(path, stroke);
                    fill.setColor(accentColor);
                    c.drawCircle(cx, cy - r * 0.04f, r * 0.28f, fill);
                    break;
                }
                case TrafficIncidentManager.TYPE_ROADWORK: {
                    // Precision striped highway traffic cone + ground base
                    path.reset();
                    path.moveTo(cx - r * 0.22f, cy - r * 0.88f);
                    path.lineTo(cx + r * 0.22f, cy - r * 0.88f);
                    path.lineTo(cx + r * 0.72f, cy + r * 0.76f);
                    path.lineTo(cx - r * 0.72f, cy + r * 0.76f);
                    path.close();
                    stroke.setColor(0xFFEAF2FA);
                    c.drawPath(path, stroke);
                    stroke.setColor(accentColor);
                    c.drawLine(cx - r * 0.44f, cy - r * 0.14f, cx + r * 0.44f, cy - r * 0.14f, stroke);
                    c.drawLine(cx - r * 0.58f, cy + r * 0.34f, cx + r * 0.58f, cy + r * 0.34f, stroke);
                    stroke.setColor(0xFFEAF2FA);
                    c.drawLine(cx - r * 0.96f, cy + r * 0.80f, cx + r * 0.96f, cy + r * 0.80f, stroke);
                    break;
                }
                case TrafficIncidentManager.TYPE_SPEED_CAMERA: {
                    // Machined speed camera body + optical radar lens
                    rf.set(cx - r * 0.86f, cy - r * 0.54f, cx + r * 0.86f, cy + r * 0.62f);
                    stroke.setColor(0xFFEAF2FA);
                    c.drawRoundRect(rf, r * 0.22f, r * 0.22f, stroke);
                    c.drawLine(cx - r * 0.34f, cy - r * 0.84f, cx + r * 0.34f, cy - r * 0.84f, stroke);
                    stroke.setColor(accentColor);
                    c.drawCircle(cx, cy + r * 0.04f, r * 0.34f, stroke);
                    fill.setColor(accentColor);
                    c.drawCircle(cx, cy + r * 0.04f, r * 0.14f, fill);
                    break;
                }
                case TrafficIncidentManager.TYPE_LANE_CLOSED: {
                    // Highway dual-lane merge with closed right lane barrier
                    stroke.setColor(0xFFEAF2FA);
                    c.drawLine(cx - r * 0.62f, cy - r * 0.90f, cx - r * 0.62f, cy + r * 0.90f, stroke);
                    c.drawLine(cx + r * 0.62f, cy + r * 0.90f, cx + r * 0.62f, cy + r * 0.15f, stroke);
                    c.drawLine(cx + r * 0.62f, cy + r * 0.15f, cx + r * 0.06f, cy - r * 0.44f, stroke);
                    c.drawLine(cx + r * 0.06f, cy - r * 0.44f, cx + r * 0.06f, cy - r * 0.90f, stroke);
                    stroke.setColor(accentColor);
                    c.drawLine(cx + r * 0.28f, cy - r * 0.78f, cx + r * 0.88f, cy - r * 0.18f, stroke);
                    c.drawLine(cx + r * 0.88f, cy - r * 0.78f, cx + r * 0.28f, cy - r * 0.18f, stroke);
                    break;
                }
                case TrafficIncidentManager.TYPE_FLOOD: {
                    // Twin angular wave crests + water-level horizon
                    stroke.setColor(accentColor);
                    path.reset();
                    path.moveTo(cx - r, cy - r * 0.20f);
                    path.lineTo(cx - r * 0.35f, cy - r * 0.62f);
                    path.lineTo(cx + r * 0.35f, cy - r * 0.12f);
                    path.lineTo(cx + r, cy - r * 0.54f);
                    c.drawPath(path, stroke);
                    stroke.setColor(0xFFEAF2FA);
                    path.reset();
                    path.moveTo(cx - r, cy + r * 0.44f);
                    path.lineTo(cx - r * 0.35f, cy + r * 0.02f);
                    path.lineTo(cx + r * 0.35f, cy + r * 0.52f);
                    path.lineTo(cx + r, cy + r * 0.10f);
                    c.drawPath(path, stroke);
                    break;
                }
                default: {
                    // Machined hazard triangle (white housing + amber exclamation)
                    path.reset();
                    path.moveTo(cx, cy - r * 0.94f);
                    path.lineTo(cx + r * 0.94f, cy + r * 0.78f);
                    path.lineTo(cx - r * 0.94f, cy + r * 0.78f);
                    path.close();
                    stroke.setColor(0xFFEAF2FA);
                    c.drawPath(path, stroke);
                    stroke.setColor(accentColor);
                    c.drawLine(cx, cy - r * 0.30f, cx, cy + r * 0.24f, stroke);
                    fill.setColor(accentColor);
                    float dSz = Math.max(1.4f, r * 0.12f);
                    rf.set(cx - dSz, cy + r * 0.42f, cx + dSz, cy + r * 0.42f + dSz * 2.0f);
                    c.drawRect(rf, fill);
                    break;
                }
            }
        }
    }
}
