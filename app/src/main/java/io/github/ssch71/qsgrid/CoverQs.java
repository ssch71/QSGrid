/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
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
 * - 순정에는 커버 퀵패널 편집 화면이 없음 -> 아래에 편집 버튼 + 내부 화면 편집과 같은 모양의 CoverEditor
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
        n += hookSpans(cl);
        n += hookIndicator(cl);
        n += hookPanel(cl);
        n += hookController(cl);
        n += hookMainHost(cl);
        n += hookPagerFeel(cl);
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

    private static String lastOrder;
    static volatile int lastCellHeight, lastVGap;

    /**
     * 부팅 때 순정이 타일을 만들어지는 순서대로(미디어·밝기 같은 칸이 늦게) 넣어서 저장한 순서와 달라짐.
     * 저장된 순서(Secure sysui_sub_qs_tiles)대로 다시 줄 세움. 목록에 없는 건 뒤에 원래 순서로.
     */
    static final String ORDER_KEY = "qsgrid_cover_order";

    /** 편집에서 정한 순서를 따로 저장 (재시작 후 순정 목록 순서가 달라도 이 순서로 배치) */
    static void saveOrder(Context ctx, List<String> order) {
        try {
            android.provider.Settings.Secure.putString(ctx.getContentResolver(), ORDER_KEY, TextUtils.join(",", order));
        } catch (Throwable t) {
            log("cover order save: " + t);
        }
    }

    /** 순정 커버 타일 목록(Secure sysui_sub_qs_tiles)을 편집 결과로 맞춤 */
    static void writeTileList(Context ctx, List<String> order) {
        try {
            String v = TextUtils.join(",", order);
            String cur = android.provider.Settings.Secure.getString(ctx.getContentResolver(), "sysui_sub_qs_tiles");
            if (!v.equals(cur)) {
                android.provider.Settings.Secure.putString(ctx.getContentResolver(), "sysui_sub_qs_tiles", v);
                log("cover tile list written: " + v + " (was " + cur + ")");
            }
        } catch (Throwable t) {
            log("cover tile list write: " + t);
        }
    }

    /** 편집에서 정한 순서대로 (없는 건 뒤에 원래 순서) */
    static List<String> inSavedOrder(Context ctx, List<String> specs) {
        List<String> out = new ArrayList<>(specs);
        try {
            String mine = android.provider.Settings.Secure.getString(ctx.getContentResolver(), ORDER_KEY);
            if (mine == null || mine.isEmpty()) return out;
            java.util.HashMap<String, Integer> idx = new java.util.HashMap<>();
            String[] parts = mine.split(",");
            for (int i = 0; i < parts.length; i++) idx.putIfAbsent(parts[i], i);
            out.sort((x, y) -> Integer.compare(idx.getOrDefault(x, 100000 + specs.indexOf(x)),
                    idx.getOrDefault(y, 100000 + specs.indexOf(y))));
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void sortBySaved(Context ctx, List<Object> tiles) {
        try {
            if (tiles.size() < 2) return;
            // 저장된 순서: 편집에서 정한 순서, 없으면 커버 타일 호스트 getSpecs, 그다음 Secure 목록
            List<String> saved = new ArrayList<>();
            String mine = android.provider.Settings.Secure.getString(ctx.getContentResolver(), ORDER_KEY);
            if (mine != null && !mine.isEmpty()) for (String x : mine.split(",")) saved.add(x);
            if (saved.isEmpty()) synchronized (controllers) {
                for (Object c : controllers.values()) {
                    if (!saved.isEmpty()) break;
                    Object host = c != null ? Refl.getObjectField(c, "mSubScreenTileHost") : null;
                    if (host == null) continue;
                    for (Object sp : (List<?>) Refl.callMethod(host, "getSpecs")) saved.add(String.valueOf(sp));
                    if (!saved.isEmpty()) break;
                }
            }
            if (saved.isEmpty()) {
                String v = android.provider.Settings.Secure.getString(ctx.getContentResolver(), "sysui_sub_qs_tiles");
                if (v != null) for (String x : v.split(",")) saved.add(x);
            }
            if (saved.isEmpty()) return;
            java.util.HashMap<String, Integer> idx = new java.util.HashMap<>();
            String[] parts = saved.toArray(new String[0]);
            for (int i = 0; i < parts.length; i++) idx.putIfAbsent(parts[i].trim(), i);
            java.util.IdentityHashMap<Object, Integer> orig = new java.util.IdentityHashMap<>();
            for (int i = 0; i < tiles.size(); i++) orig.put(tiles.get(i), i);
            List<Object> sorted = new ArrayList<>(tiles);
            sorted.sort((x, y) -> {
                Integer a = idx.get(specOf(x)), b = idx.get(specOf(y));
                int ka = a != null ? a : 100000 + orig.get(x), kb = b != null ? b : 100000 + orig.get(y);
                return Integer.compare(ka, kb);
            });
            if (!sorted.equals(tiles)) {
                tiles.clear();
                tiles.addAll(sorted);
            }
        } catch (Throwable t) {
            log("cover sort: " + t);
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
        sortBySaved(pl.getContext(), tiles);
        int[] spans = new int[tiles.size()];
        for (int i = 0; i < spans.length; i++) spans[i] = span(tiles.get(i));
        // 내부 화면처럼 한 장에 다 넣고 세로 스크롤 (옆으로 넘기는 페이지 없음)
        int[] rowsOf = new int[tiles.size()];
        for (int i = 0; i < rowsOf.length; i++) rowsOf[i] = storedRows(specOf(tiles.get(i)));
        int[][] place = pack(spans, rowsOf, cols);
        try {
            StringBuilder o = new StringBuilder();
            for (int i = 0; i < place.length; i++) {
                o.append(specOf(tiles.get(i))).append(':').append(spans[i]).append('x').append(rowsOf[i])
                        .append('@').append(place[i][1]).append(',').append(place[i][2]).append(' ');
            }
            String os = o.toString();
            if (!os.equals(lastOrder)) {
                lastOrder = os;
                log("cover order (loaded=" + spansLoaded + "): " + os);
            }
        } catch (Throwable ignored) {
        }
        int count = 1;
        int contentRows = 1;
        for (int i = 0; i < place.length; i++) contentRows = Math.max(contentRows, place[i][2] + rowsOf[i]);
        int specialSpan = 0;
        for (Object t : tiles) if (isSpecial(specOf(t))) specialSpan += span(t);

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

        for (int i = 0; i < tiles.size(); i++) {
            int pg = place[i][0];
            if (pg >= pages.size()) break;
            Refl.callMethod(pages.get(pg), "addTile", tiles.get(i));
        }
        ((View) pages.get(0)).setTag(TAG_ROWS, contentRows);
        for (Object p : pages) {
            Refl.setIntField(p, "mRows", Math.max(rows, contentRows));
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

    /**
     * 순서대로 줄을 채우고(칸이 모자라면 다음 줄), 줄이 넘치면 다음 페이지. 순정 SubscreenTileLayout 의
     * 줄 채우기와 같은 방식이라 화면 배치와 맞음. 반환: 항목마다 {페이지, 열, 줄}.
     */
    static final int ONE_PAGE_ROWS = 10000;
    private static final int TAG_ROWS = 0x7f0f0002;

    static int[][] flow(int[] spans, int cols, int rows) {
        int[][] out = new int[spans.length][3];
        int page = 0, x = 0, y = 0;
        for (int i = 0; i < spans.length; i++) {
            int sp = Math.max(1, Math.min(cols, spans[i]));
            if (x + sp > cols) {
                x = 0;
                y++;
            }
            if (y >= rows) {
                page++;
                x = 0;
                y = 0;
            }
            out[i][0] = page;
            out[i][1] = x;
            out[i][2] = y;
            x += sp;
            if (x >= cols) {
                x = 0;
                y++;
            }
        }
        return out;
    }

    /* ---------- 버튼 크기: Settings.Secure qsgrid_cover_spans = "spec:칸x줄,..." (예전 "spec:칸" 도 읽음) ---------- */
    static final String SPANS_KEY = "qsgrid_cover_spans";
    private static final java.util.concurrent.ConcurrentHashMap<String, Integer> spans = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<String, Integer> rowSpans = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile boolean spansLoaded;

    static void loadSpans(Context ctx) {
        if (spansLoaded || ctx == null) return;
        try {
            String v = android.provider.Settings.Secure.getString(ctx.getContentResolver(), SPANS_KEY);
            spans.clear();
            rowSpans.clear();
            if (v != null) {
                for (String part : v.split(",")) {
                    int i = part.lastIndexOf(':');
                    if (i <= 0) continue;
                    String spec = part.substring(0, i), size = part.substring(i + 1);
                    try {
                        int x = size.indexOf('x');
                        if (x > 0) {
                            spans.put(spec, Integer.parseInt(size.substring(0, x)));
                            rowSpans.put(spec, Integer.parseInt(size.substring(x + 1)));
                        } else {
                            spans.put(spec, Integer.parseInt(size));
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            spansLoaded = true;
        } catch (Throwable t) {
            log("cover spans load: " + t);
        }
    }

    static Integer storedSpan(String spec) {
        if (!spansLoaded) loadSpans(appContext());
        return spec == null ? null : spans.get(spec);
    }

    static int storedRows(String spec) {
        if (!spansLoaded) loadSpans(appContext());
        if (spec == null) return 1;
        Integer r = rowSpans.get(spec);
        if (MEDIA.equals(spec)) return r != null && r > 1 ? 2 : 1;
        return r == null ? 1 : Math.max(1, Math.min(4, r));
    }

    /** m: spec -> {칸, 줄} (기본 크기와 다른 것만) */
    static void saveSpans(Context ctx, Map<String, int[]> m) {
        spans.clear();
        rowSpans.clear();
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, int[]> e : m.entrySet()) {
            spans.put(e.getKey(), e.getValue()[0]);
            if (e.getValue()[1] > 1) rowSpans.put(e.getKey(), e.getValue()[1]);
            if (sb.length() > 0) sb.append(',');
            sb.append(e.getKey()).append(':').append(e.getValue()[0]).append('x').append(e.getValue()[1]);
        }
        spansLoaded = true;
        try {
            android.provider.Settings.Secure.putString(ctx.getContentResolver(), SPANS_KEY, sb.toString());
        } catch (Throwable t) {
            log("cover spans save: " + t);
        }
    }

    /**
     * 내부 화면처럼 크기가 다른 버튼을 순서대로, 들어갈 수 있는 가장 위·왼쪽 빈 칸에 놓음
     * (2줄짜리 옆 빈칸에 작은 버튼이 들어감). 반환: 항목마다 {0, 열, 줄}.
     */
    static int[][] pack(int[] w, int[] h, int cols) {
        int[][] out = new int[w.length][3];
        List<boolean[]> grid = new ArrayList<>();
        for (int i = 0; i < w.length; i++) {
            int iw = Math.max(1, Math.min(cols, w[i])), ih = Math.max(1, h[i]);
            boolean placed = false;
            for (int y = 0; !placed; y++) {
                for (int x = 0; x + iw <= cols && !placed; x++) {
                    if (free(grid, x, y, iw, ih)) {
                        for (int yy = y; yy < y + ih; yy++) {
                            while (grid.size() <= yy) grid.add(new boolean[cols]);
                            for (int xx = x; xx < x + iw; xx++) grid.get(yy)[xx] = true;
                        }
                        out[i][1] = x;
                        out[i][2] = y;
                        placed = true;
                    }
                }
            }
        }
        return out;
    }

    private static boolean free(List<boolean[]> grid, int x, int y, int w, int h) {
        for (int yy = y; yy < y + h; yy++) {
            if (yy >= grid.size()) continue;
            for (int xx = x; xx < x + w; xx++) if (grid.get(yy)[xx]) return false;
        }
        return true;
    }

    private static Context appContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            return (Context) at.getMethod("currentApplication").invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int hookSpans(ClassLoader cl) {
        int n = 0;
        try {
            Class<?> tl = Refl.findClass(TILE_LAYOUT, cl);
            Hooks.hookAllMethods(tl, "getColumnSpan", new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!spansLoaded) loadSpans(appContext());
                        Integer v = storedSpan(specOf(param.args[0]));
                        if (v != null) param.setResult(Math.max(1, Math.min(4, v)));
                    } catch (Throwable ignored) {
                    }
                }
            });
            n++;
            // 크기가 다른 버튼 배치 (2줄짜리 포함): 순정 한 줄 배치를 대신함
            Hooks.hookAllMethods(tl, "layoutTileRecords", new MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!pagingFix) return;
                    try {
                        layoutPacked((ViewGroup) param.thisObject, (boolean) param.args[1]);
                        param.setResult(null);
                    } catch (Throwable t) {
                        log("cover layout: " + t);
                    }
                }
            });
            n++;
            // 넓은 버튼: 알약 배경 + 왼쪽 아이콘 + 이름 (내부 화면처럼)
            Hooks.findAndHookMethod(tl, "onMeasure", int.class, int.class, new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        styleWide((ViewGroup) param.thisObject);
                    } catch (Throwable t) {
                        log("cover wide style: " + t);
                    }
                }
            });
            n++;
            Class<?> base = Refl.findClass("com.android.systemui.qs.tileimpl.SecQSTileBaseView", cl);
            Hooks.hookAllMethods(base, "handleStateChanged", new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object frame = Refl.getObjectField(param.thisObject, "mIconFrame");
                        View label = ((View) frame).findViewWithTag(WIDE_LABEL);
                        if (label != null) updateLabel(param.thisObject, label, param.args[0]);
                    } catch (Throwable ignored) {
                    }
                }
            });
            n++;
        } catch (Throwable t) {
            log("cover span hooks failed: " + t);
        }
        return n;
    }

    @SuppressWarnings("unchecked")
    private static void layoutPacked(ViewGroup layout, boolean doLayout) {
        List<Object> records = (List<Object>) Refl.getObjectField(layout, "mRecords");
        int cols = Math.max(1, Refl.getIntField(layout, "mColumns"));
        int cellW = Refl.getIntField(layout, "mCellWidth"), cellH = Refl.getIntField(layout, "mCellHeight");
        int mh = Refl.getIntField(layout, "mCellMarginHorizontal"), mv = Refl.getIntField(layout, "mTileVerticalMargin");
        int[] w = new int[records.size()], h = new int[records.size()];
        for (int i = 0; i < w.length; i++) {
            Object r = records.get(i);
            w[i] = span(r);
            h[i] = storedRows(specOf(r));
        }
        int[][] place = pack(w, h, cols);
        boolean rtl = layout.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        for (int i = 0; i < w.length; i++) {
            Object r = records.get(i);
            View tv = (View) Refl.getObjectField(r, "tileView");
            int x = rtl ? cols - place[i][1] - w[i] : place[i][1];
            int left = (cellW + mh) * x;
            int right = left + w[i] * cellW + (w[i] - 1) * mh;
            int top = (cellH + mv) * place[i][2];
            int bottom = top + h[i] * cellH + (h[i] - 1) * mv;
            if (doLayout) tv.layout(left, top, right, bottom);
            else tv.setLeftTopRightBottom(left, top, right, bottom);
            try {
                Refl.callMethod(tv, "setPosition", i);
            } catch (Throwable ignored) {
            }
        }
    }

    private static final String WIDE_LABEL = "qsgrid_wide_label";
    private static final int TAG_ORIG_BG = 0x7f0f0001;

    @SuppressWarnings("unchecked")
    private static void styleWide(ViewGroup layout) {
        List<Object> records = (List<Object>) Refl.getObjectField(layout, "mRecords");
        int cellW = Refl.getIntField(layout, "mCellWidth"), cellH = Refl.getIntField(layout, "mCellHeight");
        int margin = Refl.getIntField(layout, "mCellMarginHorizontal");
        if (cellH > 0) lastCellHeight = cellH;
        lastVGap = Refl.getIntField(layout, "mTileVerticalMargin");
        int gapV = Refl.getIntField(layout, "mTileVerticalMargin");
        float dp = layout.getResources().getDisplayMetrics().density;
        int offColor = 0x40FFFFFF;
        try {
            int id = layout.getResources().getIdentifier("subscreen_qs_tile_round_background_off", "color", SYSUI);
            if (id != 0) offColor = layout.getContext().getColor(id);
        } catch (Throwable ignored) {
        }
        for (Object r : records) {
            String spec = specOf(r);
            Object tv = Refl.getObjectField(r, "tileView");
            if (!(tv instanceof ViewGroup)) continue;
            int sp = span(r);
            int rows = storedRows(spec);
            int width = (sp - 1) * margin + cellW * sp;
            int tallH = rows * cellH + (rows - 1) * gapV;
            if (isSpecial(spec)) {
                styleSpecial((ViewGroup) tv, spec, width, rows > 1 ? tallH : cellH, sp, rows);
                continue;
            }
            android.widget.FrameLayout frame = (android.widget.FrameLayout) Refl.getObjectField(tv, "mIconFrame");
            android.widget.ImageView bg = (android.widget.ImageView) Refl.getObjectField(tv, "mBg");
            View icon = (View) Refl.getObjectField(tv, "mIcon");
            View label = frame.findViewWithTag(WIDE_LABEL);
            if (sp <= 1 && rows <= 1) {
                if (label != null) {
                    frame.removeView(label);
                    Object orig = frame.getTag(TAG_ORIG_BG);
                    frame.setBackground(orig instanceof android.graphics.drawable.Drawable ? (android.graphics.drawable.Drawable) orig : null);
                    for (View v : new View[]{bg, icon}) {
                        android.widget.FrameLayout.LayoutParams l = (android.widget.FrameLayout.LayoutParams) v.getLayoutParams();
                        l.gravity = Gravity.CENTER;
                        l.setMarginStart(0);
                        l.topMargin = 0;
                        v.setLayoutParams(l);
                    }
                }
                continue;
            }
            // 내부 화면처럼: 연한 알약(꺼짐 색) 위에 왼쪽 동그라미 아이콘 + 이름·상태
            int d = bg.getLayoutParams().width > 1 ? bg.getLayoutParams().width : cellH;
            boolean tall = rows > 1;
            int height = tall ? tallH : d;
            int c = Math.round(d * 0.84f);
            int inset = (d - c) / 2;
            if (frame.getTag(TAG_ORIG_BG) == null) frame.setTag(TAG_ORIG_BG, frame.getBackground() != null ? frame.getBackground() : "none");
            GradientDrawable pill = new GradientDrawable();
            pill.setColor(offColor);
            pill.setCornerRadius(tall ? Math.min(d / 2f, 26 * dp) : d / 2f);
            frame.setBackground(pill);
            int pad = tall ? (int) (10 * dp) : inset;
            for (View v : new View[]{bg, icon}) {
                android.widget.FrameLayout.LayoutParams l = (android.widget.FrameLayout.LayoutParams) v.getLayoutParams();
                l.width = c;
                l.height = c;
                l.gravity = tall ? Gravity.START | Gravity.TOP : Gravity.START | Gravity.CENTER_VERTICAL;
                l.setMarginStart(pad);
                l.topMargin = tall ? pad : 0;
                v.setLayoutParams(l);
            }
            android.widget.LinearLayout box = (android.widget.LinearLayout) label;
            if (box == null) {
                box = new android.widget.LinearLayout(frame.getContext());
                box.setOrientation(android.widget.LinearLayout.VERTICAL);
                box.setTag(WIDE_LABEL);
                for (int k = 0; k < 2; k++) {
                    TextView t = new TextView(frame.getContext());
                    t.setSingleLine(true);
                    t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    t.setTextSize(TypedValue.COMPLEX_UNIT_SP, k == 0 ? 14 : 11);
                    t.setTypeface(android.graphics.Typeface.create("sec", k == 0 ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL));
                    t.setTextColor(k == 0 ? 0xFFFFFFFF : 0xB3FFFFFF);
                    box.addView(t);
                }
                frame.addView(box);
            }
            android.widget.FrameLayout.LayoutParams tl2 = new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    tall ? Gravity.START | Gravity.BOTTOM : Gravity.START | Gravity.CENTER_VERTICAL);
            int start = tall ? (int) (16 * dp) : pad + c + (int) (8 * dp);
            tl2.setMarginStart(start);
            tl2.bottomMargin = tall ? (int) (14 * dp) : 0;
            int maxW = Math.max(0, width - start - (int) (12 * dp));
            for (int k = 0; k < box.getChildCount(); k++) ((TextView) box.getChildAt(k)).setMaxWidth(maxW);
            box.setLayoutParams(tl2);
            updateLabel(tv, box, Refl.callMethod(Refl.getObjectField(r, "tile"), "getState"));
            frame.setLayoutParams(new android.widget.LinearLayout.LayoutParams(width, height));
            ((View) tv).measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(tall ? height : cellH, View.MeasureSpec.EXACTLY));
        }
    }

    private static final String VERT = "qsgrid_vertical";

    /**
     * 미디어·밝기: 칸·줄 크기대로 다시 잼. 밝기 1칸×여러 줄은 막대를 세워서(-90도) 내부 화면 세로 밝기처럼.
     */
    private static void styleSpecial(ViewGroup tv, String spec, int width, int height, int cols, int rows) {
        if (MEDIA.equals(spec)) {
            // 2줄이면 순정 커버 플레이어 대신 내부 화면 플레이어 레이아웃으로
            boolean big = rows > 1;
            if (CoverMedia.big != big) tv.post(() -> CoverMedia.setBig(big));
            CoverMedia.tileCompact = big && cols <= 2;
        }
        boolean vertical = BRIGHTNESS.equals(spec) && cols == 1 && rows > 1;
        if (BRIGHTNESS.equals(spec) && tv.getChildCount() > 0) {
            View content = tv.getChildAt(0);
            boolean was = VERT.equals(content.getTag());
            if (vertical) {
                int thick = width;
                if (content instanceof ViewGroup && ((ViewGroup) content).getChildCount() > 0) {
                    int h = ((ViewGroup) content).getChildAt(0).getLayoutParams().height;
                    if (h > 0) thick = Math.min(width, h);
                }
                ViewGroup.LayoutParams lp = content.getLayoutParams();
                lp.width = height;
                lp.height = thick;
                content.setLayoutParams(lp);
                content.setRotation(-90f);
                // 세운 뒤 타일 가운데에 오게: 배치될 때마다 옮김
                if (!was) {
                    content.setTag(VERT);
                    content.addOnLayoutChangeListener(VERT_CENTER);
                }
                counterRotate(content, 90f);
            } else if (was) {
                content.removeOnLayoutChangeListener(VERT_CENTER);
                content.setTag(null);
                content.setRotation(0f);
                content.setTranslationX(0f);
                content.setTranslationY(0f);
                ViewGroup.LayoutParams lp = content.getLayoutParams();
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                content.setLayoutParams(lp);
                counterRotate(content, 0f);
            }
        }
        if (rows > 1 || vertical) {
            tv.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        }
    }

    private static final View.OnLayoutChangeListener VERT_CENTER = (v, l, t, r, b, ol, ot, or, ob) -> {
        if (!(v.getParent() instanceof View)) return;
        View p = (View) v.getParent();
        v.setTranslationX(p.getWidth() / 2f - (l + r) / 2f);
        v.setTranslationY(p.getHeight() / 2f - (t + b) / 2f);
    };

    /** 세운 밝기 막대 안의 설정 버튼(⋮)은 똑바로 */
    private static void counterRotate(View content, float deg) {
        try {
            int id = content.getResources().getIdentifier("brightness_panel_more_icon", "id", SYSUI);
            View btn = null;
            if (id != 0) btn = content.findViewById(id);
            if (btn == null && content instanceof ViewGroup) btn = findLastImage((ViewGroup) content);
            if (btn != null) btn.setRotation(deg);
        } catch (Throwable ignored) {
        }
    }

    private static View findLastImage(ViewGroup g) {
        View found = null;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c instanceof android.widget.ImageView && c.isFocusable()) found = c;
            else if (c instanceof ViewGroup) {
                View f = findLastImage((ViewGroup) c);
                if (f != null) found = f;
            }
        }
        return found;
    }

    private static void updateLabel(Object tileView, View box, Object state) {
        if (state == null || !(box instanceof ViewGroup)) return;
        try {
            ViewGroup g = (ViewGroup) box;
            Object label = Refl.getObjectField(state, "label");
            ((TextView) g.getChildAt(0)).setText(label instanceof CharSequence ? (CharSequence) label : "");
            Object sec = null;
            try {
                sec = Refl.getObjectField(state, "secondaryLabel");
            } catch (Throwable ignored) {
            }
            TextView st = (TextView) g.getChildAt(1);
            boolean show = sec instanceof CharSequence && ((CharSequence) sec).length() > 0
                    && !sec.toString().contentEquals((CharSequence) label);
            st.setText(show ? (CharSequence) sec : "");
            st.setVisibility(show ? View.VISIBLE : View.GONE);
        } catch (Throwable ignored) {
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
        log("cover edit button added");
    }

    static View editButtonOf(View panel) {
        return buttons.get(panel);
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

    /* ---------- 세로 스크롤 (내부 화면처럼) ---------- */
    private static int hookPagerFeel(ClassLoader cl) {
        int n = 0;
        try {
            Class<?> paged = Refl.findClass(PAGED, cl);
            Class<?> vp = paged.getSuperclass(); // androidx ViewPager
            Hooks.findAndHookMethod(vp, "onInterceptTouchEvent", android.view.MotionEvent.class, new MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!paged.isInstance(param.thisObject) || !pagingFix) return;
                    if (Scroller.intercept((ViewGroup) param.thisObject, (android.view.MotionEvent) param.args[0])) {
                        param.setResult(true);
                    }
                }
            });
            Hooks.findAndHookMethod(vp, "onTouchEvent", android.view.MotionEvent.class, new MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!paged.isInstance(param.thisObject) || !pagingFix) return;
                    if (Scroller.touch((ViewGroup) param.thisObject, (android.view.MotionEvent) param.args[0])) {
                        param.setResult(true);
                    }
                }
            });
            n += 2;
        } catch (Throwable t) {
            log("cover scroll hook failed: " + t);
        }
        return n;
    }

    /** 한 장짜리 커버 패널을 세로로 굴림. 끝까지 굴렸으면 순정(패널 닫기 등)에 넘김. */
    static final class Scroller {
        private static float downX, downY, lastY, overPull;
        private static boolean dragging;
        private static android.view.VelocityTracker vt;
        private static android.widget.OverScroller fling;

        private static View page(ViewGroup pager) {
            List<?> pages = (List<?>) Refl.getObjectField(pager, "mPages");
            return pages.isEmpty() ? null : (View) pages.get(0);
        }

        static int maxScroll(View page) {
            Object rows = page.getTag(TAG_ROWS);
            if (!(rows instanceof Integer)) return 0;
            int r = (Integer) rows;
            int cellH = Refl.getIntField(page, "mCellHeight"), gap = Refl.getIntField(page, "mTileVerticalMargin");
            int content = r * cellH + (r - 1) * gap;
            return Math.max(0, content - page.getHeight());
        }

        static boolean intercept(ViewGroup pager, android.view.MotionEvent ev) {
            View page = page(pager);
            if (page == null || maxScroll(page) <= 0) return false;
            switch (ev.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    downX = ev.getX();
                    downY = lastY = ev.getY();
                    dragging = false;
                    overPull = 0;
                    if (fling != null && !fling.isFinished()) {
                        fling.forceFinished(true);
                        return true; // 굴러가는 중 잡으면 멈추기만
                    }
                    pager.getParent().requestDisallowInterceptTouchEvent(true);
                    return false;
                case android.view.MotionEvent.ACTION_MOVE: {
                    float dx = ev.getX() - downX, dy = ev.getY() - downY;
                    int slop = android.view.ViewConfiguration.get(pager.getContext()).getScaledTouchSlop();
                    if (Math.abs(dy) < slop || Math.abs(dy) < Math.abs(dx)) {
                        if (Math.abs(dx) > slop) pager.getParent().requestDisallowInterceptTouchEvent(false);
                        return false;
                    }
                    int sy = page.getScrollY();
                    boolean can = dy < 0 ? sy < maxScroll(page) : sy > 0;
                    // 맨 아래에서 위로 밀기: 직접 받아서 놓을 때 패널 닫기 (순정 닫기가 잘 안 먹어서)
                    if (!can && dy < 0) can = true;
                    if (!can) {
                        pager.getParent().requestDisallowInterceptTouchEvent(false);
                        return false;
                    }
                    dragging = true;
                    lastY = ev.getY();
                    startTracking(ev);
                    return true;
                }
                default:
                    return false;
            }
        }

        static boolean touch(ViewGroup pager, android.view.MotionEvent ev) {
            View page = page(pager);
            if (page == null || maxScroll(page) <= 0) return false;
            switch (ev.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    downX = ev.getX();
                    downY = lastY = ev.getY();
                    startTracking(ev);
                    return true;
                case android.view.MotionEvent.ACTION_MOVE: {
                    if (vt != null) vt.addMovement(ev);
                    if (!dragging && Math.abs(ev.getY() - downY) > android.view.ViewConfiguration.get(pager.getContext()).getScaledTouchSlop()) {
                        dragging = true;
                    }
                    if (dragging) {
                        float want = page.getScrollY() - (ev.getY() - lastY);
                        int max = maxScroll(page);
                        if (want > max) overPull += want - max;
                        else if (ev.getY() > lastY) overPull = Math.max(0, overPull - (ev.getY() - lastY));
                        int to = (int) Math.max(0, Math.min(max, want));
                        page.scrollTo(0, to);
                    }
                    lastY = ev.getY();
                    return true;
                }
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL: {
                    if (dragging && vt != null && ev.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                        vt.addMovement(ev);
                        vt.computeCurrentVelocity(1000);
                        float d = pager.getResources().getDisplayMetrics().density;
                        boolean atEnd = page.getScrollY() >= maxScroll(page);
                        // 끝까지 올린 뒤 더 밀었거나, 끝에서 위로 튕기면 닫기
                        if (atEnd && (overPull > 48 * d || (overPull > 8 * d && vt.getYVelocity() < -900 * d / 2.6f))) {
                            closeCoverPanel(pager.getContext());
                        } else {
                            startFling(page, (int) -vt.getYVelocity());
                        }
                    }
                    dragging = false;
                    overPull = 0;
                    if (vt != null) {
                        vt.recycle();
                        vt = null;
                    }
                    return true;
                }
                default:
                    return true;
            }
        }

        private static void startTracking(android.view.MotionEvent ev) {
            if (vt == null) vt = android.view.VelocityTracker.obtain();
            vt.addMovement(ev);
        }

        private static void startFling(View page, int vy) {
            if (fling == null) fling = new android.widget.OverScroller(page.getContext());
            fling.fling(0, page.getScrollY(), 0, vy, 0, 0, 0, maxScroll(page));
            page.postOnAnimation(new Runnable() {
                @Override
                public void run() {
                    if (fling.computeScrollOffset()) {
                        page.scrollTo(0, fling.getCurrY());
                        page.postOnAnimation(this);
                    }
                }
            });
        }
    }

    /** 커버 패널 닫기 (순정 커버 알림 누를 때 쓰는 것과 같음) */
    static void closeCoverPanel(Context ctx) {
        try {
            ClassLoader cl = ctx.getClassLoader();
            Class<?> dep = Class.forName("com.android.systemui.Dependency", false, cl);
            Object d = Refl.getStaticObjectField(dep, "sDependency");
            Object util = Refl.callMethod(d, "getDependencyInner", Class.forName("com.android.systemui.qp.util.SubscreenUtil", false, cl));
            if (util != null) Refl.callMethod(util, "closeSubscreenPanel");
        } catch (Throwable t) {
            log("cover close panel: " + t);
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
        static String addItem() { return pick("항목 추가", "項目を追加", "添加项目", "新增項目", "Add items"); }
        static String reorderHint() { return pick("순서를 변경하려면 길게 누르세요.", "順序を変更するには長押ししてください。", "长按可更改顺序。", "長按可變更順序。", "Touch and hold to change the order."); }
        static String hint() { return pick("눌러서 빼기 · 길게 눌러 옮기기", "タップで削除・長押しで移動", "点按移除 · 长按移动", "點按移除 · 長按移動", "Tap to remove · Hold to move"); }
    }
}
