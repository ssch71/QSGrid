/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.RelativeLayout;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 플립 커버 화면 퀵패널 (View 기반, com.android.systemui.qp.Subscreen*).
 *
 * 근거 (One UI 9.0 SystemUI 디컴파일):
 * - SubroomQuickSettingsQSPanelBaseView: 커버 퀵패널. 아래에 footer_page_indicator(SecPageIndicator)
 * - SubscreenPagedTileLayout(ViewPager).onMeasure: 페이지 수를 "타일 개수 / 16" 으로 계산하는데
 *   배치는 칸 수(미디어 3칸, 밝기 3~4칸)로 해서, 타일이 많으면 페이지가 모자라 남는 타일을 버림
 *   ("distributeTiles: no page available"). -> 칸 수 기준으로 페이지를 만들어 다시 나눔.
 * - SubscreenQsPanelControllerBase.setTiles: 타일 개수가 같으면 바로 return 해서 순서만 바뀐 건 반영 안 됨.
 * - SubscreenQSHostAdapter(커버 전용 QSHost): getSpecs / getTiles / changeTilesByUser / getDefaultTileList
 * - 순정에는 커버 퀵패널 편집 화면이 없음 -> 아래에 편집 버튼 + CoverEditor
 */
final class CoverQs {
    static final String QP = "com.android.systemui.qp.";
    private static final String PAGED = QP + "SubscreenPagedTileLayout";
    private static final String TILE_LAYOUT = QP + "SubscreenTileLayout";
    private static final String PANEL = QP + "SubroomQuickSettingsQSPanelBaseView";
    private static final String CONTROLLER = QP + "SubscreenQsPanelControllerBase";
    private static final String MAIN_HOST = "com.android.systemui.qs.QSHostAdapter";
    private static final String SYSUI = "com.android.systemui";

    static final String MEDIA = "sub_media_panel";
    static final String BRIGHTNESS = "sub_brightness";

    static volatile boolean pagingFix = true;
    static volatile boolean editButton = true;

    /* 패널 뷰 -> 컨트롤러 */
    private static final Map<Object, Object> controllers = new WeakHashMap<>();
    /* 패널 뷰 -> 편집 버튼 */
    private static final Map<View, TextView> buttons = new WeakHashMap<>();
    static volatile java.lang.ref.WeakReference<Object> mainHost = new java.lang.ref.WeakReference<>(null);

    private static Method getColumnSpan;

    private CoverQs() {}

    static void log(String s) {
        Hooks.log(s);
        android.util.Log.i("QSGrid", s);
    }

    static void install(ClassLoader cl) {
        if (Refl.findClassIfExists(PAGED, cl) == null) return; // 커버 화면 없는 기기
        int n = 0;
        try {
            getColumnSpan = Refl.findClass(TILE_LAYOUT, cl).getDeclaredMethod("getColumnSpan",
                    Refl.findClass("com.android.systemui.qs.QSPanelControllerBase$TileRecord", cl));
            getColumnSpan.setAccessible(true);
        } catch (Throwable t) {
            log("cover span lookup failed: " + t);
        }
        n += hookPaging(cl);
        n += hookIndicator(cl);
        n += hookPanel(cl);
        n += hookController(cl);
        n += hookMainHost(cl);
        log("cover qs hooks: " + n);
    }

