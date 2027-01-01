package com.rustcar.launcher;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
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
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

/**
 * Kenwood + Pioneer Left-Docked Frosted-Matte Google Maps Place Sheet (beta gmap 18).
 * - Docks cleanly to the LEFT half of the screen so the live map & red pin remain visible on the right!
 * - Loads real Google Street View HD thumbnails & storefront photos asynchronously
 * - Displays real place name, star rating, review count, estimated drive time, live open/closed hours,
 *   Plus Code, full Thai address, and tappable phone number
 * - Dedicated Directions (Route Preview) + Start (Immediate 3D Navigation) + Call + Open in Maps actions
 */
public final class PlaceDetailsDialog {

    public interface Callback {
        void onDirectionsToPlace(NativeRouteManager.PlaceDetails place);
        void onStartNavigationToPlace(NativeRouteManager.PlaceDetails place);
        void onDialPhone(String phoneNumber);
        void onSharePlace(NativeRouteManager.PlaceDetails place);
        void onOpenInExternalMap(NativeRouteManager.PlaceDetails place);
        void onPlaceResolved(NativeRouteManager.PlaceDetails place);
        void onSheetDismissed();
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

        float[] initDist = new float[1];
        android.location.Location.distanceBetween(carLat, carLon, pinLat, pinLon, initDist);
        final NativeRouteManager.PlaceDetails[] curPlace = {
                new NativeRouteManager.PlaceDetails(
                        String.format(Locale.US, "%.5f, %.5f", pinLat, pinLon),
                        "",
                        "กำลังดึงข้อมูลสถานที่จาก Google Maps...",
                        0f, 0, "", "", pinLat, pinLon, initDist[0], false)
        };

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int padX = Math.round(16f * d);
        int padY = Math.round(14f * d);
        root.setPadding(padX, padY, padX, padY);
        GradientDrawable panelBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xEB131B26, 0xF20B1018, 0xF6070A10});
        panelBg.setCornerRadius(16f * d);
        panelBg.setStroke(Math.max(1, Math.round(1.2f * d)), 0x4AFFFFFF);
        root.setBackground(panelBg);

        // 1. Header Row
        LinearLayout hdrRow = new LinearLayout(activity);
        hdrRow.setOrientation(LinearLayout.HORIZONTAL);
        hdrRow.setGravity(Gravity.CENTER_VERTICAL);

        SlashEmblemView slash = new SlashEmblemView(activity);
        LinearLayout.LayoutParams slLp = new LinearLayout.LayoutParams(
                Math.round(14f * d), Math.round(17f * d));
        slLp.rightMargin = Math.round(8f * d);
        hdrRow.addView(slash, slLp);

        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        final TextView nameTv = new TextView(activity);
        nameTv.setText(String.format(Locale.US, "%.5f, %.5f", pinLat, pinLon));
        nameTv.setTextColor(0xFFF6FAFF);
        nameTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        nameTv.setMaxLines(2);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(nameTv);

        final TextView catDistTv = new TextView(activity);
        catDistTv.setText("กำลังตรวจสอบหมุด...  |  ห่าง " + NativeRouteManager.formatDistanceTh(initDist[0]));
        catDistTv.setTextColor(0xFF90B8DC);
        catDistTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        catDistTv.setSingleLine(true);
        catDistTv.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(catDistTv);

        hdrRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        int closeSz = Math.round(34f * d);
        PlaceGlyphView closeBtn = new PlaceGlyphView(activity, PlaceGlyphView.KIND_CLOSE, 0xFFEBF2FA, d);
        closeBtn.setBackground(makeInteractiveTileBg(9f * d, 0x22FFFFFF, 0x14080D16, 0x3EFFFFFF, d));
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(closeSz, closeSz);
        cbLp.leftMargin = Math.round(8f * d);
        closeBtn.setOnClickListener(v -> {
            try { dlg.dismiss(); } catch (Throwable ignored) {}
        });
        hdrRow.addView(closeBtn, cbLp);

        root.addView(hdrRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 2. Rating + Drive Time + Live Open/Closed Strip
        final LinearLayout metaStrip = new LinearLayout(activity);
        metaStrip.setOrientation(LinearLayout.HORIZONTAL);
        metaStrip.setGravity(Gravity.CENTER_VERTICAL);
        metaStrip.setVisibility(View.GONE);
        LinearLayout.LayoutParams msLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        msLp.topMargin = Math.round(8f * d);
        root.addView(metaStrip, msLp);

        // 3. Primary Google-Maps Action Row: Directions | Start | Call (optional) | Maps
        HorizontalScrollView actScroll = new HorizontalScrollView(activity);
        actScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout actRow = new LinearLayout(activity);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        actRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout dirBtn = makeActionButton(
                activity, PlaceGlyphView.KIND_DIR, "เส้นทาง", 0xFFFFFFFF,
                0xE6208AE8, 0xE6105EB8, 0xAA78DCFF, d);
        dirBtn.setOnClickListener(v -> {
            try { dlg.dismiss(); } catch (Throwable ignored) {}
            if (callback != null) callback.onDirectionsToPlace(curPlace[0]);
        });
        actRow.addView(dirBtn);

        LinearLayout startBtn = makeActionButton(
                activity, PlaceGlyphView.KIND_NAV, "เริ่มนำทาง", 0xFFFFFFFF,
                0xE40E6B3E, 0xE808492A, 0x9C6EE7B7, d);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.leftMargin = Math.round(7f * d);
        startBtn.setOnClickListener(v -> {
            try { dlg.dismiss(); } catch (Throwable ignored) {}
            if (callback != null) callback.onStartNavigationToPlace(curPlace[0]);
        });
        actRow.addView(startBtn, stLp);

        final LinearLayout callBtn = makeActionButton(
                activity, PlaceGlyphView.KIND_PHONE, "โทร", 0xFF4ADE80,
                0x24FFFFFF, 0x16080D16, 0x484ADE80, d);
        callBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clLp.leftMargin = Math.round(7f * d);
        callBtn.setOnClickListener(v -> {
            String ph = curPlace[0].phone;
            if (ph != null && !ph.trim().isEmpty() && callback != null) {
                try { dlg.dismiss(); } catch (Throwable ignored) {}
                callback.onDialPhone(ph.trim());
            }
        });
        actRow.addView(callBtn, clLp);

        LinearLayout shareBtn = makeActionButton(
                activity, PlaceGlyphView.KIND_SHARE, "แชร์", 0xFFE6EFF8,
                0x22FFFFFF, 0x14080D16, 0x3CFFFFFF, d);
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shLp.leftMargin = Math.round(7f * d);
        shareBtn.setOnClickListener(v -> {
            if (callback != null) callback.onSharePlace(curPlace[0]);
        });
        actRow.addView(shareBtn, shLp);

        LinearLayout extBtn = makeActionButton(
                activity, PlaceGlyphView.KIND_PIN, "Maps", 0xFF72D0FF,
                0x22FFFFFF, 0x14080D16, 0x3CFFFFFF, d);
        LinearLayout.LayoutParams exLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        exLp.leftMargin = Math.round(7f * d);
        extBtn.setOnClickListener(v -> {
            try { dlg.dismiss(); } catch (Throwable ignored) {}
            if (callback != null) callback.onOpenInExternalMap(curPlace[0]);
        });
        actRow.addView(extBtn, exLp);

        actScroll.addView(actRow);
        LinearLayout.LayoutParams asLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        asLp.topMargin = Math.round(10f * d);
        asLp.bottomMargin = Math.round(10f * d);
        root.addView(actScroll, asLp);

        // 4. Scrollable Details Body: Real Google Street View / Storefront Photo Strip + Address / Plus Code / Phone
        ScrollView bodyScroll = new ScrollView(activity);
        bodyScroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        final HorizontalScrollView photoScroll = new HorizontalScrollView(activity);
        photoScroll.setHorizontalScrollBarEnabled(false);
        photoScroll.setVisibility(View.GONE);
        final LinearLayout photoRow = new LinearLayout(activity);
        photoRow.setOrientation(LinearLayout.HORIZONTAL);
        photoScroll.addView(photoRow);
        LinearLayout.LayoutParams psLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        psLp.bottomMargin = Math.round(10f * d);
        body.addView(photoScroll, psLp);

        // Address, Plus Code & Phone Frosted Card
        LinearLayout infoCard = new LinearLayout(activity);
        infoCard.setOrientation(LinearLayout.VERTICAL);
        int cPad = Math.round(11f * d);
        infoCard.setPadding(cPad, Math.round(9f * d), cPad, Math.round(9f * d));
        GradientDrawable cardBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x1EFFFFFF, 0x12080D16});
        cardBg.setCornerRadius(11f * d);
        cardBg.setStroke(Math.max(1, Math.round(1f * d)), 0x2CFFFFFF);
        infoCard.setBackground(cardBg);

        LinearLayout addrRow = new LinearLayout(activity);
        addrRow.setOrientation(LinearLayout.HORIZONTAL);
        addrRow.setGravity(Gravity.TOP);
        PlaceGlyphView pinIc = new PlaceGlyphView(activity, PlaceGlyphView.KIND_PIN, 0xFF66D4FF, d);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(Math.round(16f * d), Math.round(16f * d));
        pLp.rightMargin = Math.round(8f * d);
        pLp.topMargin = Math.round(2f * d);
        addrRow.addView(pinIc, pLp);

        final TextView addrTv = new TextView(activity);
        addrTv.setText(String.format(Locale.US, "พิกัด %.5f, %.5f", pinLat, pinLon));
        addrTv.setTextColor(0xFFE8F1FA);
        addrTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f);
        addrTv.setMaxLines(3);
        addrTv.setEllipsize(TextUtils.TruncateAt.END);
        addrRow.addView(addrTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        infoCard.addView(addrRow);

        final TextView plusCoordTv = new TextView(activity);
        plusCoordTv.setText(String.format(Locale.US, "%.5f, %.5f", pinLat, pinLon));
        plusCoordTv.setTextColor(0xFF88A0B8);
        plusCoordTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        LinearLayout.LayoutParams coLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        coLp.leftMargin = Math.round(24f * d);
        coLp.topMargin = Math.round(4f * d);
        infoCard.addView(plusCoordTv, coLp);

        final LinearLayout phoneRow = new LinearLayout(activity);
        phoneRow.setOrientation(LinearLayout.HORIZONTAL);
        phoneRow.setGravity(Gravity.CENTER_VERTICAL);
        phoneRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.topMargin = Math.round(8f * d);
        PlaceGlyphView phIc = new PlaceGlyphView(activity, PlaceGlyphView.KIND_PHONE, 0xFF4ADE80, d);
        LinearLayout.LayoutParams phiLp = new LinearLayout.LayoutParams(Math.round(16f * d), Math.round(16f * d));
        phiLp.rightMargin = Math.round(8f * d);
        phoneRow.addView(phIc, phiLp);
        final TextView phoneTv = new TextView(activity);
        phoneTv.setTextColor(0xFFD8F8E6);
        phoneTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        phoneTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        phoneRow.addView(phoneTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        phoneRow.setOnClickListener(v -> {
            String ph = curPlace[0].phone;
            if (ph != null && !ph.trim().isEmpty() && callback != null) {
                try { dlg.dismiss(); } catch (Throwable ignored) {}
                callback.onDialPhone(ph.trim());
            }
        });
        infoCard.addView(phoneRow, prLp);

        body.addView(infoCard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bodyScroll.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(bodyScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dlg.setOnDismissListener(d1 -> {
            if (callback != null) callback.onSheetDismissed();
        });

        dlg.setContentView(root);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            // Keep right half of the live map bright & unobscured so red pin stays visible!
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            int screenW = activity.getResources().getDisplayMetrics().widthPixels;
            int screenH = activity.getResources().getDisplayMetrics().heightPixels;
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = Math.min(Math.round(screenW * 0.48f), Math.round(520f * d));
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
            lp.x = Math.round(18f * d);
            w.setAttributes(lp);
            // Cap max height cleanly on compact 600p head units
            if (screenH > 0) {
                bodyScroll.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        Math.min(Math.round(screenH * 0.46f), Math.round(290f * d))));
            }
        }
        dlg.show();

        // Trigger real Google Maps Pin Reveal + Rich Details + Real Photos Lookup asynchronously
        routeManager.inspectLocationAsync(pinLat, pinLon, mapZoomInt, carLat, carLon, details -> {
            if (!dlg.isShowing() || details == null) return;
            curPlace[0] = details;
            if (callback != null) callback.onPlaceResolved(details);

            nameTv.setText(details.name);
            String distDrive = details.getEstDriveMinutes() + " นาที  |  "
                    + NativeRouteManager.formatDistanceTh(details.distanceMeters);
            if (!details.category.isEmpty()) {
                catDistTv.setText(details.category + "  |  " + distDrive);
            } else {
                catDistTv.setText(distDrive);
            }

            if (!details.address.isEmpty()) {
                addrTv.setText(details.address);
            }
            String coordStr = String.format(Locale.US, "%.5f, %.5f", details.lat, details.lon);
            plusCoordTv.setText(details.plusCode.isEmpty()
                    ? coordStr : (details.plusCode + "  |  " + coordStr));

            metaStrip.removeAllViews();
            boolean hasMeta = false;
            if (details.rating > 0.1f) {
                hasMeta = true;
                LinearLayout rChip = new LinearLayout(activity);
                rChip.setOrientation(LinearLayout.HORIZONTAL);
                rChip.setGravity(Gravity.CENTER_VERTICAL);
                rChip.setPadding(Math.round(8f * d), Math.round(4f * d), Math.round(9f * d), Math.round(4f * d));
                GradientDrawable rBg = new GradientDrawable();
                rBg.setColor(0x22FFFFFF);
                rBg.setCornerRadius(7f * d);
                rBg.setStroke(Math.max(1, Math.round(1f * d)), 0x2EFFFFFF);
                rChip.setBackground(rBg);

                PlaceGlyphView starIc = new PlaceGlyphView(activity, PlaceGlyphView.KIND_STAR, 0xFFFBBF24, d);
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(Math.round(12f * d), Math.round(12f * d));
                sLp.rightMargin = Math.round(4f * d);
                rChip.addView(starIc, sLp);

                TextView rTv = new TextView(activity);
                String revTxt = details.reviewCount > 0
                        ? String.format(Locale.US, "%.1f (%d)", details.rating, details.reviewCount)
                        : String.format(Locale.US, "%.1f", details.rating);
                rTv.setText(revTxt);
                rTv.setTextColor(0xFFF6FAFF);
                rTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
                rTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                rChip.addView(rTv);

                LinearLayout.LayoutParams rcLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rcLp.rightMargin = Math.round(7f * d);
                metaStrip.addView(rChip, rcLp);
            }
            if (!details.openStatus.isEmpty()) {
                hasMeta = true;
                boolean closed = details.openStatus.startsWith("ปิด") || details.openStatus.startsWith("Closed");
                TextView hChip = new TextView(activity);
                hChip.setText(details.openStatus);
                hChip.setTextColor(closed ? 0xFFFCA5A5 : 0xFF6EE7B7);
                hChip.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
                hChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                hChip.setSingleLine(true);
                hChip.setEllipsize(TextUtils.TruncateAt.END);
                hChip.setPadding(Math.round(8f * d), Math.round(4f * d), Math.round(9f * d), Math.round(4f * d));
                GradientDrawable hBg = new GradientDrawable();
                hBg.setColor(closed ? 0x2C42141E : 0x2A0B3B24);
                hBg.setCornerRadius(7f * d);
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

            // Load real Google Street View / Storefront Photos asynchronously!
            photoRow.removeAllViews();
            if (details.photoUrls != null && details.photoUrls.length > 0) {
                int pW = Math.round(196f * d);
                int pH = Math.round(108f * d);
                for (int i = 0; i < details.photoUrls.length && i < 4; i++) {
                    final String u = details.photoUrls[i];
                    if (u == null || u.isEmpty()) continue;
                    final ImageView iv = new ImageView(activity);
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    GradientDrawable phBg = new GradientDrawable();
                    phBg.setColor(0xFF141D2A);
                    phBg.setCornerRadius(10f * d);
                    phBg.setStroke(Math.max(1, Math.round(1f * d)), 0x32FFFFFF);
                    iv.setBackground(phBg);
                    iv.setClipToOutline(true);
                    LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(pW, pH);
                    if (photoRow.getChildCount() > 0) ivLp.leftMargin = Math.round(8f * d);
                    photoRow.addView(iv, ivLp);
                    photoScroll.setVisibility(View.VISIBLE);

                    routeManager.loadPlacePhotoAsync(u, bmp -> {
                        if (!dlg.isShowing()) {
                            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
                            return;
                        }
                        if (bmp != null && !bmp.isRecycled()) {
                            iv.setImageBitmap(bmp);
                        } else {
                            iv.setVisibility(View.GONE);
                        }
                    });
                }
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
        btn.setPadding(Math.round(12f * d), Math.round(8.5f * d), Math.round(13f * d), Math.round(8.5f * d));
        btn.setBackground(makeInteractiveTileBg(9.5f * d, topCol, botCol, strokeCol, d));

        PlaceGlyphView ic = new PlaceGlyphView(ctx, glyphKind, glyphCol, d);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Math.round(15f * d), Math.round(15f * d));
        ilp.rightMargin = Math.round(6f * d);
        btn.addView(ic, ilp);

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f);
        tv.setSingleLine(true);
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

    private static final class PlaceGlyphView extends View {
        static final int KIND_CLOSE = 0;
        static final int KIND_PIN = 1;
        static final int KIND_NAV = 2;
        static final int KIND_PHONE = 3;
        static final int KIND_STAR = 4;
        static final int KIND_DIR = 5;
        static final int KIND_SHARE = 6;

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
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(color);
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() * 0.5f, cy = getHeight() * 0.5f, s = Math.min(getWidth(), getHeight());
            stroke.setStrokeWidth(Math.max(1.55f, 1.7f * density));

            switch (kind) {
                case KIND_CLOSE: {
                    float r = s * 0.22f;
                    c.drawLine(cx - r, cy - r, cx + r, cy + r, stroke);
                    c.drawLine(cx + r, cy - r, cx - r, cy + r, stroke);
                    break;
                }
                case KIND_DIR: {
                    // Clean highway diamond turn-right directions sign
                    float r = s * 0.42f;
                    path.reset();
                    path.moveTo(cx - r * 0.30f, cy + r * 0.65f);
                    path.lineTo(cx - r * 0.30f, cy - r * 0.14f);
                    path.lineTo(cx + r * 0.54f, cy - r * 0.14f);
                    c.drawPath(path, stroke);
                    path.reset();
                    path.moveTo(cx + r * 0.85f, cy - r * 0.14f);
                    path.lineTo(cx + r * 0.24f, cy - r * 0.56f);
                    path.lineTo(cx + r * 0.24f, cy + r * 0.28f);
                    path.close();
                    c.drawPath(path, fill);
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
                    float outer = s * 0.44f, inner = outer * 0.42f;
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
                case KIND_SHARE: {
                    float nr = s * 0.14f;
                    float lx = cx - s * 0.26f, ly = cy;
                    float rx = cx + s * 0.26f, ty = cy - s * 0.26f, by = cy + s * 0.26f;
                    c.drawLine(lx, ly, rx, ty, stroke);
                    c.drawLine(lx, ly, rx, by, stroke);
                    c.drawCircle(lx, ly, nr, fill);
                    c.drawCircle(rx, ty, nr, fill);
                    c.drawCircle(rx, by, nr, fill);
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
