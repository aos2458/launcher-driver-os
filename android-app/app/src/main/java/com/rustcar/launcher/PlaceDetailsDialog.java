package com.rustcar.launcher;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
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

import java.util.Locale;

/**
 * Kenwood + Pioneer Frosted-Matte Google Maps Place Details Sheet (beta gmap 19).
 * - Triggered when long-pressing any Google Maps POI pin or location on the map.
 * - Immediately shows coordinates & loading status, then populates real Google Maps
 *   place name, category, star rating, review count, live open/closed hours, full Thai address,
 *   and phone number returned from Google Maps pin inspection.
 * - Zero emoji, zero em-dashes, 100% bespoke automotive vectors matching Driver-OS widgets.
 */
public final class PlaceDetailsDialog {

    public interface Callback {
        void onNavigateToPlace(NativeRouteManager.PlaceDetails place);
        void onDialPhone(String phoneNumber);
        void onOpenInExternalMap(NativeRouteManager.PlaceDetails place);
    }

    private PlaceDetailsDialog() {}

    public static Dialog show(
            final Activity activity,
            final NativeRouteManager routeManager,
            final double pinLat,
            final double pinLon,
            final int mapZoomInt,
            final double carLat,
            final double carLon,
            final Callback callback) {
        if (activity == null || activity.isFinishing() || routeManager == null) return null;

        final float d = Math.max(1f, activity.getResources().getDisplayMetrics().density);
        final Dialog dlg = new Dialog(activity);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        // Initial fallback place so user can navigate immediately even while Google lookup is in flight
        float[] initDist = new float[1];
        android.location.Location.distanceBetween(carLat, carLon, pinLat, pinLon, initDist);
        final NativeRouteManager.PlaceDetails[] curPlace = {
                new NativeRouteManager.PlaceDetails(
                        String.format(Locale.US, "%.5f, %.5f", pinLat, pinLon),
                        "",
                        "กำลังตรวจสอบหมุดสถานที่ใน Google Maps...",
                        0f, 0, "", "", pinLat, pinLon, initDist[0], false)
        };

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int padX = Math.round(18f * d);
        int padY = Math.round(15f * d);
        root.setPadding(padX, padY, padX, padY);
        GradientDrawable panelBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xDE131B26, 0xE80A0F18, 0xEE060910});
        panelBg.setCornerRadius(16f * d);
        panelBg.setStroke(Math.max(1, Math.round(1.2f * d)), 0x48FFFFFF);
        root.setBackground(panelBg);

        // 1. Header Row: Driver-OS "//" Emblem + Place Name & Category + Close Tile
        LinearLayout hdrRow = new LinearLayout(activity);
        hdrRow.setOrientation(LinearLayout.HORIZONTAL);
        hdrRow.setGravity(Gravity.CENTER_VERTICAL);

        SlashEmblemView slash = new SlashEmblemView(activity);
        LinearLayout.LayoutParams slLp = new LinearLayout.LayoutParams(
                Math.round(15f * d), Math.round(18f * d));
        slLp.rightMargin = Math.round(9f * d);
        hdrRow.addView(slash, slLp);

        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        final TextView nameTv = new TextView(activity);
        nameTv.setText("กำลังตรวจสอบหมุดสถานที่...");
        nameTv.setTextColor(0xFFF6FAFF);
        nameTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        nameTv.setMaxLines(2);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(nameTv);

        final TextView catDistTv = new TextView(activity);
        catDistTv.setText("ห่าง " + NativeRouteManager.formatDistanceTh(initDist[0]));
        catDistTv.setTextColor(0xFF8FB8DA);
        catDistTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        catDistTv.setSingleLine(true);
        catDistTv.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(catDistTv);

        hdrRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        int closeSz = Math.round(36f * d);
        PlaceGlyphView closeBtn = new PlaceGlyphView(activity, PlaceGlyphView.KIND_CLOSE, 0xFFEBF2FA, d);
        closeBtn.setBackground(makeInteractiveTileBg(10f * d, 0x22FFFFFF, 0x14080D16, 0x3EFFFFFF, d));
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(closeSz, closeSz);
        cbLp.leftMargin = Math.round(10f * d);
        closeBtn.setOnClickListener(v -> {
            try { dlg.dismiss(); } catch (Throwable ignored) {}
        });
        hdrRow.addView(closeBtn, cbLp);

        root.addView(hdrRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Etched Horizontal Divider
        View hDiv = new View(activity);
        hDiv.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x08FFFFFF, 0x32FFFFFF, 0x08FFFFFF}));
        LinearLayout.LayoutParams hdLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(1f * d)));
        hdLp.topMargin = Math.round(11f * d);
        hdLp.bottomMargin = Math.round(10f * d);
        root.addView(hDiv, hdLp);

        // 2. Real Rating & Live Hours Strip (hidden until real Google data arrives)
        final LinearLayout metaStrip = new LinearLayout(activity);
        metaStrip.setOrientation(LinearLayout.HORIZONTAL);
        metaStrip.setGravity(Gravity.CENTER_VERTICAL);
        metaStrip.setVisibility(View.GONE);
        LinearLayout.LayoutParams msLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        msLp.bottomMargin = Math.round(9f * d);
        root.addView(metaStrip, msLp);

        // 3. Address & Coordinates Frosted Card
        LinearLayout infoCard = new LinearLayout(activity);
        infoCard.setOrientation(LinearLayout.VERTICAL);
        int cPad = Math.round(12f * d);
        infoCard.setPadding(cPad, Math.round(10f * d), cPad, Math.round(10f * d));
        GradientDrawable cardBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x20FFFFFF, 0x12080D16});
        cardBg.setCornerRadius(12f * d);
        cardBg.setStroke(Math.max(1, Math.round(1f * d)), 0x2EFFFFFF);
        infoCard.setBackground(cardBg);

        LinearLayout addrRow = new LinearLayout(activity);
        addrRow.setOrientation(LinearLayout.HORIZONTAL);
        addrRow.setGravity(Gravity.TOP);
        PlaceGlyphView pinIc = new PlaceGlyphView(activity, PlaceGlyphView.KIND_PIN, 0xFF66D4FF, d);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(Math.round(18f * d), Math.round(18f * d));
        pLp.rightMargin = Math.round(9f * d);
        pLp.topMargin = Math.round(2f * d);
        addrRow.addView(pinIc, pLp);

        final TextView addrTv = new TextView(activity);
        addrTv.setText(String.format(Locale.US, "พิกัด %.5f, %.5f", pinLat, pinLon));
        addrTv.setTextColor(0xFFE8F1FA);
        addrTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        addrTv.setMaxLines(3);
        addrTv.setEllipsize(TextUtils.TruncateAt.END);
        addrRow.addView(addrTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        infoCard.addView(addrRow);

        final TextView coordTv = new TextView(activity);
        coordTv.setText(String.format(Locale.US, "%.5f, %.5f", pinLat, pinLon));
        coordTv.setTextColor(0xFF839AB2);
        coordTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        LinearLayout.LayoutParams coLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        coLp.leftMargin = Math.round(27f * d);
        coLp.topMargin = Math.round(4f * d);
        infoCard.addView(coordTv, coLp);

        // Optional Phone Row inside Info Card (only visible when real Google phone number exists)
        final LinearLayout phoneRow = new LinearLayout(activity);
        phoneRow.setOrientation(LinearLayout.HORIZONTAL);
        phoneRow.setGravity(Gravity.CENTER_VERTICAL);
        phoneRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.topMargin = Math.round(8f * d);
        PlaceGlyphView phIc = new PlaceGlyphView(activity, PlaceGlyphView.KIND_PHONE, 0xFF4ADE80, d);
        LinearLayout.LayoutParams phiLp = new LinearLayout.LayoutParams(Math.round(17f * d), Math.round(17f * d));
        phiLp.rightMargin = Math.round(9f * d);
        phoneRow.addView(phIc, phiLp);
        final TextView phoneTv = new TextView(activity);
        phoneTv.setTextColor(0xFFD8F8E6);
        phoneTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        phoneTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        phoneRow.addView(phoneTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        infoCard.addView(phoneRow, prLp);

        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        icLp.bottomMargin = Math.round(13f * d);
        root.addView(infoCard, icLp);

        // 4. Action Row: Navigate (Primary Ice-Blue) + Call (if phone exists) + Open in Maps
        LinearLayout actRow = new LinearLayout(activity);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        actRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout navBtn = makeActionButton(
                activity, PlaceGlyphView.KIND_NAV, "นำทางไปที่นี่", 0xFFFFFFFF,
                0xE6208AE8, 0xE6105EB8, 0xAA78DCFF, d);
        navBtn.setOnClickListener(v -> {
            try { dlg.dismiss(); } catch (Throwable ignored) {}
            if (callback != null) callback.onNavigateToPlace(curPlace[0]);
        });
        actRow.addView(navBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f));

        final LinearLayout callBtn = makeActionButton(
                activity, PlaceGlyphView.KIND_PHONE, "โทร", 0xFF4ADE80,
                0x26FFFFFF, 0x16080D16, 0x464ADE80, d);
        callBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f);
        clLp.leftMargin = Math.round(8f * d);
        callBtn.setOnClickListener(v -> {
            String ph = curPlace[0].phone;
            if (ph != null && !ph.trim().isEmpty() && callback != null) {
                try { dlg.dismiss(); } catch (Throwable ignored) {}
                callback.onDialPhone(ph.trim());
            }
        });
        actRow.addView(callBtn, clLp);

        LinearLayout extBtn = makeActionButton(
                activity, PlaceGlyphView.KIND_PIN, "เปิดใน Maps", 0xFF72D0FF,
                0x22FFFFFF, 0x14080D16, 0x3CFFFFFF, d);
        LinearLayout.LayoutParams exLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        exLp.leftMargin = Math.round(8f * d);
        extBtn.setOnClickListener(v -> {
            try { dlg.dismiss(); } catch (Throwable ignored) {}
            if (callback != null) callback.onOpenInExternalMap(curPlace[0]);
        });
        actRow.addView(extBtn, exLp);

        root.addView(actRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        phoneRow.setOnClickListener(v -> {
            String ph = curPlace[0].phone;
            if (ph != null && !ph.trim().isEmpty() && callback != null) {
                try { dlg.dismiss(); } catch (Throwable ignored) {}
                callback.onDialPhone(ph.trim());
            }
        });

        dlg.setContentView(root);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenW = activity.getResources().getDisplayMetrics().widthPixels;
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = Math.min(Math.round(screenW * 0.78f), Math.round(640f * d));
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.CENTER;
            w.setAttributes(lp);
        }
        dlg.show();

        // Trigger real Google Maps Pin Reveal + Rich Details Lookup asynchronously
        routeManager.inspectLocationAsync(pinLat, pinLon, mapZoomInt, carLat, carLon, details -> {
            if (!dlg.isShowing() || details == null) return;
            curPlace[0] = details;
            nameTv.setText(details.name);
            String distStr = "ห่าง " + NativeRouteManager.formatDistanceTh(details.distanceMeters);
            if (!details.category.isEmpty()) {
                catDistTv.setText(details.category + "  |  " + distStr);
            } else {
                catDistTv.setText(details.isPoiPin ? ("สถานที่ใน Google Maps  |  " + distStr) : distStr);
            }

            if (!details.address.isEmpty()) {
                addrTv.setText(details.address);
            }
            coordTv.setText(String.format(Locale.US, "%.5f, %.5f", details.lat, details.lon));

            metaStrip.removeAllViews();
            boolean hasMeta = false;
            if (details.rating > 0.1f) {
                hasMeta = true;
                LinearLayout rChip = new LinearLayout(activity);
                rChip.setOrientation(LinearLayout.HORIZONTAL);
                rChip.setGravity(Gravity.CENTER_VERTICAL);
                rChip.setPadding(Math.round(9f * d), Math.round(5f * d), Math.round(10f * d), Math.round(5f * d));
                GradientDrawable rBg = new GradientDrawable();
                rBg.setColor(0x24FFFFFF);
                rBg.setCornerRadius(8f * d);
                rBg.setStroke(Math.max(1, Math.round(1f * d)), 0x30FFFFFF);
                rChip.setBackground(rBg);

                PlaceGlyphView starIc = new PlaceGlyphView(activity, PlaceGlyphView.KIND_STAR, 0xFFFBBF24, d);
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(Math.round(13f * d), Math.round(13f * d));
                sLp.rightMargin = Math.round(5f * d);
                rChip.addView(starIc, sLp);

                TextView rTv = new TextView(activity);
                String revTxt = details.reviewCount > 0
                        ? String.format(Locale.US, "%.1f (%d รีวิว)", details.rating, details.reviewCount)
                        : String.format(Locale.US, "%.1f", details.rating);
                rTv.setText(revTxt);
                rTv.setTextColor(0xFFF6FAFF);
                rTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
                rTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                rChip.addView(rTv);

                LinearLayout.LayoutParams rcLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rcLp.rightMargin = Math.round(8f * d);
                metaStrip.addView(rChip, rcLp);
            }
            if (!details.openStatus.isEmpty()) {
                hasMeta = true;
                boolean closed = details.openStatus.startsWith("ปิด") || details.openStatus.startsWith("Closed");
                TextView hChip = new TextView(activity);
                hChip.setText(details.openStatus);
                hChip.setTextColor(closed ? 0xFFFCA5A5 : 0xFF6EE7B7);
                hChip.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
                hChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                hChip.setSingleLine(true);
                hChip.setEllipsize(TextUtils.TruncateAt.END);
                hChip.setPadding(Math.round(9f * d), Math.round(5f * d), Math.round(10f * d), Math.round(5f * d));
                GradientDrawable hBg = new GradientDrawable();
                hBg.setColor(closed ? 0x2C42141E : 0x2A0B3B24);
                hBg.setCornerRadius(8f * d);
                hBg.setStroke(Math.max(1, Math.round(1f * d)), closed ? 0x56F87171 : 0x5634D399);
                hChip.setBackground(hBg);
                metaStrip.addView(hChip, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            metaStrip.setVisibility(hasMeta ? View.VISIBLE : View.GONE);

            if (!details.phone.isEmpty()) {
                phoneTv.setText(details.phone);
                phoneRow.setVisibility(View.VISIBLE);
                callBtn.setVisibility(View.VISIBLE);
            } else {
                phoneRow.setVisibility(View.GONE);
                callBtn.setVisibility(View.GONE);
            }
        });

        return dlg;
    }

    private static LinearLayout makeActionButton(
            Context ctx, int glyphKind, String label, int glyphCol,
            int topCol, int botCol, int strokeCol, float d) {
        LinearLayout btn = new LinearLayout(ctx);
        btn.setOrientation(LinearLayout.HORIZONTAL);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(Math.round(12f * d), Math.round(10f * d), Math.round(12f * d), Math.round(10f * d));
        btn.setBackground(makeInteractiveTileBg(10f * d, topCol, botCol, strokeCol, d));

        PlaceGlyphView ic = new PlaceGlyphView(ctx, glyphKind, glyphCol, d);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Math.round(16f * d), Math.round(16f * d));
        ilp.rightMargin = Math.round(7f * d);
        btn.addView(ic, ilp);

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        btn.addView(tv);
        return btn;
    }

    private static StateListDrawable makeInteractiveTileBg(
            float radiusPx, int topCol, int botCol, int strokeCol, float d) {
        GradientDrawable normal = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{topCol, botCol});
        normal.setCornerRadius(radiusPx);
        normal.setStroke(Math.max(1, Math.round(1.05f * d)), strokeCol);

        GradientDrawable pressed = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x581E6DC8, 0x480A3064});
        pressed.setCornerRadius(radiusPx);
        pressed.setStroke(Math.max(1, Math.round(1.2f * d)), 0xCC38B6FF);

        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        states.addState(new int[]{}, normal);
        return states;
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

    private static final class PlaceGlyphView extends View {
        static final int KIND_CLOSE = 0;
        static final int KIND_PIN = 1;
        static final int KIND_NAV = 2;
        static final int KIND_PHONE = 3;
        static final int KIND_STAR = 4;

        private final int kind;
        private final float density;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        PlaceGlyphView(Context ctx, int kind, int color, float d) {
            super(ctx);
            this.kind = kind;
            this.density = d;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setColor(color);
            stroke.setStrokeCap(Paint.Cap.BUTT);
            stroke.setStrokeJoin(Paint.Join.MITER);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(color);
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float s = Math.min(getWidth(), getHeight());
            stroke.setStrokeWidth(Math.max(1.55f, 1.7f * density));

            switch (kind) {
                case KIND_CLOSE: {
                    float r = s * 0.22f;
                    c.drawLine(cx - r, cy - r, cx + r, cy + r, stroke);
                    c.drawLine(cx + r, cy - r, cx - r, cy + r, stroke);
                    break;
                }
                case KIND_NAV: {
                    float r = s * 0.40f;
                    path.reset();
                    path.moveTo(cx + r, cy);
                    path.lineTo(cx - r * 0.85f, cy - r * 0.78f);
                    path.lineTo(cx - r * 0.34f, cy);
                    path.lineTo(cx - r * 0.85f, cy + r * 0.78f);
                    path.close();
                    c.drawPath(path, fill);
                    break;
                }
                case KIND_PHONE: {
                    float r = s * 0.34f;
                    stroke.setStrokeCap(Paint.Cap.ROUND);
                    path.reset();
                    path.moveTo(cx - r * 0.75f, cy - r * 0.75f);
                    path.lineTo(cx - r * 0.22f, cy - r * 0.75f);
                    path.lineTo(cx - r * 0.10f, cy - r * 0.22f);
                    path.lineTo(cx - r * 0.34f, cy + r * 0.02f);
                    path.quadTo(cx - r * 0.05f, cy + r * 0.35f, cx + r * 0.22f, cy + r * 0.34f);
                    path.lineTo(cx + r * 0.46f, cy + r * 0.10f);
                    path.lineTo(cx + r * 0.88f, cy + r * 0.28f);
                    path.lineTo(cx + r * 0.88f, cy + r * 0.82f);
                    path.quadTo(cx - r * 0.78f, cy + r * 0.82f, cx - r * 0.75f, cy - r * 0.75f);
                    c.drawPath(path, stroke);
                    break;
                }
                case KIND_STAR: {
                    float outer = s * 0.44f;
                    float inner = outer * 0.42f;
                    path.reset();
                    for (int i = 0; i < 10; i++) {
                        double ang = Math.toRadians(-90.0 + i * 36.0);
                        float rad = (i % 2 == 0) ? outer : inner;
                        float px = cx + (float) (Math.cos(ang) * rad);
                        float py = cy + (float) (Math.sin(ang) * rad);
                        if (i == 0) path.moveTo(px, py); else path.lineTo(px, py);
                    }
                    path.close();
                    c.drawPath(path, fill);
                    break;
                }
                default: {
                    float r = s * 0.30f;
                    float headCy = cy - r * 0.22f;
                    c.drawCircle(cx, headCy, r * 0.76f, stroke);
                    path.reset();
                    path.moveTo(cx - r * 0.60f, headCy + r * 0.44f);
                    path.lineTo(cx, cy + r * 1.05f);
                    path.lineTo(cx + r * 0.60f, headCy + r * 0.44f);
                    c.drawPath(path, stroke);
                    c.drawCircle(cx, headCy, r * 0.25f, fill);
                    break;
                }
            }
        }
    }
}