    /* ---------- 칸 넘치면 다음 페이지로 ---------- */
    private static int hookPaging(ClassLoader cl) {
        try {
            Class<?> c = Refl.findClass(PAGED, cl);
            Hooks.findAndHookMethod(c, "onMeasure", int.class, int.class, new MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!pagingFix) return;
                    try {
                        distribute((ViewGroup) param.thisObject, (int) param.args[0]);
                    } catch (Throwable t) {
                        log("cover distribute failed: " + t);
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            log("cover paging hook failed: " + t);
            return 0;
        }
    }

    static boolean isSpecial(String spec) {
        return MEDIA.equals(spec) || BRIGHTNESS.equals(spec);
    }

    private static int span(Object record) {
        try {
            return (int) getColumnSpan.invoke(null, record);
        } catch (Throwable t) {
            return 1;
        }
    }

    private static String specOf(Object record) {
        return (String) Refl.callMethod(Refl.getObjectField(record, "tile"), "getTileSpec");
    }

    /**
     * 순정 onMeasure 의 나누기 부분을 칸 수 기준으로 대신 함. 끝나면 mDistributeTiles=false,
     * mLastMax* 를 맞춰 두어 순정 코드는 나누기를 건너뛰고 측정만 함.
     */
    @SuppressWarnings("unchecked")
    private static void distribute(ViewGroup pl, int widthSpec) {
        int pageH = Refl.getIntField(pl, "mPageHeight");
        int w = View.MeasureSpec.getSize(widthSpec);
        boolean need = Refl.getBooleanField(pl, "mDistributeTiles")
                || Refl.getIntField(pl, "mLastMaxHeight") != pageH
                || Refl.getIntField(pl, "mLastMaxWidth") != w;
        if (!need) return;
        List<Object> pages = (List<Object>) Refl.getObjectField(pl, "mPages");
        List<Object> tiles = (List<Object>) Refl.getObjectField(pl, "mTiles");
        if (pages.isEmpty()) return;

        Object p0 = pages.get(0);
        int rows = Math.max(1, Refl.getIntField(p0, "mMaxAllowedRows"));
        int cols = 4;
        int cells = rows * cols;
        int specialSpan = 0, regular = 0;
        for (Object t : tiles) {
            if (isSpecial(specOf(t))) specialSpan += span(t);
            else regular++;
        }
        int cap0 = Math.max(0, cells - specialSpan);
        int extra = Math.max(0, regular - cap0);
        int count = 1 + (extra + cells - 1) / cells;

        Refl.setBooleanField(pl, "mDistributeTiles", false);
        Refl.setIntField(pl, "mLastMaxHeight", pageH);
        Refl.setIntField(pl, "mLastMaxWidth", w);

        for (Object p : pages) ((ViewGroup) p).removeAllViews();
        int before = pages.size();
        if (before != count) {
            Context ctx = pl.getContext();
            int layout = ctx.getResources().getIdentifier("qs_subscreen_paged_page", "layout", SYSUI);
            while (pages.size() < count && layout != 0) {
                Object page = LayoutInflater.from(ctx).inflate(layout, pl, false);
                Refl.setIntField(page, "mColumns", cols);
                pages.add(page);
            }
            while (pages.size() > count) pages.remove(pages.size() - 1);
        }

        int page = 0, used = 0, cap = cap0;
        for (Object t : tiles) {
            if (isSpecial(specOf(t))) {
                Refl.callMethod(p0, "addTile", t);
                continue;
            }
            if (used >= cap) {
                page++;
                used = 0;
                cap = cells;
            }
            if (page >= pages.size()) break;
            Refl.callMethod(pages.get(page), "addTile", t);
            used++;
        }
        for (Object p : pages) {
            Refl.setIntField(p, "mRows", rows);
            Refl.setIntField(p, "mColumns", cols);
            Refl.setIntField(p, "mTileLayoutHeight", pageH);
        }
        if (before != pages.size()) {
            Object adapter = Refl.getObjectField(pl, "mAdapter");
            Object indicator = Refl.getObjectField(pl, "mPageIndicator");
            if (indicator != null) Refl.callMethod(indicator, "setNumPages", pages.size());
            Refl.callMethod(pl, "setAdapter", adapter);
            Refl.callMethod(adapter, "notifyDataSetChanged");
            int restore = Refl.getIntField(pl, "mPageToRestore");
            if (restore != -1) {
                Refl.callMethod(pl, "setCurrentItem", restore, false);
                Refl.setIntField(pl, "mPageToRestore", -1);
            } else if (Refl.getIntField(pl, "mLayoutDirection") == View.LAYOUT_DIRECTION_RTL) {
                Refl.callMethod(pl, "setCurrentItem", 0, false);
            }
            if (indicator != null) updateFooter(pl, indicator);
            log("cover pages " + before + " -> " + pages.size() + " (tiles=" + tiles.size()
                    + " specialSpan=" + specialSpan + " cells=" + cells + ")");
        }
    }

    /* ---------- 아래 줄: 페이지 점 + 편집 버튼 ---------- */
    private static int hookIndicator(ClassLoader cl) {
        try {
            Class<?> c = Refl.findClass(PAGED, cl);
            Hooks.hookAllMethods(c, "setPageIndicator", new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args[0] != null) updateFooter((View) param.thisObject, param.args[0]);
                }
            });
            return 1;
        } catch (Throwable t) {
            log("cover indicator hook failed: " + t);
            return 0;
        }
    }

    /** 페이지가 1개면 점은 숨기고(자리는 유지) 편집 버튼이 보이게 아래 줄을 항상 켬 */
    private static void updateFooter(View pager, Object indicator) {
        try {
            List<?> pages = (List<?>) Refl.getObjectField(pager, "mPages");
            View ind = (View) indicator;
            ind.setVisibility(pages.size() > 1 ? View.VISIBLE : View.INVISIBLE);
            if (ind.getParent() instanceof View) {
                View footer = (View) ind.getParent();
                if (editButton || pages.size() > 1) footer.setVisibility(View.VISIBLE);
                footer.post(() -> avoidCutout(footer));
            }
        } catch (Throwable t) {
            log("cover footer: " + t);
        }
    }

    private static int hookPanel(ClassLoader cl) {
        int n = 0;
        try {
            Class<?> c = Refl.findClass(PANEL, cl);
            Hooks.findAndHookMethod(c, "onFinishInflate", new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        addEditButton((ViewGroup) param.thisObject);
                    } catch (Throwable t) {
                        log("cover edit button failed: " + t);
                    }
                }
            });
            n++;
            Hooks.findAndHookMethod(c, "onDetachedFromWindow", new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    CoverEditor.close((View) param.thisObject, false);
                }
            });
            n++;
        } catch (Throwable t) {
            log("cover panel hook failed: " + t);
        }
        return n;
    }

    private static void addEditButton(ViewGroup panel) {
        Context ctx = panel.getContext();
        Resources res = ctx.getResources();
        int id = res.getIdentifier("footer_page_indicator", "id", SYSUI);
        View ind = id != 0 ? panel.findViewById(id) : null;
        if (ind == null || !(ind.getParent() instanceof RelativeLayout)) {
            log("cover footer not found (indicator=" + ind + ")");
            return;
        }
        RelativeLayout footer = (RelativeLayout) ind.getParent();
        float dp = res.getDisplayMetrics().density;

        TextView b = new TextView(ctx);
        b.setText(Labels.edit());
        b.setTextColor(0xFFFFFFFF);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setTypeface(android.graphics.Typeface.create("sec", android.graphics.Typeface.BOLD));
        b.setGravity(Gravity.CENTER);
        b.setPadding((int) (14 * dp), 0, (int) (14 * dp), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x33FFFFFF);
        bg.setCornerRadius(14 * dp);
        b.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x40FFFFFF), bg, null));
        b.setOnClickListener(v -> CoverEditor.open(panel));
        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, (int) (28 * dp));
        lp.addRule(RelativeLayout.ALIGN_PARENT_START); // 플립5/6 커버는 오른쪽 아래가 카메라라 왼쪽부터
        lp.addRule(RelativeLayout.CENTER_VERTICAL);
        lp.setMarginStart((int) (6 * dp));
        lp.setMarginEnd((int) (6 * dp));
        footer.addView(b, lp);
        footer.setMinimumHeight((int) (34 * dp));
        footer.setVisibility(editButton ? View.VISIBLE : footer.getVisibility());
        b.setVisibility(editButton ? View.VISIBLE : View.GONE);
        buttons.put(panel, b);
        footer.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> avoidCutout(footer));
        log("cover edit button added");
    }

    static void onPrefs() {
        for (Map.Entry<View, TextView> e : buttons.entrySet()) {
            TextView b = e.getValue();
            b.post(() -> {
                b.setVisibility(editButton ? View.VISIBLE : View.GONE);
                if (editButton && b.getParent() instanceof View) ((View) b.getParent()).setVisibility(View.VISIBLE);
            });
        }
    }

    /**
     * 아래 줄이 화면 밖(플립5 커버는 카메라 부분이 DisplayShape 로 잘려 있음)이나 컷아웃에 걸리면
     * 편집 버튼은 반대쪽 끝으로, 페이지 점은 보이는 구간 가운데로 옮김.
     */
    static void avoidCutout(View footer) {
        if (!(footer instanceof ViewGroup) || footer.getWidth() == 0) return;
        ViewGroup g = (ViewGroup) footer;
        float dp = footer.getResources().getDisplayMetrics().density;
        Visible vis = new Visible(footer);
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c.getWidth() == 0) continue;
            float top = c.getTop(), bottom = c.getBottom();
            if (c instanceof TextView && buttons.containsValue(c)) {
                RelativeLayout.LayoutParams lp = (RelativeLayout.LayoutParams) c.getLayoutParams();
                float m = 6 * dp, w = c.getWidth();
                boolean endOk = vis.clear(footer.getWidth() - m - w, footer.getWidth() - m, top, bottom);
                boolean startOk = vis.clear(m, m + w, top, bottom);
                boolean atEnd = lp.getRule(RelativeLayout.ALIGN_PARENT_END) != 0;
                // 화면 모양을 못 읽으면 플립5/6 커버(오른쪽 아래 카메라)에 맞춰 왼쪽에 둠
                boolean wantEnd = vis.known() ? (endOk || !startOk) : false;
                if (wantEnd != atEnd) {
                    lp.removeRule(wantEnd ? RelativeLayout.ALIGN_PARENT_START : RelativeLayout.ALIGN_PARENT_END);
                    lp.addRule(wantEnd ? RelativeLayout.ALIGN_PARENT_END : RelativeLayout.ALIGN_PARENT_START);
                    lp.setMarginStart((int) m);
                    lp.setMarginEnd((int) m);
                    c.setLayoutParams(lp);
                    log("cover edit button -> " + (wantEnd ? "end" : "start") + " (endOk=" + endOk + " startOk=" + startOk + ")");
                }
            } else {
                // 페이지 점: 보이는 가장 넓은 구간 가운데 (편집 버튼 자리는 뺌)
                float left = c.getLeft(), right = c.getRight();
                float[] span = vis.widestSpan(top, bottom, buttonBounds(g), footer.getWidth());
                if (span == null || span[1] - span[0] < c.getWidth()) {
                    c.setTranslationX(0);
                    continue;
                }
                float center = (left + right) / 2f;
                float want = center - c.getWidth() / 2f >= span[0] && center + c.getWidth() / 2f <= span[1]
                        ? center : (span[0] + span[1]) / 2f;
                c.setTranslationX(want - center);
            }
        }
    }

    private static float[] buttonBounds(ViewGroup g) {
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c instanceof TextView && buttons.containsValue(c) && c.getVisibility() == View.VISIBLE) {
                float pad = 8 * g.getResources().getDisplayMetrics().density;
                return new float[]{c.getLeft() - pad, c.getRight() + pad};
            }
        }
        return null;
    }

    /** 화면에서 실제로 보이는 곳인지: DisplayShape(Android 14+) 안 + 컷아웃 밖 */
    static final class Visible {
        private final android.graphics.Region shape;
        private final List<float[]> cut;
        private final int[] loc = new int[2];
        private final float step;

        Visible(View v) {
            v.getLocationInWindow(loc);
            step = 4 * v.getResources().getDisplayMetrics().density;
            android.graphics.Region r = null;
            List<float[]> cuts = new ArrayList<>();
            try {
                WindowInsets wi = v.getRootWindowInsets();
                if (wi != null && android.os.Build.VERSION.SDK_INT >= 34) {
                    android.view.DisplayShape ds = wi.getDisplayShape();
                    if (ds != null) {
                        android.graphics.Path path = ds.getPath();
                        r = new android.graphics.Region();
                        r.setPath(path, new android.graphics.Region(-100000, -100000, 100000, 100000));
                        if (r.isEmpty()) r = null;
                    }
                }
                DisplayCutout dc = wi == null ? null : wi.getDisplayCutout();
                if (dc != null) {
                    for (Rect b : dc.getBoundingRects()) {
                        cuts.add(new float[]{b.left, b.top, b.right, b.bottom});
                    }
                }
            } catch (Throwable t) {
                log("cover display shape: " + t);
            }
            shape = r;
            cut = cuts;
        }

        /** 뷰 좌표 (x, y) 가 보이는 곳인지 */
        boolean ok(float x, float y) {
            float wx = x + loc[0], wy = y + loc[1];
            if (shape != null && !shape.contains((int) wx, (int) wy)) return false;
            for (float[] c : cut) {
                if (wx >= c[0] && wx <= c[2] && wy >= c[1] && wy <= c[3]) return false;
            }
            return true;
        }

        /** [l, r] x [t, b] 사각형이 모두 보이는지 (테두리 표본) */
        boolean clear(float l, float r, float t, float b) {
            for (float x = l; x <= r; x += step) {
                if (!ok(x, t) || !ok(x, b) || !ok(x, (t + b) / 2f)) return false;
            }
            return ok(r, t) && ok(r, b);
        }

        boolean known() {
            return shape != null || !cut.isEmpty();
        }

        /** 높이 [t, b] 줄, 가로 [0, width] 에서 보이는 가장 넓은 구간 (exclude 구간 제외) */
        float[] widestSpan(float t, float b, float[] exclude, float width) {
            float[] best = null;
            float start = -1;
            for (float x = 0; x <= width + step; x += step) {
                boolean good = x <= width && ok(x, t) && ok(x, b) && ok(x, (t + b) / 2f)
                        && (exclude == null || x < exclude[0] || x > exclude[1]);
                if (good) {
                    if (start < 0) start = x;
                } else if (start >= 0) {
                    float end = Math.min(x, width);
                    if (best == null || end - start > best[1] - best[0]) best = new float[]{start, end};
                    start = -1;
                }
            }
            return best;
        }
    }

    /* ---------- 컨트롤러 / 호스트 ---------- */
    private static int hookController(ClassLoader cl) {
        int n = 0;
        try {
            Class<?> c = Refl.findClass(CONTROLLER, cl);
            for (java.lang.reflect.Constructor<?> k : c.getDeclaredConstructors()) {
                Hooks.hookMethod(k, new MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args.length > 0 && param.args[0] != null) {
                            synchronized (controllers) {
                                controllers.put(param.args[0], param.thisObject);
                            }
                        }
                    }
                });
                n++;
            }
            // 순서만 바뀌어도 다시 그리게
            Hooks.findAndHookMethod(c, "setTiles", new MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object host = Refl.getObjectField(param.thisObject, "mSubScreenTileHost");
                        if (host == null) return;
                        List<?> records = (List<?>) Refl.getObjectField(param.thisObject, "mSubscreenRecords");
                        List<Object> tiles = new ArrayList<>((java.util.Collection<?>) Refl.callMethod(host, "getTiles"));
                        if (tiles.size() != records.size() || tiles.isEmpty()) return;
                        for (int i = 0; i < tiles.size(); i++) {
                            if (Refl.getObjectField(records.get(i), "tile") != tiles.get(i)) {
                                Refl.callMethod(param.thisObject, "removeAllTileViews");
                                log("cover tiles reordered, rebuilding");
                                return;
                            }
                        }
                    } catch (Throwable t) {
                        log("cover setTiles: " + t);
                    }
                }
            });
            n++;
        } catch (Throwable t) {
            log("cover controller hook failed: " + t);
        }
        return n;
    }

    static Object controllerOf(View panel) {
        synchronized (controllers) {
            return controllers.get(panel);
        }
    }

    private static int hookMainHost(ClassLoader cl) {
        Class<?> c = Refl.findClassIfExists(MAIN_HOST, cl);
        if (c == null) return 0;
        int n = 0;
        for (java.lang.reflect.Constructor<?> k : c.getDeclaredConstructors()) {
            try {
                Hooks.hookMethod(k, new MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        mainHost = new java.lang.ref.WeakReference<>(param.thisObject);
                    }
                });
                n++;
            } catch (Throwable t) {
                log("cover main host hook failed: " + t);
            }
        }
        return n;
    }

    /** 시스템 언어에 맞춘 짧은 글자 (SystemUI 프로세스라 모듈 리소스를 쓰지 않음) */
    static final class Labels {
        private static String lang() {
            java.util.Locale l = java.util.Locale.getDefault();
            if ("zh".equals(l.getLanguage())) {
                boolean hant = "Hant".equals(l.getScript()) || "TW".equals(l.getCountry())
                        || "HK".equals(l.getCountry()) || "MO".equals(l.getCountry());
                return hant ? "zh-Hant" : "zh";
            }
            return l.getLanguage();
        }

        private static String pick(String ko, String ja, String zh, String zhHant, String en) {
            switch (lang()) {
                case "ko": return ko;
                case "ja": return ja;
                case "zh": return zh;
                case "zh-Hant": return zhHant;
                default: return en;
            }
        }

        static String edit() { return pick("편집", "編集", "编辑", "編輯", "Edit"); }
        static String done() { return pick("완료", "完了", "完成", "完成", "Done"); }
        static String reset() { return pick("초기화", "リセット", "重置", "重設", "Reset"); }
        static String available() { return pick("추가할 수 있는 버튼", "追加できるボタン", "可添加的按钮", "可新增的按鈕", "Available buttons"); }
        static String media() { return pick("미디어", "メディア", "媒体", "媒體", "Media"); }
        static String brightness() { return pick("밝기", "明るさ", "亮度", "亮度", "Brightness"); }
        static String hint() { return pick("눌러서 빼기 · 길게 눌러 옮기기", "タップで削除・長押しで移動", "点按移除 · 长按移动", "點按移除 · 長按移動", "Tap to remove · Hold to move"); }
    }
}
