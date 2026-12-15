/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.content.res.Resources;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class Hook implements IXposedHookLoadPackage {
    private static final String TAG = "QSGrid";
    private static final String SYSUI = "com.android.systemui";

    /* One UI 9: 팝오버(태블릿)/세로 패널 그리드 크기가 IntSize(4, -3)으로 하드코딩됨 */
    private static final String PANEL_KT =
            "com.android.systemui.samsung.quicksetting.ui.panel.QuickSettingTilePanelKt";
    private static final String GRID_METHOD_PREFIX = "QuickSettingTilePanelScrollableGrid";
    private static final int STOCK_COLUMNS = 4;
    private static final int STOCK_QUICK = 6;

    /* 저장된 타일 배치는 세로(PORTRAIT) 기준 4열로 정규화됨 -> 결과를 N열로 다시 패킹 */
    private static final String NORMALIZER =
            "com.android.systemui.samsung.quicksetting.data.datasource.GridTileLayoutNormalizer";
    private static final String NORMALIZE_RESULT = NORMALIZER + "$GridLayoutNormalizeResult";
    private static final String GRID_TILE_DATA =
            "com.android.systemui.samsung.quicksetting.domain.model.GridTileData";
    private static final String ITEMS_PKG = "com.android.systemui.samsung.quicksetting.domain.model.items.";
    private static final String[] RESIZE_CLASSES = {
            "GridTileItem", "MediaPlayer", "LegacyMediaPlayer", "Bar", "BarWithTile", "QuickTile"
    };
    private static final String TILE_PACKING =
            "com.android.systemui.samsung.quicksetting.ui.base.reorder.TilePackingKt";

    private static final String[] DEBUG_KEYWORDS = {
            "column", "tile", "row", "qs", "quick", "panel", "grid", "span"
    };

    private static volatile int cols = Prefs.DEF_COLS;
    private static volatile int quick = Prefs.DEF_QUICK;
    static volatile boolean debug;
    private static volatile boolean wide = true;
    private static volatile boolean repack = true;
    static volatile boolean nowBarLeft = true;
    private static XSharedPreferences sharedPrefs;
    private static long lastPoll;
    /* LSPosed 의 XSharedPreferences 는 변경 리스너를 지원한다. 약한 참조라 강하게 잡아 둠. */
    private static final android.content.SharedPreferences.OnSharedPreferenceChangeListener prefsListener =
            (sp, key) -> reloadIfChanged();

    /* 퀵패널 폭 dimen -> 알림창 폭 dimen */
    private static final Map<String, String> DIMEN_ALIAS = new HashMap<>();
    static {
        DIMEN_ALIAS.put("qs_panel_width_tablet", "qs_panel_width_tablet_noti");
    }
    private static final Map<Integer, Integer> dimenCache = new HashMap<>();
    private static volatile Map<String, Integer> resOverrides = Collections.emptyMap();
    private static Map<String, Integer> methodOverrides = Collections.emptyMap();

    /* id -> override (null = 대상 아님) */
    private static final Map<Integer, Integer> idCache = new HashMap<>();
    private static final Set<String> logged = new HashSet<>();

    private static void log(String s) {
        XposedBridge.log(TAG + ": " + s);
        android.util.Log.i(TAG, s);
    }

    private static void loadPrefs() {
        XSharedPreferences p = new XSharedPreferences(Prefs.PKG, Prefs.FILE);
        p.reload();
        sharedPrefs = p;
        if (!p.getFile().canRead()) log("prefs not readable, using defaults");
        applyPrefs(p);
    }

    /** 설정 파일이 바뀌었으면 다시 읽어 바로 반영 (SystemUI 재시작 없이). */
    static synchronized void reloadIfChanged() {
        XSharedPreferences p = sharedPrefs;
        if (p == null) return;
        try {
            if (!p.hasFileChanged()) return;
            p.reload();
            applyPrefs(p);
            synchronized (idCache) {
                idCache.clear();
            }
            synchronized (dimenCache) {
                dimenCache.clear();
            }
        } catch (Throwable t) {
            log("prefs reload failed: " + t);
        }
    }

    /** 훅 안에서 부르는 폴링 (리스너가 없는 환경 대비). 300ms 에 한 번만 파일을 확인. */
    static void poll() {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastPoll < 300) return;
        lastPoll = now;
        reloadIfChanged();
    }

    private static void applyPrefs(XSharedPreferences p) {
        cols = clamp(p.getInt(Prefs.K_COLS, Prefs.DEF_COLS), 2, 10);
        quick = clamp(p.getInt(Prefs.K_QUICK, Prefs.DEF_QUICK), 1, 16);
        debug = p.getBoolean(Prefs.K_DEBUG, false);
        wide = p.getBoolean(Prefs.K_WIDE, true);
        repack = p.getBoolean(Prefs.K_REPACK, true);
        resOverrides = Prefs.parse(p.getString(Prefs.K_RES, Prefs.DEF_RES), cols, quick);
        methodOverrides = Prefs.parse(p.getString(Prefs.K_METHODS, Prefs.DEF_METHODS), cols, quick);
        nowBarLeft = p.getBoolean(Prefs.K_NOWBAR_LEFT, true);
        AnimHook.onPrefs(p);
        log("cols=" + cols + " quick=" + quick + " wide=" + wide + " repack=" + repack + " nowBarLeft=" + nowBarLeft
                + " res=" + resOverrides + " methods=" + methodOverrides);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!SYSUI.equals(lpparam.packageName) || !lpparam.isFirstApplication) return;
        AnimHook.setClassLoader(lpparam.classLoader);
        loadPrefs();
        try {
            sharedPrefs.registerOnSharedPreferenceChangeListener(prefsListener);
            log("prefs change listener ok");
        } catch (Throwable t) {
            log("prefs change listener unavailable, polling instead: " + t);
        }
        hookGetInteger();
        if (!isTablet()) {
            log("not a tablet (sw < 600dp), grid/width hooks skipped");
        } else {
            // 설정을 바로 반영하려고 훅은 항상 걸고, 값은 훅 안에서 확인
            hookPanelWidth();
            hookGridColumns(lpparam.classLoader);
            hookRepack(lpparam.classLoader);
            hookResizeLimits(lpparam.classLoader);
            hookMediaResizeHandle(lpparam.classLoader);
            hookMediaCollapse(lpparam.classLoader);
            hookEmptyMediaLayout(lpparam.classLoader);
            hookWideLabel(lpparam.classLoader);
            NowBarHook.install(lpparam.classLoader);
        }
        hookTopCustomizer(lpparam.classLoader);
        AnimHook.install();
        hookMethods(lpparam.classLoader);
    }

    /* ---------- 퀵패널 열 수 ---------- */
    private void hookGridColumns(ClassLoader cl) {
        try {
            Class<?> kt = XposedHelpers.findClass(PANEL_KT, cl);
            int count = 0;
            for (Method m : kt.getDeclaredMethods()) {
                if (!m.getName().startsWith(GRID_METHOD_PREFIX)) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length < 2 || pt[1] != long.class) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        poll();
                        long packed = (long) param.args[1];
                        int c = (int) (packed >> 32);
                        if (c != STOCK_COLUMNS || c == cols) return;
                        long rows = packed & 0xFFFFFFFFL;
                        param.args[1] = (((long) cols) << 32) | rows;
                        if (debug && logged.add("grid")) {
                            log("grid columns " + c + " -> " + cols);
                        }
                    }
                });
                count++;
            }
            log("grid hook: " + count + " method(s)");
        } catch (Throwable t) {
            log("grid hook failed: " + t);
        }
    }

    private static boolean isTablet() {
        try {
            return Resources.getSystem().getConfiguration().smallestScreenWidthDp >= 600;
        } catch (Throwable t) {
            return true;
        }
    }

    /* ---------- 4열 배치 -> N열 재배치 ---------- */
    private void hookRepack(ClassLoader cl) {
        try {
            final Class<?> normalizer = XposedHelpers.findClass(NORMALIZER, cl);
            final Class<?> resultCls = XposedHelpers.findClass(NORMALIZE_RESULT, cl);
            final Class<?> tileCls = XposedHelpers.findClass(GRID_TILE_DATA, cl);
            final Constructor<?> tileCtor = tileCls.getDeclaredConstructor(
                    String.class, String.class, int.class, int.class, int.class, int.class);
            final Constructor<?> resultCtor = resultCls.getDeclaredConstructor(
                    List.class, boolean.class, List.class);
            tileCtor.setAccessible(true);
            resultCtor.setAccessible(true);

            int count = 0;
            for (Method m : normalizer.getDeclaredMethods()) {
                if (!m.getName().equals("normalizeGridLayout")) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!repack || cols == STOCK_COLUMNS) return;
                        try {
                            Map<String, int[]> orig = new HashMap<>();
                            for (Object t : (List<?>) param.args[0]) {
                                orig.put(tileKey(t), new int[]{
                                        XposedHelpers.getIntField(t, "spanX"),
                                        XposedHelpers.getIntField(t, "spanY"),
                                        XposedHelpers.getIntField(t, "spanWidth"),
                                        XposedHelpers.getIntField(t, "spanHeight")});
                            }
                            param.setObjectExtra("orig", orig);
                        } catch (Throwable ignored) {
                        }
                    }

                    @Override
                    @SuppressWarnings("unchecked")
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!repack || cols == STOCK_COLUMNS) return;
                        try {
                            Object type = param.args[1];
                            if (type == null || !"PORTRAIT".equals(type.toString())) return;
                            Object res = param.getResult();
                            if (res == null) return;
                            List<?> tiles = (List<?>) XposedHelpers.getObjectField(res, "gridTileDataList");
                            List<Object> packed = restoreTiles(tiles,
                                    (Map<String, int[]>) param.getObjectExtra("orig"), tileCtor);
                            if (packed == null) return;
                            param.setResult(resultCtor.newInstance(packed,
                                    XposedHelpers.getBooleanField(res, "overlapRepairApplied"),
                                    XposedHelpers.getObjectField(res, "spanClampLogLines")));
                            if (debug) log("repacked " + packed.size() + " tiles into " + cols + " columns");
                        } catch (Throwable t) {
                            log("repack failed: " + t);
                        }
                    }
                });
                count++;
            }
            log("repack hook: " + count + " method(s)");
        } catch (Throwable t) {
            log("repack hook failed: " + t);
        }
    }

    /* ---------- 타일 크기 조절 최대 폭 4 -> 열 수 ---------- */
    private void hookResizeLimits(ClassLoader cl) {
        XC_MethodHook constraints = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (cols <= STOCK_COLUMNS) return;
                Object c = param.getResult();
                if (c == null) return;
                long max = XposedHelpers.getLongField(c, "max");
                if ((int) (max >> 32) != STOCK_COLUMNS) return;
                XposedHelpers.setLongField(c, "max", (((long) cols) << 32) | (max & 0xFFFFFFFFL));
            }
        };
        XC_MethodHook validate = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (cols <= STOCK_COLUMNS) return;
                long r = (long) param.getResult();
                int rw = (int) (r >> 32);
                int req = (int) (((long) param.args[0]) >> 32);
                if (rw != STOCK_COLUMNS || req <= STOCK_COLUMNS) return;
                int gridCols = (int) param.args[1];
                int offX = (int) (((long) param.args[2]) >> 32);
                int w = Math.min(Math.min(req, gridCols - offX), cols);
                if (w <= rw) return;
                param.setResult((((long) w) << 32) | (r & 0xFFFFFFFFL));
            }
        };
        int count = 0;
        for (String name : RESIZE_CLASSES) {
            try {
                Class<?> cls = XposedHelpers.findClass(ITEMS_PKG + name, cl);
                for (Method m : cls.getDeclaredMethods()) {
                    if (java.lang.reflect.Modifier.isAbstract(m.getModifiers())) continue;
                    Class<?>[] pt = m.getParameterTypes();
                    if (m.getName().equals("resizeConstraints") && pt.length == 4) {
                        XposedBridge.hookMethod(m, constraints);
                        count++;
                    } else if (m.getName().startsWith("validateTileSpanSize") && pt.length >= 3
                            && pt[0] == long.class && pt[1] == int.class && pt[2] == long.class
                            && m.getReturnType() == long.class) {
                        XposedBridge.hookMethod(m, validate);
                        count++;
                    }
                }
            } catch (Throwable t) {
                log("resize hook " + name + " failed: " + t);
            }
        }
        log("resize hooks: " + count);
    }

    /* ---------- 미디어 End 핸들: 폭/높이를 [2,4]로 인라인 클램프 -> BottomEnd 경로(validate 결과 사용)로 우회 ---------- */
    private void hookMediaResizeHandle(ClassLoader cl) {
        try {
            Class<?> lambda = XposedHelpers.findClass(
                    "com.android.systemui.samsung.quicksetting.ui.base.spannablegrid.ResizeHandleBoxKt$$ExternalSyntheticLambda0", cl);
            Class<?> handleType = XposedHelpers.findClass(
                    "com.android.systemui.samsung.quicksetting.ui.base.editable.ResizingState$HandleType", cl);
            final Object bottomEnd = XposedHelpers.getStaticObjectField(handleType, "BottomEnd");
            XposedBridge.hookMethod(lambda.getDeclaredMethod("invoke"), new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (cols <= STOCK_COLUMNS) return;
                    try {
                        if (XposedHelpers.getIntField(param.thisObject, "$r8$classId") != 1) return;
                        Object info = XposedHelpers.getObjectField(param.thisObject, "f$0");
                        Object state = XposedHelpers.callMethod(info, "getState");
                        Object ht = XposedHelpers.getObjectField(state, "handleType");
                        if (ht == null || !"End".equals(ht.toString())) return;
                        XposedHelpers.setObjectField(state, "handleType", bottomEnd);
                        param.setObjectExtra("state", state);
                        param.setObjectExtra("ht", ht);
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object state = param.getObjectExtra("state");
                    if (state != null) {
                        XposedHelpers.setObjectField(state, "handleType", param.getObjectExtra("ht"));
                    }
                }
            });
            log("media resize handle hook ok");
        } catch (Throwable t) {
            log("media resize handle hook failed: " + t);
        }
    }

    /* ---------- 미디어: 재생 없음 + 폭>=4 이면 1줄로 접힘 -> 폭==열 수일 때만 접히게 ---------- */
    private void hookMediaCollapse(ClassLoader cl) {
        try {
            Class<?> effect = XposedHelpers.findClass(
                    "com.android.systemui.samsung.quicksetting.ui.tiles.MediaPlayerKt$MediaPlayer$3$1", cl);
            XposedBridge.hookAllMethods(effect, "invokeSuspend", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (cols <= STOCK_COLUMNS) return;
                    try {
                        Object scope = XposedHelpers.getObjectField(param.thisObject, "$this_MediaPlayer");
                        if (XposedHelpers.getBooleanField(scope, "isShadow")) return;
                        int w = (int) (XposedHelpers.getLongField(scope, "spanSize") >> 32);
                        if (w < STOCK_COLUMNS || w >= cols) return;
                        Object expand = XposedHelpers.getObjectField(scope, "expand");
                        XposedHelpers.callMethod(expand, "invoke", Boolean.TRUE);
                    } catch (Throwable t) {
                        if (debug) log("media collapse: " + t);
                    }
                }
            });
            log("media collapse hook ok");
        } catch (Throwable t) {
            log("media collapse hook failed: " + t);
        }
    }

    /* ---------- 미디어 대기 화면: 폭>=4면 1줄(헤더만) 레이아웃 -> 펼쳐진 4~5칸은 3칸 레이아웃(헤더+버튼)으로 ---------- */
    private void hookEmptyMediaLayout(ClassLoader cl) {
        XC_MethodHook h = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (cols <= STOCK_COLUMNS) return;
                try {
                    Object scope = param.args[0];
                    long span = XposedHelpers.getLongField(scope, "spanSize");
                    int w = (int) (span >> 32);
                    int hgt = (int) (span & 0xFFFFFFFFL);
                    if (w < STOCK_COLUMNS || w >= cols || hgt <= 1) return;
                    XposedHelpers.setLongField(scope, "spanSize", (3L << 32) | (span & 0xFFFFFFFFL));
                    param.setObjectExtra("span", span);
                } catch (Throwable ignored) {
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object span = param.getObjectExtra("span");
                if (span != null) XposedHelpers.setLongField(param.args[0], "spanSize", (long) span);
            }
        };
        int count = 0;
        for (String name : new String[]{"OneUI90EmptyMediaPlayerKt", "EmptyMediaPlayerKt"}) {
            try {
                Class<?> kt = XposedHelpers.findClass(
                        "com.android.systemui.samsung.quicksetting.ui.tiles." + name, cl);
                String prefix = name.substring(0, name.length() - 2); // ...Kt 제거
                for (Method m : kt.getDeclaredMethods()) {
                    Class<?>[] pt = m.getParameterTypes();
                    if (!m.getName().startsWith(prefix) || m.getName().startsWith(prefix + "Header")) continue;
                    if (pt.length == 0 || !pt[0].getName().endsWith("SpannableGridTileScope")) continue;
                    XposedBridge.hookMethod(m, h);
                    count++;
                }
            } catch (Throwable t) {
                log("empty media hook " + name + " failed: " + t);
            }
        }
        log("empty media layout hooks: " + count);
    }

    /* ---------- 함께 보기 버튼 편집 화면: 윗줄 칸 수가 6으로 하드코딩 -> quick ---------- */
    private void hookTopCustomizer(ClassLoader cl) {
        try {
            Class<?> base = XposedHelpers.findClass(
                    "com.android.systemui.qs.customize.view.QSTileCustomizerBase", cl);
            XposedHelpers.findAndHookMethod(base, "setTileLayoutRowColumn",
                    int.class, int.class, int.class, int.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (quick == STOCK_QUICK) return;
                    if (!param.thisObject.getClass().getName().endsWith("TopTileCustomizer")) return;
                    int rows = (int) param.args[0], c = (int) param.args[1];
                    if (rows * c != STOCK_QUICK) return;          // 1x6 (세로/팝오버), 2x3 (가로)
                    param.args[1] = (quick + rows - 1) / rows;
                }
            });
            log("top customizer hook ok");
        } catch (Throwable t) {
            log("top customizer hook failed: " + t);
        }
    }

    /* ---------- 아이콘+라벨 타일: 1줄 & 폭>=3 이면 라벨이 우하단으로 감 -> 2칸처럼 아이콘 옆에 ---------- */
    private void hookWideLabel(ClassLoader cl) {
        try {
            Class<?> place = XposedHelpers.findClass(
                    "com.android.systemui.samsung.quicksetting.ui.tiles.IconTextTileKt$IconTextTile$5$1$$ExternalSyntheticLambda0", cl);
            XposedBridge.hookAllMethods(place, "invoke", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object o = param.thisObject;
                        if (XposedHelpers.getIntField(o, "f$7") == 1 && XposedHelpers.getIntField(o, "f$5") > 2) {
                            XposedHelpers.setIntField(o, "f$5", 2);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            log("wide label hook ok");
        } catch (Throwable t) {
            log("wide label hook failed: " + t);
        }
    }

    private static String tileKey(Object t) {
        return XposedHelpers.getObjectField(t, "type") + "|" + XposedHelpers.getObjectField(t, "spec");
    }

    /**
     * 정규화(4열 기준) 전에 저장돼 있던 위치/크기를 N열 안에서 그대로 복원.
     * 원래 위치가 없거나(새 타일) N열을 벗어나거나 겹치면 그 타일만 빈 칸에 채운다.
     */
    private static List<Object> restoreTiles(List<?> tiles, Map<String, int[]> orig,
            Constructor<?> tileCtor) throws Exception {
        if (tiles == null || tiles.isEmpty()) return null;
        Set<Long> used = new HashSet<>();
        Map<Object, int[]> rects = new HashMap<>();
        List<Object> deferred = new ArrayList<>();
        for (Object t : tiles) {
            int[] o = orig != null ? orig.get(tileKey(t)) : null;
            if (o != null && o[0] >= 0 && o[1] >= 0 && o[2] >= 1 && o[3] >= 1
                    && o[0] + o[2] <= cols && free(used, o[0], o[1], o[2], o[3])) {
                mark(used, o[0], o[1], o[2], o[3]);
                rects.put(t, o);
            } else {
                deferred.add(t);
            }
        }
        deferred.sort((a, b) -> {
            int ay = XposedHelpers.getIntField(a, "spanY"), by = XposedHelpers.getIntField(b, "spanY");
            if (ay != by) return Integer.compare(ay < 0 ? Integer.MAX_VALUE : ay, by < 0 ? Integer.MAX_VALUE : by);
            return Integer.compare(XposedHelpers.getIntField(a, "spanX"), XposedHelpers.getIntField(b, "spanX"));
        });
        for (Object t : deferred) {
            int w = Math.max(1, Math.min(XposedHelpers.getIntField(t, "spanWidth"), cols));
            int h = Math.max(1, XposedHelpers.getIntField(t, "spanHeight"));
            int[] pos = null;
            for (int y = 0; pos == null && y < 256; y++) {
                for (int x = 0; x + w <= cols; x++) {
                    if (free(used, x, y, w, h)) { pos = new int[]{x, y, w, h}; break; }
                }
            }
            if (pos == null) return null;
            mark(used, pos[0], pos[1], w, h);
            rects.put(t, pos);
        }
        List<Object> out = new ArrayList<>();
        for (Object t : tiles) {
            int[] r = rects.get(t);
            out.add(tileCtor.newInstance(XposedHelpers.getObjectField(t, "type"),
                    XposedHelpers.getObjectField(t, "spec"), r[0], r[1], r[2], r[3]));
        }
        return out;
    }

    private static boolean free(Set<Long> used, int x, int y, int w, int h) {
        for (int i = x; i < x + w; i++)
            for (int j = y; j < y + h; j++)
                if (used.contains(((long) i << 32) | j)) return false;
        return true;
    }

    private static void mark(Set<Long> used, int x, int y, int w, int h) {
        for (int i = x; i < x + w; i++)
            for (int j = y; j < y + h; j++)
                used.add(((long) i << 32) | j);
    }

    /* ---------- integer 리소스 (QQS 타일 수 등) ---------- */
    private void hookGetInteger() {
        XposedHelpers.findAndHookMethod(Resources.class, "getInteger", int.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                int id = (int) param.args[0];
                Integer ov = lookup((Resources) param.thisObject, id, param.getResult());
                if (ov != null) param.setResult(ov);
            }
        });
    }

    private static Integer lookup(Resources res, int id, Object current) {
        synchronized (idCache) {
            if (idCache.containsKey(id)) return idCache.get(id);
        }
        Integer ov = null;
        try {
            if (SYSUI.equals(res.getResourcePackageName(id))) {
                String name = res.getResourceEntryName(id);
                ov = resOverrides.get(name);
                if (ov != null) {
                    log("integer/" + name + " " + current + " -> " + ov);
                } else if (debug && interesting(name)) {
                    log("candidate integer/" + name + " = " + current);
                }
            }
        } catch (Throwable ignored) {
        }
        synchronized (idCache) {
            idCache.put(id, ov);
        }
        return ov;
    }

    /* ---------- 퀵패널 폭 = 알림창 폭 ---------- */
    private void hookPanelWidth() {
        XposedHelpers.findAndHookMethod(Resources.class, "getDimensionPixelSize", int.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!wide) return;
                Resources res = (Resources) param.thisObject;
                int target = dimenTarget(res, (int) param.args[0]);
                if (target == 0) return;
                try {
                    param.setResult(res.getDimensionPixelSize(target));
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static int dimenTarget(Resources res, int id) {
        synchronized (dimenCache) {
            Integer c = dimenCache.get(id);
            if (c != null) return c;
        }
        int target = 0;
        try {
            if (SYSUI.equals(res.getResourcePackageName(id))) {
                String to = DIMEN_ALIAS.get(res.getResourceEntryName(id));
                if (to != null) {
                    target = res.getIdentifier(to, "dimen", SYSUI);
                    log("dimen/" + res.getResourceEntryName(id) + " -> dimen/" + to + " (" + target + ")");
                }
            }
        } catch (Throwable ignored) {
        }
        synchronized (dimenCache) {
            dimenCache.put(id, target);
        }
        return target;
    }

    private static boolean interesting(String name) {
        String n = name.toLowerCase();
        for (String k : DEBUG_KEYWORDS) if (n.contains(k)) return true;
        return false;
    }

    /* ---------- 사용자 지정 int 메서드 ---------- */
    private void hookMethods(ClassLoader cl) {
        for (Map.Entry<String, Integer> e : methodOverrides.entrySet()) {
            final String spec = e.getKey();
            int hash = spec.indexOf('#');
            if (hash <= 0) continue;
            String clsName = spec.substring(0, hash);
            String method = spec.substring(hash + 1);
            final int value = e.getValue();
            try {
                Class<?> cls = XposedHelpers.findClass(clsName, cl);
                int count = 0;
                for (Method m : cls.getDeclaredMethods()) {
                    if (!m.getName().equals(method)) continue;
                    Class<?> rt = m.getReturnType();
                    if (rt != int.class && rt != Integer.class) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            param.setResult(value);
                        }
                    });
                    count++;
                }
                log("hooked " + spec + " (" + count + " overloads)");
            } catch (Throwable t) {
                log("method hook failed " + spec + ": " + t);
            }
        }
    }
}
