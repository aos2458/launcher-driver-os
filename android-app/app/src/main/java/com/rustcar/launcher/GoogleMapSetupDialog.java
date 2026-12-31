package com.rustcar.launcher;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Driver-OS Pioneer Smoked-Glass Official Google Maps SDK Setup & Diagnostics Dialog (beta gmap 10).
 * - Shows exact live SDK status (Active / Missing API Key / Missing Play Services)
 * - Displays exact Package Name & Release SHA-1 fingerprint with 1-tap Copy buttons
 * - Zero hardcoded secrets in public repository; guides user cleanly to add GOOGLE_MAPS_API_KEY secret
 */
public final class GoogleMapSetupDialog {

    private static final String PKG_NAME = "com.rustcar.launcher";
    private static final String RELEASE_SHA1 = "13:30:B6:52:C6:73:13:78:12:17:58:72:1D:BF:B4:6E:0C:7E:DD:E0";

    private GoogleMapSetupDialog() {}

    public static Dialog show(final Activity activity, final GoogleSdkMapHost sdkHost) {
        if (activity == null || activity.isFinishing()) return null;

        final float d = Math.max(1f, activity.getResources().getDisplayMetrics().density);
        final int status = (sdkHost != null) ? sdkHost.getSdkStatus() : GoogleSdkMapHost.STATUS_MISSING_KEY;
        final String keyPreview = (sdkHost != null) ? sdkHost.getApiKeyPreview() : "";

        final Dialog dlg = new Dialog(activity);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(16f * d);
        root.setPadding(pad, Math.round(14f * d), pad, Math.round(14f * d));

        GradientDrawable panelBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xF70C1728, 0xF9060B14});
        panelBg.setCornerRadius(18f * d);
        panelBg.setStroke(Math.max(1, Math.round(1.35f * d)), 0x6252C4FF);
        root.setBackground(panelBg);

        // Header
        LinearLayout hdr = new LinearLayout(activity);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(activity);
        title.setText("// Google Maps SDK Setup");
        title.setTextColor(0xFFF4F9FF);
        title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD_ITALIC));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        hdr.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtn = makePill(activity, "ปิด", 0xFF162133, 0x52FFFFFF, d);
        closeBtn.setOnClickListener(v -> {
            try { dlg.dismiss(); } catch (Throwable ignored) {}
        });
        hdr.addView(closeBtn);
        root.addView(hdr);

        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, Math.round(10f * d), 0, 0);

        // Status Card
        int sColor;
        String sTitle;
        String sDetail;
        if (status == GoogleSdkMapHost.STATUS_ACTIVE) {
            sColor = 0xFF22C55E;
            sTitle = "Google Maps SDK Vector 3D · ใช้งานอยู่";
            sDetail = "Key: " + keyPreview + " · Google Play Services พร้อมทำงาน (3D Buildings, Live Traffic แท้)";
        } else if (status == GoogleSdkMapHost.STATUS_NO_PLAY_SERVICES) {
            sColor = 0xFFF59E0B;
            sTitle = "Fallback Mode · เครื่องไม่มีหรือยังไม่อัปเดต Google Play Services";
            sDetail = "ระบบสลับไปใช้เอนจินแผนที่สำรอง 60 FPS อัตโนมัติ (ใช้งานได้ทันทีโดยไม่เด้ง)";
        } else {
            sColor = 0xFFF59E0B;
            sTitle = "Fallback Mode · รอใส่ GOOGLE_MAPS_API_KEY";
            sDetail = "ตอนนี้ใช้เอนจินแผนที่สำรอง 60 FPS อยู่ — ใส่ Key ตาม 3 ขั้นตอนด้านล่างเพื่อเปิด Vector 3D แท้";
        }
        body.addView(makeInfoCard(activity, sTitle, sDetail, sColor, d));

        // Copyable Credentials Card (Package + Release SHA-1)
        LinearLayout credCard = new LinearLayout(activity);
        credCard.setOrientation(LinearLayout.VERTICAL);
        int cp = Math.round(12f * d);
        credCard.setPadding(cp, cp, cp, cp);
        GradientDrawable cbg = new GradientDrawable();
        cbg.setColor(0xFF0E1828);
        cbg.setCornerRadius(12f * d);
        cbg.setStroke(Math.max(1, Math.round(1f * d)), 0x4652C4FF);
        credCard.setBackground(cbg);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = Math.round(10f * d);

        credCard.addView(makeCopyRow(activity, "Package Name", PKG_NAME, d));
        credCard.addView(makeCopyRow(activity, "Release SHA-1", RELEASE_SHA1, d));
        body.addView(credCard, clp);

        // 3 Concise Steps
        String steps =
                "1. ไปที่ Google Cloud Console -> เปิดเฉพาะ \"Maps SDK for Android\" (ใช้งานฟรี $0)\n"
                + "2. สร้าง API Key แล้วล็อกเป็น Android App โดยใส่ Package Name และ Release SHA-1 ด้านบน\n"
                + "3. เพิ่ม GitHub Secret ชื่อ GOOGLE_MAPS_API_KEY ใน repo aos2458/launcher-driver-os แล้วบิลด์ใหม่";
        LinearLayout stepCard = makeInfoCard(activity, "วิธีเปิดใช้ Google Maps Vector 3D แท้", steps, 0xFF38B6FF, d);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Math.round(10f * d);
        body.addView(stepCard, slp);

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
            lp.width = Math.min(Math.round(screenW * 0.84f), Math.round(760f * d));
            lp.height = Math.min(Math.round(screenH * 0.82f), Math.round(460f * d));
            lp.gravity = Gravity.CENTER;
            w.setAttributes(lp);
        }
        dlg.show();
        return dlg;
    }

    private static LinearLayout makeInfoCard(Context ctx, String title, String detail, int accent, float d) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        int cp = Math.round(12f * d);
        card.setPadding(cp, cp, cp, cp);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF0E1828);
        bg.setCornerRadius(12f * d);
        bg.setStroke(Math.max(1, Math.round(1.1f * d)), (accent & 0x00FFFFFF) | 0x88000000);
        card.setBackground(bg);

        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextColor(accent);
        t.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        card.addView(t);

        TextView sub = new TextView(ctx);
        sub.setText(detail);
        sub.setTextColor(0xFFD8E6F5);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        sub.setLineSpacing(2f * d, 1.15f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Math.round(5f * d);
        card.addView(sub, slp);
        return card;
    }

    private static LinearLayout makeCopyRow(final Context ctx, final String label, final String value, float d) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Math.round(4f * d), 0, Math.round(4f * d));

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView lv = new TextView(ctx);
        lv.setText(label);
        lv.setTextColor(0xFF8AA8CA);
        lv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        col.addView(lv);

        TextView vv = new TextView(ctx);
        vv.setText(value);
        vv.setTextColor(0xFFFFFFFF);
        vv.setTypeface(Typeface.MONOSPACE);
        vv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        col.addView(vv);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView copyBtn = makePill(ctx, "คัดลอก", 0xFF144B8A, 0x8852C4FF, d);
        copyBtn.setOnClickListener(v -> {
            try {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText(label, value));
                    Toast.makeText(ctx, "คัดลอก " + label + " แล้ว", Toast.LENGTH_SHORT).show();
                }
            } catch (Throwable ignored) {}
        });
        row.addView(copyBtn);
        return row;
    }

    private static TextView makePill(Context ctx, String text, int bgColor, int strokeColor, float d) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setPadding(Math.round(12f * d), Math.round(6f * d), Math.round(12f * d), Math.round(6f * d));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(11f * d);
        bg.setStroke(Math.max(1, Math.round(1f * d)), strokeColor);
        tv.setBackground(bg);
        return tv;
    }
}
