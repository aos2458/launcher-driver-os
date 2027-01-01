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
import android.os.Handler;
import android.os.Looper;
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
import java.util.Locale;

/**
 * Kenwood + Pioneer Frosted-Matte Google Maps Search Cockpit (beta gmap 19).
 * - Real-time Google Maps type-ahead autocomplete (260ms debounce) + full Google Maps place search
 * - Handles Thai typos, abbreviations (ปตท, รพ, มข, บขส, เซเว่น), local shops, English/Thai mix & lat,lon
 * - Displays real Google Maps category, star rating, review count, live open/closed hours & distance
 * - Zero AI slop: frosted-mist architectural glass matching Driver-OS Home widgets 1:1
 */
public final class MapSearchDialog {

    public interface DestinationSelectedListener {
        void onDestinationChosen(NativeRouteManager.SearchResult result);
    }

    private static final String[][] QUICK_POIS = {
            {"ปั๊มน้ำมัน", "ปั๊มน้ำมันใกล้ฉัน"},
            {"ปตท.", "ปตท"},
            {"ร้านอาหาร", "ร้านอาหารใกล้ฉัน"},
            {"คาเฟ่", "คาเฟ่ใกล้ฉัน"},
            {"7-Eleven", "เซเว่น"},
            {"โรงพยาบาล", "โรงพยาบาลใกล้ฉัน"},
            {"ห้างสรรพสินค้า", "ห้างสรรพสินค้า"}
    };

    private MapSearchDialog() {}

    public static Dialog show(
            final Activity activity,
            final NativeRouteManager routeManager,
            final double carLat,
            final double carLon,
            final DestinationSelectedListener listener) {
        return show(activity, routeManager, carLat, carLon, listener, null, null);
    }

    public static Dialog show(
            final Activity activity,
            final NativeRouteManager routeManager,
            final double carLat,
            final double carLon,
            final DestinationSelectedListener listener,
            final Runnable onOpenExternalMap) {
        return show(activity, routeManager, carLat, carLon, listener, onOpenExternalMap, null);
    }

