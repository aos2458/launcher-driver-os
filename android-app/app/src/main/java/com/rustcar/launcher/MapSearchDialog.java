package com.rustcar.launcher;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * Pure-SDK Pioneer Smoked-Glass Destination Search Dialog (zero AndroidX, Android 7.1+ compatible).
 * Features:
 * - Instant Thai & English place search (Photon + Nominatim)
 * - 1-tap quick automotive POI chips (Gas Station, Cafe, Food, Parking, Hospital, Mall)
 * - Persisted recent destinations for instant 1-tap re-navigation
 * - Direct handoff button to open active GPS app (Google Maps / iGO / Waze / Sygic / etc.)
 */
public final class MapSearchDialog {

    public interface DestinationSelectedListener {
        void onDestinationChosen(NativeRouteManager.SearchResult result);
    }

    private static final String[][] QUICK_POIS = {
            {"ปั๊มน้ำมัน", "ปั๊มน้ำมัน"},
            {"ร้านอาหาร", "ร้านอาหาร"},
            {"คาเฟ่", "คาเฟ่"},
            {"7-Eleven", "7-Eleven"},
            {"โรงพยาบาล", "โรงพยาบาล"},
            {"ห้างสรรพสินค้า", "ห้างสรรพสินค้า"}
    };

    private MapSearchDialog() {}

    public static Dialog show(
            final Activity activity,
            final NativeRouteManager routeManager,
            final double carLat,
            final double carLon,
            final DestinationSelectedListener listener) {
        return show(activity, routeManager, carLat, carLon, listener, null);
    }

