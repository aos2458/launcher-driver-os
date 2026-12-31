package com.rustcar.launcher;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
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
 * Kenwood + Pioneer Architectural Smoked-Glass Destination Search Cockpit (beta gmap 14).
 * - Matches Home Launcher Widgets & TrafficReportDialog 1:1 (neutral obsidian smoked glass,
 *   14dp architectural corners, 1px hairline crystal borders, single Pioneer sapphire primary CTA).
 * - Instant Thai & English place search (Photon + Nominatim), 1-tap quick POI chips,
 *   recent destination memory, and optional external GPS handoff.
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
        int padX = Math.round(18f * d);
        int padY = Math.round(15f * d);
        root.setPadding(padX, padY, padX, padY);
        root.setBackground(makeShellBackground(d));

        // 1. Header Row: Pioneer "//" Sapphire Slash + Title | Optional External Maps | Close
        LinearLayout hdrRow = new LinearLayout(activity);
        hdrRow.setOrientation(LinearLayout.HORIZONTAL);
        hdrRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView hdrTitle = new TextView(activity);
        SpannableString titleSpan = new SpannableString("//  ค้นหาปลายทาง");
        titleSpan.setSpan(new ForegroundColorSpan(0xFF38B6FF), 0, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        titleSpan.setSpan(new ForegroundColorSpan(0xFFF6FAFF), 2, titleSpan.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        hdrTitle.setText(titleSpan);
        hdrTitle.setTypeface(Typeface.create("sans-serif", Typeface.BOLD_ITALIC));
        hdrTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        hdrTitle.setSingleLine(true);
        hdrTitle.setEllipsize(TextUtils.TruncateAt.END);
        hdrRow.addView(hdrTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView extMapBtn = null;
        if (onOpenExternalMap != null) {
            extMapBtn = makeGlassBtn(activity, "เปิดแอพ Maps", false, d);
            LinearLayout.LayoutParams empLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            empLp.leftMargin = Math.round(8f * d);
            hdrRow.addView(extMapBtn, empLp);
        }

        TextView closeBtn = makeGlassBtn(activity, "ปิด", false, d);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbLp.leftMargin = Math.round(8f * d);
        hdrRow.addView(closeBtn, cbLp);

        root.addView(hdrRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Etched hairline separator beneath header
        View hdrDiv = new View(activity);
        GradientDrawable divGrad = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x08FFFFFF, 0x36FFFFFF, 0x08FFFFFF});
        hdrDiv.setBackground(divGrad);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(1f * d)));
        divLp.topMargin = Math.round(11f * d);
        divLp.bottomMargin = Math.round(11f * d);
        root.addView(hdrDiv, divLp);

        // 2. Recessed Obsidian Search Input + Pioneer Sapphire Primary CTA
        LinearLayout searchRow = new LinearLayout(activity);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);

        final EditText input = new EditText(activity);
        input.setHint("พิมพ์ชื่อสถานที่หรือจุดหมายปลายทาง...");
        input.setHintTextColor(0xFF7B899C);
        input.setTextColor(0xFFF6FAFF);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        int inPadX = Math.round(14f * d);
        int inPadY = Math.round(10f * d);
        input.setPadding(inPadX, inPadY, inPadX, inPadY);
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(0xCC0A0D13);
        inputBg.setCornerRadius(10f * d);
        inputBg.setStroke(Math.max(1, Math.round(1.1f * d)), 0x42FFFFFF);
        input.setBackground(inputBg);
        searchRow.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView searchBtn = makeGlassBtn(activity, "ค้นหา", true, d);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sbLp.leftMargin = Math.round(8f * d);
        searchRow.addView(searchBtn, sbLp);

        root.addView(searchRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 3. Quick POI Architectural Chips Row
        HorizontalScrollView chipScroll = new HorizontalScrollView(activity);
        chipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chipRow = new LinearLayout(activity);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setPadding(0, Math.round(10f * d), 0, Math.round(6f * d));
        chipScroll.addView(chipRow);
        root.addView(chipScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 4. Subtle Section Status Label
        final TextView statusTv = new TextView(activity);
        statusTv.setTextColor(0xFF8B9BAE);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        statusTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        statusTv.setPadding(Math.round(2f * d), Math.round(4f * d), 0, Math.round(7f * d));
        statusTv.setText("ปลายทางล่าสุด · หรือกดค้างบนแผนที่เพื่อปักหมุดทันที");
        root.addView(statusTv);

        // 5. Scrollable Results List
        ScrollView listScroll = new ScrollView(activity);
        listScroll.setVerticalScrollBarEnabled(false);
        final LinearLayout resultsBox = new LinearLayout(activity);
        resultsBox.setOrientation(LinearLayout.VERTICAL);
        listScroll.addView(resultsBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(listScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final Runnable[] runSearchRef = new Runnable[1];
        final int[] searchSeq = {0};

        final Runnable renderRecent = () -> {
            List<NativeRouteManager.SearchResult> rec = routeManager.loadRecentDestinations(carLat, carLon);
            statusTv.setText(rec.isEmpty()
                    ? "พิมพ์ชื่อสถานที่ หรือเลือกหมวดด้านบน · กดค้างบนแผนที่เพื่อปักหมุดได้ทันที"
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
                statusTv.setText("ผลการค้นหา (" + results.size() + ") · แตะเพื่อเริ่มนำทาง");
                populateRows(activity, resultsBox, results, d, item -> {
                    hideKeyboard(activity, input);
                    dlg.dismiss();
                    if (listener != null) listener.onDestinationChosen(item);
                });
            });
        };

        for (final String[] poi : QUICK_POIS) {
            TextView chip = makeGlassBtn(activity, poi[0], false, d);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
            chip.setPadding(Math.round(13f * d), Math.round(7f * d), Math.round(13f * d), Math.round(7f * d));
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
            lp.width = Math.min(Math.round(screenW * 0.82f), Math.round(780f * d));
            lp.height = Math.min(Math.round(screenH * 0.80f), Math.round(500f * d));
            lp.gravity = Gravity.CENTER;
            win.setAttributes(lp);
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        dlg.show();
        input.requestFocus();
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
            row.setClickable(true);
            int rPadX = Math.round(14f * d);
            int rPadY = Math.round(11f * d);
            row.setPadding(rPadX, rPadY, rPadX, rPadY);

            GradientDrawable normal = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0xCC151A22, 0xD80D1016});
            normal.setCornerRadius(11f * d);
            normal.setStroke(Math.max(1, Math.round(1f * d)), 0x26FFFFFF);

            GradientDrawable pressed = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0xE0143254, 0xEA0B1E36});
            pressed.setCornerRadius(11f * d);
            pressed.setStroke(Math.max(1, Math.round(1.2f * d)), 0xCC38B6FF);

            StateListDrawable sld = new StateListDrawable();
            sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
            sld.addState(new int[]{}, normal);
            row.setBackground(sld);

            LinearLayout txtCol = new LinearLayout(ctx);
            txtCol.setOrientation(LinearLayout.VERTICAL);

            TextView titleTv = new TextView(ctx);
            titleTv.setText(item.name);
            titleTv.setTextColor(0xFFF5F9FF);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.8f);
            titleTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            txtCol.addView(titleTv);

            if (item.subtitle != null && !item.subtitle.isEmpty()) {
                TextView subTv = new TextView(ctx);
                subTv.setText(item.subtitle);
                subTv.setTextColor(0xFF8C9DB2);
                subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
                subTv.setSingleLine(true);
                subTv.setEllipsize(TextUtils.TruncateAt.END);
                txtCol.addView(subTv);
            }

            row.addView(txtCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView distTv = new TextView(ctx);
            distTv.setText(NativeRouteManager.formatDistanceTh(item.distanceMeters));
            distTv.setTextColor(0xFF66CEFF);
            distTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            distTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.2f);
            distTv.setPadding(Math.round(12f * d), 0, 0, 0);
            row.addView(distTv);

            row.setOnClickListener(v -> {
                if (onPick != null) onPick.onDestinationChosen(item);
            });

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = Math.round(7f * d);
            container.addView(row, rlp);
        }
    }

    private static TextView makeGlassBtn(Context ctx, String label, boolean primary, float d) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(primary ? 0xFFFFFFFF : 0xFFE6EEF8);
        tv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setGravity(Gravity.CENTER);
        tv.setClickable(true);
        tv.setPadding(Math.round(15f * d), Math.round(9f * d), Math.round(15f * d), Math.round(9f * d));

        GradientDrawable normal = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                primary ? new int[]{0xFF1A7FE0, 0xFF0F5BB5} : new int[]{0xCC181E27, 0xD80E1219});
        normal.setCornerRadius(10f * d);
        normal.setStroke(Math.max(1, Math.round(1.05f * d)), primary ? 0xCC7AD8FF : 0x34FFFFFF);

        GradientDrawable pressed = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                primary ? new int[]{0xFF1466B8, 0xFF0B468E} : new int[]{0xE0143254, 0xEA0B1E36});
        pressed.setCornerRadius(10f * d);
        pressed.setStroke(Math.max(1, Math.round(1.2f * d)), 0xFF7AD8FF);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[]{}, normal);
        tv.setBackground(sld);
        return tv;
    }

    private static void hideKeyboard(Activity activity, View v) {
        try {
            InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && v != null) {
                imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {}
    }
}