    public static Dialog show(
            final Activity activity,
            final NativeRouteManager routeManager,
            final double carLat,
            final double carLon,
            final DestinationSelectedListener listener,
            final Runnable onOpenExternalMap,
            final String initialQuery) {
        if (activity == null || activity.isFinishing() || routeManager == null) return null;

        final float d = Math.max(1f, activity.getResources().getDisplayMetrics().density);
        final Dialog dlg = new Dialog(activity);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        final Handler uiHandler = new Handler(Looper.getMainLooper());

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

        // 1. Header Row
        LinearLayout hdrRow = new LinearLayout(activity);
        hdrRow.setOrientation(LinearLayout.HORIZONTAL);
        hdrRow.setGravity(Gravity.CENTER_VERTICAL);

        HeaderSlashView slash = new HeaderSlashView(activity);
        LinearLayout.LayoutParams slLp = new LinearLayout.LayoutParams(
                Math.round(15f * d), Math.round(18f * d));
        slLp.rightMargin = Math.round(9f * d);
        hdrRow.addView(slash, slLp);

        TextView hdrTitle = new TextView(activity);
        hdrTitle.setText("ค้นหาปลายทาง");
        hdrTitle.setTextColor(0xFFF6FAFF);
        hdrTitle.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        hdrTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        hdrTitle.setSingleLine(true);
        hdrTitle.setEllipsize(TextUtils.TruncateAt.END);
        hdrRow.addView(hdrTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView extMapBtn = null;
        if (onOpenExternalMap != null) {
            extMapBtn = makeTileButton(activity, "เปิดแอพ Maps", 0x24FFFFFF, 0x16080D16, 0x3EFFFFFF, d);
            extMapBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            extMapBtn.setTextColor(0xFF72D0FF);
            extMapBtn.setPadding(Math.round(12f * d), Math.round(7f * d), Math.round(12f * d), Math.round(7f * d));
            LinearLayout.LayoutParams empLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            empLp.leftMargin = Math.round(8f * d);
            hdrRow.addView(extMapBtn, empLp);
        }

        int closeSz = Math.round(36f * d);
        SearchGlyphView closeBtn = new SearchGlyphView(activity, SearchGlyphView.KIND_CLOSE, 0xFFEBF2FA, d);
        closeBtn.setBackground(makeInteractiveTileBg(10f * d, 0x22FFFFFF, 0x14080D16, 0x3EFFFFFF, d));
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(closeSz, closeSz);
        cbLp.leftMargin = Math.round(8f * d);
        hdrRow.addView(closeBtn, cbLp);

        root.addView(hdrRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Etched Horizontal Header Divider
        View headerDiv = new View(activity);
        headerDiv.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x08FFFFFF, 0x32FFFFFF, 0x08FFFFFF}));
        LinearLayout.LayoutParams hdLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(1f * d)));
        hdLp.topMargin = Math.round(11f * d);
        hdLp.bottomMargin = Math.round(11f * d);
        root.addView(headerDiv, hdLp);

        // 2. Frosted-Mist Search Input Bar
        LinearLayout searchRow = new LinearLayout(activity);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout inputBox = new LinearLayout(activity);
        inputBox.setOrientation(LinearLayout.HORIZONTAL);
        inputBox.setGravity(Gravity.CENTER_VERTICAL);
        inputBox.setPadding(Math.round(12f * d), 0, Math.round(10f * d), 0);
        GradientDrawable inputBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x28FFFFFF, 0x18090E17});
        inputBg.setCornerRadius(11f * d);
        inputBg.setStroke(Math.max(1, Math.round(1.1f * d)), 0x46FFFFFF);
        inputBox.setBackground(inputBg);

        SearchGlyphView lensIc = new SearchGlyphView(activity, SearchGlyphView.KIND_LENS, 0xFF9AC0E2, d);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(Math.round(18f * d), Math.round(18f * d));
        lLp.rightMargin = Math.round(9f * d);
        inputBox.addView(lensIc, lLp);

        final EditText input = new EditText(activity);
        input.setHint("ค้นหาใน Google Maps (ชื่อร้าน, ปตท, รพ, ถนน, พิกัด)");
        input.setHintTextColor(0xFF94ACC4);
        input.setTextColor(0xFFF6FAFF);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setBackground(null);
        int inPadY = Math.round(10f * d);
        input.setPadding(0, inPadY, 0, inPadY);
        inputBox.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        searchRow.addView(inputBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView searchBtn = makeTileButton(activity, "ค้นหา", 0xE6228CEB, 0xE61162BF, 0xAA78DCFF, d);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sbLp.leftMargin = Math.round(8f * d);
        searchRow.addView(searchBtn, sbLp);

        root.addView(searchRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 3. Quick Automotive POI Category Strip
        HorizontalScrollView chipScroll = new HorizontalScrollView(activity);
        chipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chipRow = new LinearLayout(activity);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setPadding(0, Math.round(10f * d), 0, Math.round(6f * d));
        chipScroll.addView(chipRow);
        root.addView(chipScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 4. Status / Hint Header
        final TextView statusTv = new TextView(activity);
        statusTv.setTextColor(0xFF94ACC4);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        statusTv.setPadding(Math.round(2f * d), Math.round(4f * d), 0, Math.round(6f * d));
        statusTv.setText("ปลายทางล่าสุด | กดค้างบนหมุดในแผนที่เพื่อดูข้อมูลสถานที่ได้ทันที");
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

        final Runnable[] runFullSearchRef = new Runnable[1];
        final Runnable[] runSuggestRef = new Runnable[1];
        final int[] searchSeq = {0};
        final boolean[] suppressWatcher = {false};

        final DestinationSelectedListener handleItemPick = item -> {
            if (item == null) return;
            if (item.isQuerySuggestion || Double.isNaN(item.lat) || Double.isNaN(item.lon)) {
                suppressWatcher[0] = true;
                input.setText(item.name);
                input.setSelection(item.name.length());
                suppressWatcher[0] = false;
                hideKeyboard(activity, input);
                runFullSearchRef[0].run();
                return;
            }
            hideKeyboard(activity, input);
            dlg.dismiss();
            if (listener != null) listener.onDestinationChosen(item);
        };

        final Runnable renderRecent = () -> {
            List<NativeRouteManager.SearchResult> rec = routeManager.loadRecentDestinations(carLat, carLon);
            statusTv.setText(rec.isEmpty()
                    ? "พิมพ์ชื่อร้าน สถานที่ หรือเลือกหมวดด้านบน | กดค้างที่หมุดบนแผนที่เพื่อดูข้อมูลได้ทันที"
                    : "ปลายทางล่าสุด (" + rec.size() + ")");
            populateRows(activity, resultsBox, rec, d, handleItemPick);
        };

        runFullSearchRef[0] = () -> {
            uiHandler.removeCallbacks(runSuggestRef[0]);
            final String q = input.getText().toString().trim();
            if (q.isEmpty()) {
                renderRecent.run();
                return;
            }
            final int seq = ++searchSeq[0];
            statusTv.setText("กำลังค้นหาใน Google Maps \"" + q + "\" ...");
            routeManager.searchPlacesAsync(q, carLat, carLon, (results, errMsg) -> {
                if (seq != searchSeq[0] || !dlg.isShowing()) return;
                if (results == null || results.isEmpty()) {
                    statusTv.setText(errMsg != null && !errMsg.isEmpty() ? errMsg : "ไม่พบสถานที่ที่ค้นหา");
                    resultsBox.removeAllViews();
                    return;
                }
                statusTv.setText("ผลการค้นหา Google Maps (" + results.size() + ") | แตะเพื่อคำนวณเส้นทาง");
                populateRows(activity, resultsBox, results, d, handleItemPick);
            });
        };

        runSuggestRef[0] = () -> {
            final String q = input.getText().toString().trim();
            if (q.length() < 2) {
                if (q.isEmpty()) renderRecent.run();
                return;
            }
            final int seq = ++searchSeq[0];
            routeManager.suggestPlacesAsync(q, carLat, carLon, (results, errMsg) -> {
                if (seq != searchSeq[0] || !dlg.isShowing()) return;
                if (results != null && !results.isEmpty()) {
                    statusTv.setText("คำแนะนำจาก Google Maps | แตะเพื่อเลือกหรือกด ค้นหา");
                    populateRows(activity, resultsBox, results, d, handleItemPick);
                }
            });
        };

        for (final String[] poi : QUICK_POIS) {
            TextView chip = makeTileButton(activity, poi[0], 0x22FFFFFF, 0x14080D16, 0x34FFFFFF, d);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            chip.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            chip.setTextColor(0xFFEEF5FC);
            chip.setPadding(Math.round(12f * d), Math.round(7f * d), Math.round(12f * d), Math.round(7f * d));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Math.round(7f * d);
            chip.setOnClickListener(v -> {
                suppressWatcher[0] = true;
                input.setText(poi[1]);
                input.setSelection(poi[1].length());
                suppressWatcher[0] = false;
                hideKeyboard(activity, input);
                runFullSearchRef[0].run();
            });
            chipRow.addView(chip, lp);
        }

        searchBtn.setOnClickListener(v -> {
            hideKeyboard(activity, input);
            runFullSearchRef[0].run();
        });
        closeBtn.setOnClickListener(v -> {
            uiHandler.removeCallbacksAndMessages(null);
            hideKeyboard(activity, input);
            dlg.dismiss();
        });
        if (extMapBtn != null && onOpenExternalMap != null) {
            extMapBtn.setOnClickListener(v -> {
                uiHandler.removeCallbacksAndMessages(null);
                hideKeyboard(activity, input);
                dlg.dismiss();
                onOpenExternalMap.run();
            });
        }
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                hideKeyboard(activity, input);
                runFullSearchRef[0].run();
                return true;
            }
            return false;
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (suppressWatcher[0]) return;
                uiHandler.removeCallbacks(runSuggestRef[0]);
                String txt = (s != null) ? s.toString().trim() : "";
                if (txt.isEmpty()) {
                    searchSeq[0]++;
                    renderRecent.run();
                } else if (txt.length() >= 2) {
                    uiHandler.postDelayed(runSuggestRef[0], 260L);
                }
            }
        });
        dlg.setOnDismissListener(d1 -> uiHandler.removeCallbacksAndMessages(null));

        boolean hasInitQuery = (initialQuery != null && !initialQuery.trim().isEmpty());
        if (hasInitQuery) {
            suppressWatcher[0] = true;
            input.setText(initialQuery.trim());
            input.setSelection(initialQuery.trim().length());
            suppressWatcher[0] = false;
        } else {
            renderRecent.run();
        }

        dlg.setContentView(root);
        Window win = dlg.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenW = activity.getResources().getDisplayMetrics().widthPixels;
            int screenH = activity.getResources().getDisplayMetrics().heightPixels;
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.width = Math.min(Math.round(screenW * 0.84f), Math.round(800f * d));
            lp.height = Math.min(Math.round(screenH * 0.82f), Math.round(520f * d));
            lp.gravity = Gravity.CENTER;
            win.setAttributes(lp);
            win.setSoftInputMode(hasInitQuery
                    ? WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                    : (WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                            | WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE));
        }
        dlg.show();
        if (hasInitQuery) {
            runFullSearchRef[0].run();
        } else {
            input.requestFocus();
        }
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
            int rPadX = Math.round(12f * d);
            int rPadY = Math.round(10f * d);
            row.setPadding(rPadX, rPadY, rPadX, rPadY);
            row.setBackground(makeInteractiveTileBg(11f * d, 0x1EFFFFFF, 0x12080D16, 0x2EFFFFFF, d));

            int pinSz = Math.round(30f * d);
            int icKind = item.isQuerySuggestion ? SearchGlyphView.KIND_LENS : SearchGlyphView.KIND_PIN;
            int icColor = item.isQuerySuggestion ? 0xFFA2B8CE : 0xFF56CCFF;
            SearchGlyphView pinIc = new SearchGlyphView(ctx, icKind, icColor, d);
            GradientDrawable pinBg = new GradientDrawable();
            pinBg.setColor(0x4C060A12);
            pinBg.setCornerRadius(8f * d);
            pinBg.setStroke(Math.max(1, Math.round(1f * d)), 0x26FFFFFF);
            pinIc.setBackground(pinBg);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(pinSz, pinSz);
            plp.rightMargin = Math.round(10f * d);
            row.addView(pinIc, plp);

            LinearLayout txtCol = new LinearLayout(ctx);
            txtCol.setOrientation(LinearLayout.VERTICAL);

            TextView titleTv = new TextView(ctx);
            titleTv.setText(item.name);
            titleTv.setTextColor(0xFFF6FAFF);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            titleTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            txtCol.addView(titleTv);

            // Real Google Maps Metadata Line (Category | Rating | Open/Closed Hours)
            boolean hasMeta = !item.category.isEmpty() || item.rating > 0.1f || !item.openStatus.isEmpty();
            if (hasMeta) {
                LinearLayout metaLine = new LinearLayout(ctx);
                metaLine.setOrientation(LinearLayout.HORIZONTAL);
                metaLine.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams mlLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                mlLp.topMargin = Math.round(2f * d);

                if (item.rating > 0.1f) {
                    SearchGlyphView starIc = new SearchGlyphView(ctx, SearchGlyphView.KIND_STAR, 0xFFFBBF24, d);
                    LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(Math.round(12f * d), Math.round(12f * d));
                    sLp.rightMargin = Math.round(3f * d);
                    metaLine.addView(starIc, sLp);

                    TextView rTv = new TextView(ctx);
                    String rStr = item.reviewCount > 0
                            ? String.format(Locale.US, "%.1f (%d)", item.rating, item.reviewCount)
                            : String.format(Locale.US, "%.1f", item.rating);
                    rTv.setText(rStr);
                    rTv.setTextColor(0xFFFDE68A);
                    rTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
                    rTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                    LinearLayout.LayoutParams rtLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rtLp.rightMargin = Math.round(7f * d);
                    metaLine.addView(rTv, rtLp);
                }

                StringBuilder restMeta = new StringBuilder();
                if (!item.category.isEmpty()) restMeta.append(item.category);
                if (!item.openStatus.isEmpty()) {
                    if (restMeta.length() > 0) restMeta.append("  |  ");
                    restMeta.append(item.openStatus);
                }
                if (restMeta.length() > 0) {
                    boolean closed = item.openStatus.startsWith("ปิด") || item.openStatus.startsWith("Closed");
                    TextView mTv = new TextView(ctx);
                    mTv.setText(restMeta.toString());
                    mTv.setTextColor(!item.openStatus.isEmpty() && item.category.isEmpty()
                            ? (closed ? 0xFFFCA5A5 : 0xFF6EE7B7) : 0xFFA2BDD8);
                    mTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                    mTv.setSingleLine(true);
                    mTv.setEllipsize(TextUtils.TruncateAt.END);
                    metaLine.addView(mTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                }
                txtCol.addView(metaLine, mlLp);
            }

            if (item.subtitle != null && !item.subtitle.isEmpty()) {
                TextView subTv = new TextView(ctx);
                subTv.setText(item.subtitle);
                subTv.setTextColor(0xFF90A6BC);
                subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                subTv.setSingleLine(true);
                subTv.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                subLp.topMargin = Math.round(1.5f * d);
                txtCol.addView(subTv, subLp);
            }

            row.addView(txtCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (!item.isQuerySuggestion && item.distanceMeters >= 0f) {
                TextView distTv = new TextView(ctx);
                distTv.setText(NativeRouteManager.formatDistanceTh(item.distanceMeters));
                distTv.setTextColor(0xFF66D4FF);
                distTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
                distTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
                distTv.setPadding(Math.round(10f * d), 0, 0, 0);
                row.addView(distTv);
            }

            row.setOnClickListener(v -> {
                if (onPick != null) onPick.onDestinationChosen(item);
            });

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = Math.round(7f * d);
            container.addView(row, rowLp);
        }
    }

    private static TextView makeTileButton(
            Context ctx, String text, int topCol, int botCol, int strokeColor, float d) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Math.round(15f * d), Math.round(9.5f * d), Math.round(15f * d), Math.round(9.5f * d));
        tv.setBackground(makeInteractiveTileBg(10f * d, topCol, botCol, strokeColor, d));
        return tv;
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

    private static void hideKeyboard(Activity act, View v) {
        try {
            InputMethodManager imm = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && v != null) {
                imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {}
    }

    private static final class HeaderSlashView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        HeaderSlashView(Context ctx) {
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

    private static final class SearchGlyphView extends View {
        static final int KIND_CLOSE = 0;
        static final int KIND_LENS = 1;
        static final int KIND_PIN = 2;
        static final int KIND_STAR = 3;

        private final int kind;
        private final float density;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        SearchGlyphView(Context ctx, int kind, int color, float d) {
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
            stroke.setStrokeWidth(Math.max(1.65f, 1.75f * density));

            if (kind == KIND_CLOSE) {
                float r = s * 0.22f;
                c.drawLine(cx - r, cy - r, cx + r, cy + r, stroke);
                c.drawLine(cx + r, cy - r, cx - r, cy + r, stroke);
            } else if (kind == KIND_LENS) {
                float r = s * 0.36f;
                float lcx = cx - r * 0.18f;
                float lcy = cy - r * 0.18f;
                float lr = r * 0.70f;
                c.drawCircle(lcx, lcy, lr, stroke);
                c.drawLine(lcx + lr * 0.72f, lcy + lr * 0.72f, cx + r * 0.96f, cy + r * 0.96f, stroke);
            } else if (kind == KIND_STAR) {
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
            } else {
                float r = s * 0.26f;
                float headCy = cy - r * 0.22f;
                c.drawCircle(cx, headCy, r * 0.78f, stroke);
                path.reset();
                path.moveTo(cx - r * 0.62f, headCy + r * 0.44f);
                path.lineTo(cx, cy + r * 1.08f);
                path.lineTo(cx + r * 0.62f, headCy + r * 0.44f);
                c.drawPath(path, stroke);
                c.drawCircle(cx, headCy, r * 0.26f, fill);
            }
        }
    }
}