    public static Dialog show(
            final Activity activity,
            final NativeRouteManager routeManager,
            final double carLat,
            final double carLon,
            final DestinationSelectedListener listener,
            final Runnable onOpenExternalMap) {
        if (activity == null || activity.isFinishing() || routeManager == null) return null;

        final float d = Math.max(1f, activity.getResources().getDisplayMetrics().density);
        final Dialog dlg = new Dialog(activity);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(16f * d);
        root.setPadding(pad, Math.round(14f * d), pad, Math.round(14f * d));
        GradientDrawable panelBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xDF101824, 0xEA070B12});
        panelBg.setCornerRadius(18f * d);
        panelBg.setStroke(Math.max(1, Math.round(1.25f * d)), 0x52FFFFFF);
        root.setBackground(panelBg);

        // Signature Driver-OS Header Row ("// ค้นหาปลายทาง" + 1-tap external Google Maps / GPS handoff)
        LinearLayout hdrRow = new LinearLayout(activity);
        hdrRow.setOrientation(LinearLayout.HORIZONTAL);
        hdrRow.setGravity(Gravity.CENTER_VERTICAL);
        hdrRow.setPadding(Math.round(2f * d), 0, 0, Math.round(9f * d));

        TextView hdrTitle = new TextView(activity);
        hdrTitle.setText("// ค้นหาปลายทาง · Google Maps");
        hdrTitle.setTextColor(0xFFF4F9FF);
        hdrTitle.setTypeface(Typeface.create("sans-serif", Typeface.BOLD_ITALIC));
        hdrTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        hdrTitle.setSingleLine(true);
        hdrTitle.setEllipsize(TextUtils.TruncateAt.END);
        hdrRow.addView(hdrTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView extMapBtn = null;
        if (onOpenExternalMap != null) {
            extMapBtn = makePillButton(activity, "เปิดแอพ Maps ↗", 0xFF10253E, 0x8852C4FF, d);
            extMapBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            extMapBtn.setTextColor(0xFF96E3FF);
            extMapBtn.setPadding(Math.round(12f * d), Math.round(6f * d), Math.round(12f * d), Math.round(6f * d));
            LinearLayout.LayoutParams empLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            empLp.leftMargin = Math.round(8f * d);
            hdrRow.addView(extMapBtn, empLp);
        }

        root.addView(hdrRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Top Search Bar Row
        LinearLayout searchRow = new LinearLayout(activity);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);

        final EditText input = new EditText(activity);
        input.setHint("ค้นหาสถานที่ / จุดหมายปลายทาง (เช่น เซ็นทรัล, ปั๊ม ปตท.)");
        input.setHintTextColor(0xFF7B90A8);
        input.setTextColor(0xFFF4F8FF);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        int inPadX = Math.round(14f * d);
        int inPadY = Math.round(10f * d);
        input.setPadding(inPadX, inPadY, inPadX, inPadY);
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(0xFF131D2D);
        inputBg.setCornerRadius(12f * d);
        inputBg.setStroke(Math.max(1, Math.round(1.1f * d)), 0x6648B8FF);
        input.setBackground(inputBg);
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        searchRow.addView(input, inLp);

        TextView searchBtn = makePillButton(activity, "ค้นหา", 0xFF1A84F8, 0xFF76D8FF, d);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sbLp.leftMargin = Math.round(8f * d);
        searchRow.addView(searchBtn, sbLp);

        TextView closeBtn = makePillButton(activity, "ปิด", 0xFF1A2333, 0x55FFFFFF, d);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbLp.leftMargin = Math.round(6f * d);
        searchRow.addView(closeBtn, cbLp);

        root.addView(searchRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Quick POI Chips Row (1-tap Gas, Food, Cafe, Hospital, Mall)
        HorizontalScrollView chipScroll = new HorizontalScrollView(activity);
        chipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chipRow = new LinearLayout(activity);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setPadding(0, Math.round(10f * d), 0, Math.round(6f * d));
        chipScroll.addView(chipRow);
        root.addView(chipScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Status / Hint Header
        final TextView statusTv = new TextView(activity);
        statusTv.setTextColor(0xFF88A4C4);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        statusTv.setPadding(Math.round(4f * d), Math.round(4f * d), 0, Math.round(6f * d));
        statusTv.setText("ปลายทางล่าสุด · หรือกดค้างบนแผนที่เพื่อปักหมุดได้ทันที");
        root.addView(statusTv);

        // Scrollable Results List
        ScrollView listScroll = new ScrollView(activity);
        listScroll.setVerticalScrollBarEnabled(false);
        final LinearLayout resultsBox = new LinearLayout(activity);
        resultsBox.setOrientation(LinearLayout.VERTICAL);
        listScroll.addView(resultsBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams lsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(listScroll, lsLp);

        final Runnable[] runSearchRef = new Runnable[1];
        final int[] searchSeq = {0};

        final Runnable renderRecent = () -> {
            List<NativeRouteManager.SearchResult> rec = routeManager.loadRecentDestinations(carLat, carLon);
            statusTv.setText(rec.isEmpty()
                    ? "พิมพ์ชื่อสถานที่ หรือแตะหมวดด้านบน · กดค้างบนแผนที่เพื่อปักหมุดได้ทันที"
                    : "ปลายทางล่าสุด (" + rec.size() + ")");
            populateRows(activity, resultsBox, rec, d, item -> {
                hideKeyboard(activity, input);
                dlg.dismiss();
                if (listener != null) listener.onDestinationChosen(item);
            });
        };

        runSearchRef[0] = () -> {
            final String q = input.getText().toString().trim();
            if (q.isEmpty()) {
                renderRecent.run();
                return;
            }
            final int seq = ++searchSeq[0];
            statusTv.setText("กำลังค้นหา \"" + q + "\" ...");
            routeManager.searchPlacesAsync(q, carLat, carLon, (results, errMsg) -> {
                if (seq != searchSeq[0] || !dlg.isShowing()) return;
                if (results == null || results.isEmpty()) {
                    statusTv.setText(errMsg != null && !errMsg.isEmpty() ? errMsg : "ไม่พบสถานที่");
                    resultsBox.removeAllViews();
                    return;
                }
                statusTv.setText("ผลการค้นหา (" + results.size() + ") · แตะเพื่อเริ่มนำทางทันที");
                populateRows(activity, resultsBox, results, d, item -> {
                    hideKeyboard(activity, input);
                    dlg.dismiss();
                    if (listener != null) listener.onDestinationChosen(item);
                });
            });
        };

        // Wire Quick POI Chips
        for (final String[] poi : QUICK_POIS) {
            TextView chip = makePillButton(activity, poi[0], 0xFF132236, 0x5548B8FF, d);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Math.round(7f * d);
            chip.setOnClickListener(v -> {
                input.setText(poi[1]);
                input.setSelection(poi[1].length());
                hideKeyboard(activity, input);
                runSearchRef[0].run();
            });
            chipRow.addView(chip, lp);
        }

        searchBtn.setOnClickListener(v -> {
            hideKeyboard(activity, input);
            runSearchRef[0].run();
        });
        closeBtn.setOnClickListener(v -> {
            hideKeyboard(activity, input);
            dlg.dismiss();
        });
        if (extMapBtn != null && onOpenExternalMap != null) {
            extMapBtn.setOnClickListener(v -> {
                hideKeyboard(activity, input);
                dlg.dismiss();
                onOpenExternalMap.run();
            });
        }
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                hideKeyboard(activity, input);
                runSearchRef[0].run();
                return true;
            }
            return false;
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (s == null || s.toString().trim().isEmpty()) {
                    renderRecent.run();
                }
            }
        });

        renderRecent.run();

        dlg.setContentView(root);
        Window win = dlg.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenW = activity.getResources().getDisplayMetrics().widthPixels;
            int screenH = activity.getResources().getDisplayMetrics().heightPixels;
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.width = Math.round(screenW * 0.80f);
            lp.height = Math.round(screenH * 0.78f);
            lp.gravity = Gravity.CENTER;
            win.setAttributes(lp);
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        dlg.show();
        input.requestFocus();
        return dlg;
    }

    private static void populateRows(
            Context ctx,
            LinearLayout container,
            List<NativeRouteManager.SearchResult> items,
            float d,
            final DestinationSelectedListener onPick) {
        container.removeAllViews();
        if (items == null) return;
        for (int i = 0; i < items.size(); i++) {
            final NativeRouteManager.SearchResult item = items.get(i);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int rPadX = Math.round(14f * d);
            int rPadY = Math.round(11f * d);
            row.setPadding(rPadX, rPadY, rPadX, rPadY);
            GradientDrawable rowBg = new GradientDrawable();
            rowBg.setColor(0xFF101928);
            rowBg.setCornerRadius(12f * d);
            rowBg.setStroke(Math.max(1, Math.round(1f * d)), 0x2CFFFFFF);
            row.setBackground(rowBg);

            LinearLayout txtCol = new LinearLayout(ctx);
            txtCol.setOrientation(LinearLayout.VERTICAL);

            TextView titleTv = new TextView(ctx);
            titleTv.setText(item.name);
            titleTv.setTextColor(0xFFF4F8FF);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            titleTv.setTypeface(Typeface.DEFAULT_BOLD);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            txtCol.addView(titleTv);

            if (item.subtitle != null && !item.subtitle.isEmpty()) {
                TextView subTv = new TextView(ctx);
                subTv.setText(item.subtitle);
                subTv.setTextColor(0xFF8CA4C0);
                subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                subTv.setSingleLine(true);
                subTv.setEllipsize(TextUtils.TruncateAt.END);
                txtCol.addView(subTv);
            }

            row.addView(txtCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView distTv = new TextView(ctx);
            distTv.setText(NativeRouteManager.formatDistanceTh(item.distanceMeters));
            distTv.setTextColor(0xFF6CD6FF);
            distTv.setTypeface(Typeface.DEFAULT_BOLD);
            distTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            distTv.setPadding(Math.round(10f * d), 0, 0, 0);
            row.addView(distTv);

            row.setOnClickListener(v -> {
                if (onPick != null) onPick.onDestinationChosen(item);
            });

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = Math.round(7f * d);
            container.addView(row, rowLp);
        }
    }

    private static TextView makePillButton(Context ctx, String text, int fillColor, int strokeColor, float d) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Math.round(14f * d), Math.round(9f * d), Math.round(14f * d), Math.round(9f * d));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fillColor);
        bg.setCornerRadius(12f * d);
        bg.setStroke(Math.max(1, Math.round(1.1f * d)), strokeColor);
        tv.setBackground(bg);
        return tv;
    }

    private static void hideKeyboard(Activity act, View v) {
        try {
            InputMethodManager imm = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && v != null) {
                imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {}
    }
}
