/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.content.SharedPreferences;
import android.content.res.Resources;

import androidx.annotation.NonNull;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import io.github.libxposed.api.XposedModule;


public class Hook extends XposedModule {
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

    static volatile int cols = Prefs.DEF_COLS;
    private static volatile int quick = Prefs.DEF_QUICK;
    static volatile boolean debug;
    private static volatile boolean wide = true;
    static volatile boolean repack = true;
    static volatile boolean nowBarLeft = true;
    /* LSPosed 가 보관하는 원격 설정 (앱에서 바꾸면 바로 변경 알림이 온다). 리스너는 강하게 잡아 둠. */
    private static SharedPreferences sharedPrefs;
    private static final SharedPreferences.OnSharedPreferenceChangeListener prefsListener =
            (sp, key) -> reload();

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
        Hooks.log(s);
        android.util.Log.i(TAG, s);
    }

    private void loadPrefs() {
        try {
            SharedPreferences p = getRemotePreferences(Prefs.FILE);
            sharedPrefs = p;
            applyPrefs(p);
            p.registerOnSharedPreferenceChangeListener(prefsListener);
            log("remote prefs ok");
        } catch (Throwable t) {
            log("remote prefs unavailable, using defaults: " + t);
        }
    }

    /** 앱에서 설정을 바꾸면 불림. 값을 다시 읽어 바로 반영 (SystemUI 재시작 없이). */
    static synchronized void reload() {
        SharedPreferences p = sharedPrefs;
        if (p == null) return;
        try {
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

    private static void applyPrefs(SharedPreferences p) {
        cols = clamp(p.getInt(Prefs.K_COLS, Prefs.DEF_COLS), 2, 10);
        quick = clamp(p.getInt(Prefs.K_QUICK, Prefs.DEF_QUICK), 1, 16);
        debug = p.getBoolean(Prefs.K_DEBUG, false);
        wide = p.getBoolean(Prefs.K_WIDE, true);
        repack = p.getBoolean(Prefs.K_REPACK, true);
        resOverrides = Prefs.parse(p.getString(Prefs.K_RES, Prefs.DEF_RES), cols, quick);
        methodOverrides = Prefs.parse(p.getString(Prefs.K_METHODS, Prefs.DEF_METHODS), cols, quick);
        nowBarLeft = p.getBoolean(Prefs.K_NOWBAR_LEFT, true);
        CoverQs.pagingFix = p.getBoolean(Prefs.K_COVER_PAGING, true);
        CoverQs.editButton = p.getBoolean(Prefs.K_COVER_EDIT, true);
        CoverQs.onPrefs();
        CoverMedia.notiPlayer = p.getBoolean(Prefs.K_COVER_NOTI_MEDIA, true);
        NotiBlurHook.unify = p.getBoolean(Prefs.K_NOTI_UNIFY, true);
        SmoothHook.enabled = p.getBoolean(Prefs.K_SMOOTH, true);
        AnimHook.onPrefs(p);
        log("cols=" + cols + " quick=" + quick + " wide=" + wide + " repack=" + repack + " nowBarLeft=" + nowBarLeft
                + " res=" + resOverrides + " methods=" + methodOverrides);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    @Override
    public void onPackageReady(@NonNull PackageReadyParam param) {
        if (!SYSUI.equals(param.getPackageName()) || !param.isFirstPackage()) return;
        Hooks.module = this;
        ClassLoader cl = param.getClassLoader();
        AnimHook.setClassLoader(cl);
        loadPrefs();
        hookGetInteger();
        if (!isTablet()) {
            log("not a tablet (sw < 600dp), grid/width hooks skipped");
        } else {
            // 설정을 바로 반영하려고 훅은 항상 걸고, 값은 훅 안에서 확인
            hookPanelWidth();
            SmoothHook.install(cl); // 팝오버 애니메이션 부담 줄이기
            if (Hook85.isOneUi85(cl)) {
                // One UI 8.5: 그리드 구조가 달라 전용 훅만 건다 (9.0 훅은 걸지 않음)
                Hook85.install(cl);
                NowBarHook.install(cl);
            } else {
                install90(cl);
            }
        }
        hookTopCustomizer(cl);
        CoverQs.install(cl); // 플립 커버 화면 퀵패널 (View 기반 Subscreen*)
        CoverMedia.install(cl); // 커버 알림 음악 플레이어
        NotiBlurHook.install(cl); // "알림 더보기" 카드 배경 통일
        GroupBlurHook.install(cl); // 접힌 묶음 알림 카드 밝기 통일
        AnimHook.install();
        hookMethods(cl);
    }

    /** One UI 9.0 태블릿 훅 (기존 그대로) */
    private void install90(ClassLoader cl) {
        hookGridColumns(cl);
        hookRepack(cl);
        hookResizeLimits(cl);
        hookMediaResizeHandle(cl);
        hookMediaCollapse(cl);
        hookEmptyMediaLayout(cl);
        hookWideLabel(cl);
        NowBarHook.install(cl);
    }

    /* ---------- 퀵패널 열 수 ---------- */
    private void hookGridColumns(ClassLoader cl) {
        try {
            Class<?> kt = Refl.findClass(PANEL_KT, cl);
            int count = 0;
            for (Method m : kt.getDeclaredMethods()) {
                if (!m.getName().startsWith(GRID_METHOD_PREFIX)) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length < 2 || pt[1] != long.class) continue;
                Hooks.hookMethod(m, new MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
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
            final Class<?> normalizer = Refl.findClass(NORMALIZER, cl);
            final Class<?> resultCls = Refl.findClass(NORMALIZE_RESULT, cl);
            final Class<?> tileCls = Refl.findClass(GRID_TILE_DATA, cl);
            final Constructor<?> tileCtor = tileCls.getDeclaredConstructor(
                    String.class, String.class, int.class, int.class, int.class, int.class);
            final Constructor<?> resultCtor = resultCls.getDeclaredConstructor(
                    List.class, boolean.class, List.class);
            tileCtor.setAccessible(true);
            resultCtor.setAccessible(true);

            int count = 0;
            for (Method m : normalizer.getDeclaredMethods()) {
                if (!m.getName().equals("normalizeGridLayout")) continue;
                Hooks.hookMethod(m, new MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!repack || cols == STOCK_COLUMNS) return;
                        try {
                            Map<String, int[]> orig = new HashMap<>();
                            for (Object t : (List<?>) param.args[0]) {
                                orig.put(tileKey(t), new int[]{
                                        Refl.getIntField(t, "spanX"),
                                        Refl.getIntField(t, "spanY"),
                                        Refl.getIntField(t, "spanWidth"),
                                        Refl.getIntField(t, "spanHeight")});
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
                            List<?> tiles = (List<?>) Refl.getObjectField(res, "gridTileDataList");
                            List<Object> packed = restoreTiles(tiles,
                                    (Map<String, int[]>) param.getObjectExtra("orig"), tileCtor);
                            if (packed == null) return;
                            param.setResult(resultCtor.newInstance(packed,
                                    Refl.getBooleanField(res, "overlapRepairApplied"),
                                    Refl.getObjectField(res, "spanClampLogLines")));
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
        MethodHook constraints = new MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (cols <= STOCK_COLUMNS) return;
                Object c = param.getResult();
                if (c == null) return;
                long max = Refl.getLongField(c, "max");
                if ((int) (max >> 32) != STOCK_COLUMNS) return;
                Refl.setLongField(c, "max", (((long) cols) << 32) | (max & 0xFFFFFFFFL));
            }
        };
        MethodHook validate = new MethodHook() {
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
                Class<?> cls = Refl.findClass(ITEMS_PKG + name, cl);
                for (Method m : cls.getDeclaredMethods()) {
                    if (java.lang.reflect.Modifier.isAbstract(m.getModifiers())) continue;
                    Class<?>[] pt = m.getParameterTypes();
                    if (m.getName().equals("resizeConstraints") && pt.length == 4) {
                        Hooks.hookMethod(m, constraints);
                        count++;
                    } else if (m.getName().startsWith("validateTileSpanSize") && pt.length >= 3
                            && pt[0] == long.class && pt[1] == int.class && pt[2] == long.class
                            && m.getReturnType() == long.class) {
                        Hooks.hookMethod(m, validate);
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
            Class<?> lambda = Refl.findClass(
                    "com.android.systemui.samsung.quicksetting.ui.base.spannablegrid.ResizeHandleBoxKt$$ExternalSyntheticLambda0", cl);
            Class<?> handleType = Refl.findClass(
                    "com.android.systemui.samsung.quicksetting.ui.base.editable.ResizingState$HandleType", cl);
            final Object bottomEnd = Refl.getStaticObjectField(handleType, "BottomEnd");
            Hooks.hookMethod(lambda.getDeclaredMethod("invoke"), new MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (cols <= STOCK_COLUMNS) return;
                    try {
                        if (Refl.getIntField(param.thisObject, "$r8$classId") != 1) return;
                        Object info = Refl.getObjectField(param.thisObject, "f$0");
                        Object state = Refl.callMethod(info, "getState");
                        Object ht = Refl.getObjectField(state, "handleType");
                        if (ht == null || !"End".equals(ht.toString())) return;
                        Refl.setObjectField(state, "handleType", bottomEnd);
                        param.setObjectExtra("state", state);
                        param.setObjectExtra("ht", ht);
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object state = param.getObjectExtra("state");
                    if (state != null) {
                        Refl.setObjectField(state, "handleType", param.getObjectExtra("ht"));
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
            Class<?> effect = Refl.findClass(
                    "com.android.systemui.samsung.quicksetting.ui.tiles.MediaPlayerKt$MediaPlayer$3$1", cl);
            Hooks.hookAllMethods(effect, "invokeSuspend", new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (cols <= STOCK_COLUMNS) return;
                    try {
                        Object scope = Refl.getObjectField(param.thisObject, "$this_MediaPlayer");
                        if (Refl.getBooleanField(scope, "isShadow")) return;
                        int w = (int) (Refl.getLongField(scope, "spanSize") >> 32);
                        if (w < STOCK_COLUMNS || w >= cols) return;
                        Object expand = Refl.getObjectField(scope, "expand");
                        Refl.callMethod(expand, "invoke", Boolean.TRUE);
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
        MethodHook h = new MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (cols <= STOCK_COLUMNS) return;
                try {
                    Object scope = param.args[0];
                    long span = Refl.getLongField(scope, "spanSize");
                    int w = (int) (span >> 32);
                    int hgt = (int) (span & 0xFFFFFFFFL);
                    if (w < STOCK_COLUMNS || w >= cols || hgt <= 1) return;
                    Refl.setLongField(scope, "spanSize", (3L << 32) | (span & 0xFFFFFFFFL));
                    param.setObjectExtra("span", span);
                } catch (Throwable ignored) {
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object span = param.getObjectExtra("span");
                if (span != null) Refl.setLongField(param.args[0], "spanSize", (long) span);
            }
        };
        int count = 0;
        for (String name : new String[]{"OneUI90EmptyMediaPlayerKt", "EmptyMediaPlayerKt"}) {
            try {
                Class<?> kt = Refl.findClass(
                        "com.android.systemui.samsung.quicksetting.ui.tiles." + name, cl);
                String prefix = name.substring(0, name.length() - 2); // ...Kt 제거
                for (Method m : kt.getDeclaredMethods()) {
                    Class<?>[] pt = m.getParameterTypes();
                    if (!m.getName().startsWith(prefix) || m.getName().startsWith(prefix + "Header")) continue;
                    if (pt.length == 0 || !pt[0].getName().endsWith("SpannableGridTileScope")) continue;
                    Hooks.hookMethod(m, h);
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
            Class<?> base = Refl.findClass(
                    "com.android.systemui.qs.customize.view.QSTileCustomizerBase", cl);
            Hooks.findAndHookMethod(base, "setTileLayoutRowColumn",
                    int.class, int.class, int.class, int.class, new MethodHook() {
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
            Class<?> place = Refl.findClass(
                    "com.android.systemui.samsung.quicksetting.ui.tiles.IconTextTileKt$IconTextTile$5$1$$ExternalSyntheticLambda0", cl);
            Hooks.hookAllMethods(place, "invoke", new MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object o = param.thisObject;
                        if (Refl.getIntField(o, "f$7") == 1 && Refl.getIntField(o, "f$5") > 2) {
                            Refl.setIntField(o, "f$5", 2);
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

    static String tileKey(Object t) {
        return Refl.getObjectField(t, "type") + "|" + Refl.getObjectField(t, "spec");
    }

    /**
     * 정규화(4열 기준) 전에 저장돼 있던 위치/크기를 N열 안에서 그대로 복원.
     * 원래 위치가 없거나(새 타일) N열을 벗어나거나 겹치면 그 타일만 빈 칸에 채운다.
     */
    static List<Object> restoreTiles(List<?> tiles, Map<String, int[]> orig,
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
            int ay = Refl.getIntField(a, "spanY"), by = Refl.getIntField(b, "spanY");
            if (ay != by) return Integer.compare(ay < 0 ? Integer.MAX_VALUE : ay, by < 0 ? Integer.MAX_VALUE : by);
            return Integer.compare(Refl.getIntField(a, "spanX"), Refl.getIntField(b, "spanX"));
        });
        for (Object t : deferred) {
            int w = Math.max(1, Math.min(Refl.getIntField(t, "spanWidth"), cols));
            int h = Math.max(1, Refl.getIntField(t, "spanHeight"));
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
            out.add(tileCtor.newInstance(Refl.getObjectField(t, "type"),
                    Refl.getObjectField(t, "spec"), r[0], r[1], r[2], r[3]));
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
        Hooks.findAndHookMethod(Resources.class, "getInteger", int.class, new MethodHook() {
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
        Hooks.findAndHookMethod(Resources.class, "getDimensionPixelSize", int.class, new MethodHook() {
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
                Class<?> cls = Refl.findClass(clsName, cl);
                int count = 0;
                for (Method m : cls.getDeclaredMethods()) {
                    if (!m.getName().equals(method)) continue;
                    Class<?> rt = m.getReturnType();
                    if (rt != int.class && rt != Integer.class) continue;
                    Hooks.hookMethod(m, new MethodHook() {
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
