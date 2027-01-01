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
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Kenwood + Pioneer Frosted-Matte Google Maps Layers Sheet (beta gmap 18).
 * - Matches Google Maps Map Type selector (Night Dark / Day Default / Satellite / Terrain)
 *   + Map Details toggles (Live Traffic / 3D Perspective / Traffic Report Cockpit)
 * - Custom geometric vector mini-map previews (zero raster bloat, zero emoji, zero AI slop)
 */
public final class MapLayersDialog {

    public interface Callback {
        void onSelectBaseMapType(int baseType);
        void onToggleTraffic();
        void onToggle3d();
        void onOpenTrafficReport();
    }

    private static final String[] MAP_TYPE_LABELS = {
            "กลางคืน", "มาตรฐาน", "ดาวเทียม", "ภูมิประเทศ"
    };

    private MapLayersDialog() {}

    public static Dialog show(
            final Activity activity,
            final LiveMapTileRenderer renderer,
            final Callback callback) {
        if (activity == null || activity.isFinishing() || renderer == null) return null;

        final float d = Math.max(1f, activity.getResources().getDisplayMetrics().density);
        final Dialog dlg = new Dialog(activity);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int padX = Math.round(18f * d);
        int padY = Math.round(15f * d);
        root.setPadding(padX, padY, padX, padY);
        GradientDrawable panelBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xE8131B26, 0xF00B1018, 0xF4070B11});
        panelBg.setCornerRadius(16f * d);
        panelBg.setStroke(Math.max(1, Math.round(1.2f * d)), 0x4AFFFFFF);
        root.setBackground(panelBg);

        // 1. Header
        LinearLayout hdr = new LinearLayout(activity);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);

        SlashEmblemView slash = new SlashEmblemView(activity);
        LinearLayout.LayoutParams slLp = new LinearLayout.LayoutParams(
                Math.round(14f * d), Math.round(17f * d));
        slLp.rightMargin = Math.round(9f * d);
        hdr.addView(slash, slLp);

        TextView titleTv = new TextView(activity);
        titleTv.setText("รูปแบบแผนที่และรายละเอียด");
        titleTv.setTextColor(0xFFF6FAFF);
        titleTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        hdr.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        int closeSz = Math.round(34f * d);
        DetailGlyphView closeBtn = new DetailGlyphView(activity, DetailGlyphView.KIND_CLOSE, 0xFFEBF2FA, d);
        closeBtn.setBackground(makeTileBg(9f * d, 0x22FFFFFF, 0x14080D16, 0x3EFFFFFF, d));
        closeBtn.setOnClickListener(v -> {
            try { dlg.dismiss(); } catch (Throwable ignored) {}
        });
        hdr.addView(closeBtn, new LinearLayout.LayoutParams(closeSz, closeSz));
        root.addView(hdr, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Divider
        View div1 = new View(activity);
        div1.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x08FFFFFF, 0x32FFFFFF, 0x08FFFFFF}));
        LinearLayout.LayoutParams d1Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(1f * d)));
        d1Lp.topMargin = Math.round(10f * d);
        d1Lp.bottomMargin = Math.round(10f * d);
        root.addView(div1, d1Lp);

        // 2. Map Type Section (4 visual preview cards)
        TextView sec1 = new TextView(activity);
        sec1.setText("ประเภทแผนที่");
        sec1.setTextColor(0xFF9AB4CE);
        sec1.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        sec1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        LinearLayout.LayoutParams s1Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        s1Lp.bottomMargin = Math.round(8f * d);
        root.addView(sec1, s1Lp);

        final int[] curBase = { renderer.getBaseMapType() };
        final LinearLayout[] typeCards = new LinearLayout[4];
        final TextView[] typeTexts = new TextView[4];

        LinearLayout typeRow = new LinearLayout(activity);
        typeRow.setOrientation(LinearLayout.HORIZONTAL);
        int gap = Math.round(9f * d);

        final Runnable refreshTypeVisuals = () -> {
            for (int i = 0; i < 4; i++) {
                boolean sel = (i == curBase[0]);
                typeCards[i].setBackground(makeTileBg(
                        11f * d,
                        sel ? 0x4216528E : 0x1EFFFFFF,
                        sel ? 0x440A2C56 : 0x12070C14,
                        sel ? 0xDD48C0FF : 0x30FFFFFF, d));
                typeTexts[i].setTextColor(sel ? 0xFF7AD8FF : 0xFFE6EFF8);
                typeTexts[i].setTypeface(Typeface.create("sans-serif", sel ? Typeface.BOLD : Typeface.NORMAL));
            }
        };

        for (int i = 0; i < 4; i++) {
            final int bType = i;
            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            int cp = Math.round(8f * d);
            card.setPadding(cp, cp, cp, Math.round(7f * d));

            MapPreviewView prev = new MapPreviewView(activity, bType, d);
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.round(52f * d));
            pLp.bottomMargin = Math.round(6f * d);
            card.addView(prev, pLp);

            TextView lbl = new TextView(activity);
            lbl.setText(MAP_TYPE_LABELS[i]);
            lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            lbl.setSingleLine(true);
            lbl.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(lbl);

            card.setOnClickListener(v -> {
                curBase[0] = bType;
                if (callback != null) callback.onSelectBaseMapType(bType);
                refreshTypeVisuals.run();
            });

            typeCards[i] = card;
            typeTexts[i] = lbl;
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) cLp.leftMargin = gap;
            typeRow.addView(card, cLp);
        }
        refreshTypeVisuals.run();
        root.addView(typeRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 3. Map Details Section (Live Traffic / 3D View / Report Hazard)
        TextView sec2 = new TextView(activity);
        sec2.setText("รายละเอียดบนแผนที่");
        sec2.setTextColor(0xFF9AB4CE);
        sec2.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        sec2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        LinearLayout.LayoutParams s2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        s2Lp.topMargin = Math.round(13f * d);
        s2Lp.bottomMargin = Math.round(8f * d);
        root.addView(sec2, s2Lp);

        LinearLayout detRow = new LinearLayout(activity);
        detRow.setOrientation(LinearLayout.HORIZONTAL);

        final boolean[] trafficOn = { renderer.isTrafficLayerActive() };
        final boolean[] is3dOn = { renderer.is3dEnabled() };

        final LinearLayout trafficTile = buildDetailTile(
                activity, DetailGlyphView.KIND_TRAFFIC, "สภาพจราจรสด",
                trafficOn[0] ? "เปิดอยู่" : "ปิดอยู่", trafficOn[0], 0xFF34D399, d);
        trafficTile.setOnClickListener(v -> {
            trafficOn[0] = !trafficOn[0];
            if (callback != null) callback.onToggleTraffic();
            updateDetailTile(trafficTile, trafficOn[0], trafficOn[0] ? "เปิดอยู่" : "ปิดอยู่", 0xFF34D399, d);
        });
        detRow.addView(trafficTile, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final LinearLayout mode3dTile = buildDetailTile(
                activity, DetailGlyphView.KIND_3D, "มุมมอง 3 มิติ",
                is3dOn[0] ? "เปิด (3D)" : "ปิด (2D)", is3dOn[0], 0xFF38B6FF, d);
        LinearLayout.LayoutParams m3Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        m3Lp.leftMargin = gap;
        mode3dTile.setOnClickListener(v -> {
            is3dOn[0] = !is3dOn[0];
            if (callback != null) callback.onToggle3d();
            updateDetailTile(mode3dTile, is3dOn[0], is3dOn[0] ? "เปิด (3D)" : "ปิด (2D)", 0xFF38B6FF, d);
        });
        detRow.addView(mode3dTile, m3Lp);

        LinearLayout repTile = buildDetailTile(
                activity, DetailGlyphView.KIND_ALERT, "รายงานจราจร",
                "ปักหมุดเหตุการณ์", false, 0xFFF59E0B, d);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rLp.leftMargin = gap;
        repTile.setOnClickListener(v -> {
            try { dlg.dismiss(); } catch (Throwable ignored) {}
            if (callback != null) callback.onOpenTrafficReport();
        });
        detRow.addView(repTile, rLp);

        root.addView(detRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dlg.setContentView(root);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenW = activity.getResources().getDisplayMetrics().widthPixels;
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = Math.min(Math.round(screenW * 0.72f), Math.round(620f * d));
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.y = Math.round(18f * d);
            w.setAttributes(lp);
        }
        dlg.show();
        return dlg;
    }

    private static LinearLayout buildDetailTile(
            Context ctx, int kind, String title, String sub, boolean active, int accent, float d) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int px = Math.round(10f * d);
        int py = Math.round(9f * d);
        row.setPadding(px, py, px, py);

        int icSz = Math.round(30f * d);
        DetailGlyphView ic = new DetailGlyphView(ctx, kind, active ? accent : 0xFFE6EFF8, d);
        GradientDrawable iBg = new GradientDrawable();
        iBg.setColor(0x52060A12);
        iBg.setCornerRadius(8f * d);
        iBg.setStroke(Math.max(1, Math.round(1f * d)), 0x26FFFFFF);
        ic.setBackground(iBg);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(icSz, icSz);
        ilp.rightMargin = Math.round(9f * d);
        row.addView(ic, ilp);

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = new TextView(ctx);
        t1.setText(title);
        t1.setTextColor(0xFFF4F8FC);
        t1.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        t1.setSingleLine(true);
        t1.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t1);

        TextView t2 = new TextView(ctx);
        t2.setText(sub);
        t2.setTextColor(active ? accent : 0xFF94A8BC);
        t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        t2.setSingleLine(true);
        col.addView(t2);

        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.setTag(t2);
        updateDetailTile(row, active, sub, accent, d);
        return row;
    }

    private static void updateDetailTile(LinearLayout row, boolean active, String sub, int accent, float d) {
        row.setBackground(makeTileBg(
                10f * d,
                active ? ((accent & 0x00FFFFFF) | 0x30000000) : 0x1DFFFFFF,
                active ? 0x2807101A : 0x12060A12,
                active ? ((accent & 0x00FFFFFF) | 0xAA000000) : 0x2EFFFFFF, d));
        if (row.getTag() instanceof TextView) {
            TextView t2 = (TextView) row.getTag();
            t2.setText(sub);
            t2.setTextColor(active ? accent : 0xFF94A8BC);
        }
    }

    private static StateListDrawable makeTileBg(float rad, int top, int bot, int stroke, float d) {
        GradientDrawable n = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, bot});
        n.setCornerRadius(rad);
        n.setStroke(Math.max(1, Math.round(1.1f * d)), stroke);
        GradientDrawable p = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x561B68BE, 0x480A3060});
        p.setCornerRadius(rad);
        p.setStroke(Math.max(1, Math.round(1.25f * d)), 0xCC48C0FF);
        StateListDrawable st = new StateListDrawable();
        st.addState(new int[]{android.R.attr.state_pressed}, p);
        st.addState(new int[]{}, n);
        return st;
    }

    /** Crisp custom-drawn mini-map previews for Night / Day / Satellite / Terrain (0 external assets). */
    private static final class MapPreviewView extends View {
        private final int baseType;
        private final float d;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rf = new RectF();

        MapPreviewView(Context ctx, int baseType, float d) {
            super(ctx);
            this.baseType = baseType;
            this.d = d;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth();
            float h = getHeight();
            float rad = 7f * d;
            rf.set(0f, 0f, w, h);
            c.save();
            path.reset();
            path.addRoundRect(rf, rad, rad, Path.Direction.CW);
            c.clipPath(path);

            if (baseType == LiveMapTileRenderer.BASE_TYPE_NIGHT) {
                c.drawColor(0xFF152030);
                fill.setColor(0xFF1D3048);
                c.drawRect(w * 0.62f, 0f, w, h * 0.48f, fill);
                stroke.setColor(0xFF2B4666);
                stroke.setStrokeWidth(2.2f * d);
                c.drawLine(0f, h * 0.62f, w, h * 0.34f, stroke);
                stroke.setColor(0xFF4298FF);
                stroke.setStrokeWidth(3.0f * d);
                c.drawLine(w * 0.24f, h, w * 0.56f, 0f, stroke);
            } else if (baseType == LiveMapTileRenderer.BASE_TYPE_DAY) {
                c.drawColor(0xFFE7ECF2);
                fill.setColor(0xFFB7DEC0);
                c.drawRect(0f, 0f, w * 0.38f, h * 0.46f, fill);
                fill.setColor(0xFF9ACAF6);
                c.drawRect(w * 0.66f, h * 0.54f, w, h, fill);
                stroke.setColor(0xFFFFFFFF);
                stroke.setStrokeWidth(3.0f * d);
                c.drawLine(0f, h * 0.68f, w, h * 0.28f, stroke);
                stroke.setColor(0xFFF5B742);
                stroke.setStrokeWidth(3.2f * d);
                c.drawLine(w * 0.28f, h, w * 0.58f, 0f, stroke);
            } else if (baseType == LiveMapTileRenderer.BASE_TYPE_SATELLITE) {
                c.drawColor(0xFF4A4032);
                fill.setColor(0xFF2F4428);
                c.drawRect(0f, 0f, w * 0.52f, h * 0.52f, fill);
                fill.setColor(0xFF63523B);
                c.drawRect(w * 0.52f, h * 0.14f, w, h * 0.72f, fill);
                fill.setColor(0xFF253A2A);
                c.drawRect(w * 0.16f, h * 0.54f, w * 0.72f, h, fill);
                stroke.setColor(0xCCA8A092);
                stroke.setStrokeWidth(2.0f * d);
                c.drawLine(0f, h * 0.70f, w, h * 0.24f, stroke);
                c.drawLine(w * 0.34f, h, w * 0.62f, 0f, stroke);
            } else {
                // Terrain contour preview
                c.drawColor(0xFFDCE7D4);
                fill.setColor(0xFFC2D6B5);
                c.drawOval(-w * 0.1f, h * 0.34f, w * 0.72f, h * 1.3f, fill);
                fill.setColor(0xFFAEC89E);
                c.drawOval(w * 0.42f, -h * 0.28f, w * 1.2f, h * 0.76f, fill);
                stroke.setColor(0xFF88A878);
                stroke.setStrokeWidth(1.2f * d);
                c.drawOval(w * 0.02f, h * 0.44f, w * 0.62f, h * 1.12f, stroke);
                c.drawOval(w * 0.52f, -h * 0.14f, w * 1.08f, h * 0.62f, stroke);
                stroke.setColor(0xFFF6C358);
                stroke.setStrokeWidth(2.4f * d);
                c.drawLine(0f, h * 0.62f, w, h * 0.32f, stroke);
            }
            c.restore();

            stroke.setColor(0x36FFFFFF);
            stroke.setStrokeWidth(Math.max(1f, 1.05f * d));
            c.drawRoundRect(rf, rad, rad, stroke);
        }
    }

    private static final class SlashEmblemView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        SlashEmblemView(Context ctx) {
            super(ctx);
            paint.setStyle(Paint.Style.FILL);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), barW = w * 0.24f, skew = w * 0.26f;
            path.reset();
            path.moveTo(skew, 0f); path.lineTo(skew + barW, 0f); path.lineTo(barW, h); path.lineTo(0f, h); path.close();
            paint.setColor(0xFF5CE0FF);
            c.drawPath(path, paint);
            float off = w * 0.44f;
            path.reset();
            path.moveTo(off + skew, 0f); path.lineTo(off + skew + barW, 0f); path.lineTo(off + barW, h); path.lineTo(off, h); path.close();
            paint.setColor(0xFF148DF8);
            c.drawPath(path, paint);
        }
    }

    private static final class DetailGlyphView extends View {
        static final int KIND_CLOSE = 0;
        static final int KIND_TRAFFIC = 1;
        static final int KIND_3D = 2;
        static final int KIND_ALERT = 3;

        private final int kind;
        private final float d;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        DetailGlyphView(Context ctx, int kind, int col, float d) {
            super(ctx);
            this.kind = kind;
            this.d = d;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setColor(col);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(col);
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() * 0.5f, cy = getHeight() * 0.5f, s = Math.min(getWidth(), getHeight());
            stroke.setStrokeWidth(Math.max(1.6f, 1.75f * d));
            if (kind == KIND_CLOSE) {
                float r = s * 0.22f;
                c.drawLine(cx - r, cy - r, cx + r, cy + r, stroke);
                c.drawLine(cx + r, cy - r, cx - r, cy + r, stroke);
            } else if (kind == KIND_TRAFFIC) {
                float r = s * 0.30f;
                stroke.setColor(0xFF22C55E);
                c.drawLine(cx - r, cy - r * 0.62f, cx + r, cy - r * 0.62f, stroke);
                stroke.setColor(0xFFF59E0B);
                c.drawLine(cx - r, cy, cx + r, cy, stroke);
                stroke.setColor(0xFFEF4444);
                c.drawLine(cx - r, cy + r * 0.62f, cx + r, cy + r * 0.62f, stroke);
            } else if (kind == KIND_3D) {
                float gw = s * 0.28f, gh = s * 0.14f;
                path.reset();
                path.moveTo(cx - gw * 0.62f, cy - gh);
                path.lineTo(cx + gw * 0.62f, cy - gh);
                path.lineTo(cx + gw, cy + gh);
                path.lineTo(cx - gw, cy + gh);
                path.close();
                c.drawPath(path, stroke);
            } else {
                float r = s * 0.30f;
                path.reset();
                path.moveTo(cx, cy - r * 0.90f);
                path.lineTo(cx + r * 0.92f, cy + r * 0.78f);
                path.lineTo(cx - r * 0.92f, cy + r * 0.78f);
                path.close();
                c.drawPath(path, stroke);
                c.drawLine(cx, cy - r * 0.24f, cx, cy + r * 0.24f, stroke);
                c.drawCircle(cx, cy + r * 0.48f, Math.max(1.3f, r * 0.12f), fill);
            }
        }
    }
}
