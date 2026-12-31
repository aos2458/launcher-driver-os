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
 * Kenwood + Pioneer Smoked-Glass Destination Search Cockpit (beta gmap 14).
 * - Matches Driver-OS Home Widgets & TrafficReportDialog 1:1 (neutral smoked obsidian glass,
 *   frosted 1px hairline borders, etched dividers, bespoke vector search/pin/close glyphs, zero AI slop)
 * - Instant Thai & English place search (Photon + Nominatim)
 * - 1-tap automotive POI category tiles + persisted recent destinations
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
        GradientDrawable panelBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xEA0D121B, 0xF2070A10, 0xF605070C});
        panelBg.setCornerRadius(16f * d);
        panelBg.setStroke(Math.max(1, Math.round(1.2f * d)), 0x3EFFFFFF);
        root.setBackground(panelBg);

        // 1. Header Row: Driver-OS "//" Emblem + Title + Optional External Maps Tile + Vector Close Tile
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
        hdrTitle.setTextColor(0xFFF6F9FC);
        hdrTitle.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        hdrTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        hdrTitle.setSingleLine(true);
        hdrTitle.setEllipsize(TextUtils.TruncateAt.END);
        hdrRow.addView(hdrTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView extMapBtn = null;
        if (onOpenExternalMap != null) {
            extMapBtn = makeTileButton(activity, "เปิดแอพ Maps", 0x20FFFFFF, 0x14070B12, 0x36FFFFFF, d);
            extMapBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            extMapBtn.setTextColor(0xFF72D0FF);
            extMapBtn.setPadding(Math.round(12f * d), Math.round(7f * d), Math.round(12f * d), Math.round(7f * d));
            LinearLayout.LayoutParams empLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            empLp.leftMargin = Math.round(8f * d);
            hdrRow.addView(extMapBtn, empLp);
        }

        int closeSz = Math.round(36f * d);
        SearchGlyphView closeBtn = new SearchGlyphView(activity, SearchGlyphView.KIND_CLOSE, 0xFFE8EFF6, d);
        closeBtn.setBackground(makeInteractiveTileBg(10f * d, 0x1EFFFFFF, 0x14070B12, 0x36FFFFFF, d));
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(closeSz, closeSz);
        cbLp.leftMargin = Math.round(8f * d);
        hdrRow.addView(closeBtn, cbLp);

        root.addView(hdrRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Etched Horizontal Header Divider
        View headerDiv = new View(activity);
        headerDiv.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x08FFFFFF, 0x2EFFFFFF, 0x08FFFFFF}));
        LinearLayout.LayoutParams hdLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(1f * d)));
        hdLp.topMargin = Math.round(11f * d);
        hdLp.bottomMargin = Math.round(11f * d);
        root.addView(headerDiv, hdLp);

        // 2. Search Input Bar (recessed smoked-glass socket + vector lens + primary Pioneer Ice-Blue CTA)
        LinearLayout searchRow = new LinearLayout(activity);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout inputBox = new LinearLayout(activity);
        inputBox.setOrientation(LinearLayout.HORIZONTAL);
        inputBox.setGravity(Gravity.CENTER_VERTICAL);
        inputBox.setPadding(Math.round(12f * d), 0, Math.round(10f * d), 0);
        GradientDrawable inputBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x58060A12, 0x7A04070D});
        inputBg.setCornerRadius(11f * d);
        inputBg.setStroke(Math.max(1, Math.round(1.1f * d)), 0x38FFFFFF);
        inputBox.setBackground(inputBg);

        SearchGlyphView lensIc = new SearchGlyphView(activity, SearchGlyphView.KIND_LENS, 0xFF8CA4BE, d);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(Math.round(18f * d), Math.round(18f * d));
        lLp.rightMargin = Math.round(9f * d);
        inputBox.addView(lensIc, lLp);

        final EditText input = new EditText(activity);
        input.setHint("ค้นหาสถานที่ (เช่น เซ็นทรัล, ปั๊ม ปตท.)");
        input.setHintTextColor(0xFF7B8FA6);
        input.setTextColor(0xFFF6F9FC);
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
        statusTv.setTextColor(0xFF8CA2B8);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        statusTv.setPadding(Math.round(2f * d), Math.round(4f * d), 0, Math.round(6f * d));
        statusTv.setText("ปลายทางล่าสุด | กดค้างบนแผนที่เพื่อปักหมุดได้ทันที");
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
                    ? "พิมพ์ชื่อสถานที่หรือเลือกหมวดด้านบน | กดค้างบนแผนที่เพื่อปักหมุดได้ทันที"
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
                    statusTv.setText(errMsg != null && !errMsg.isEmpty() ? errMsg : "ไม่พบสถานที่ที่ค้นหา");
                    resultsBox.removeAllViews();
                    return;
                }
                statusTv.setText("ผลการค้นหา (" + results.size() + ") | แตะเพื่อคำนวณเส้นทาง");
                populateRows(activity, resultsBox, results, d, item -> {
                    hideKeyboard(activity, input);
                    dlg.dismiss();
                    if (listener != null) listener.onDestinationChosen(item);
                });
            });
        };

        for (final String[] poi : QUICK_POIS) {
            TextView chip = makeTileButton(activity, poi[0], 0x1CFFFFFF, 0x1206090F, 0x2CFFFFFF, d);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            chip.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            chip.setTextColor(0xFFE6EFF8);
            chip.setPadding(Math.round(12f * d), Math.round(7f * d), Math.round(12f * d), Math.round(7f * d));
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
            lp.width = Math.min(Math.round(screenW * 0.82f), Math.round(790f * d));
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
            row.setBackground(makeInteractiveTileBg(11f * d, 0x18FFFFFF, 0x1006090F, 0x26FFFFFF, d));

            int pinSz = Math.round(28f * d);
            SearchGlyphView pinIc = new SearchGlyphView(ctx, SearchGlyphView.KIND_PIN, 0xFF56CCFF, d);
            GradientDrawable pinBg = new GradientDrawable();
            pinBg.setColor(0x4C060A12);
            pinBg.setCornerRadius(7f * d);
            pinBg.setStroke(Math.max(1, Math.round(1f * d)), 0x22FFFFFF);
            pinIc.setBackground(pinBg);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(pinSz, pinSz);
            plp.rightMargin = Math.round(10f * d);
            row.addView(pinIc, plp);

            LinearLayout txtCol = new LinearLayout(ctx);
            txtCol.setOrientation(LinearLayout.VERTICAL);

            TextView titleTv = new TextView(ctx);
            titleTv.setText(item.name);
            titleTv.setTextColor(0xFFF4F8FC);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            titleTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            txtCol.addView(titleTv);

            if (item.subtitle != null && !item.subtitle.isEmpty()) {
                TextView subTv = new TextView(ctx);
                subTv.setText(item.subtitle);
                subTv.setTextColor(0xFF8EA2B8);
                subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                subTv.setSingleLine(true);
                subTv.setEllipsize(TextUtils.TruncateAt.END);
                txtCol.addView(subTv);
            }

            row.addView(txtCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView distTv = new TextView(ctx);
            distTv.setText(NativeRouteManager.formatDistanceTh(item.distanceMeters));
            distTv.setTextColor(0xFF66D4FF);
            distTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            distTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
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
            } else {
                // Crisp architectural destination pin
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
