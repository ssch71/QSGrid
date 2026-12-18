/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * One UI 8.5 전용 태블릿 그리드 훅. 9.0 경로(Hook)와 클래스·시그니처가 달라 따로 건다.
 *
 * 근거 (One UI 8.5 SystemUI, Android 16 디컴파일):
 * - QuickSettingTilePanelKt.QuickSettingTilePanel 이 세로/팝오버면 IntSize(4, -3), 가로면 IntSize(8, -3)을 만들어
 *   QuickSettingTileGridKt.QuickSettingTileGrid-RLNbq1o(ContentScope, long gridSize, long, ...) 로 넘김
 * - TileLoadPostprocessorKt.processPostLoad(List, List, boolean repack, ScreenType)
 *   가 세로(PORTRAIT)면 4열을 넘는 타일을 다시 패킹함 (LANDSCAPE ? 8 : 4)
 * - GridTileItem#validateTileSpanSize-2NWLvuI(int gridCols, long req, long offset, long prev) -> IntSize (폭 최대 4)
 * - resizeConstraints(int) -> SpanSizeConstraints(min, max) (max 폭 4)
 */
final class Hook85 {
    private static final String QS = "com.android.systemui.samsung.quicksetting.";
    private static final String GRID_KT = QS + "ui.panel.QuickSettingTileGridKt";
    private static final String GRID_METHOD_PREFIX = "QuickSettingTileGrid";
    private static final String POSTPROCESSOR = QS + "data.datasource.TileLoadPostprocessorKt";
    private static final String POST_OUTPUT = QS + "data.datasource.model.PostprocessorOutput";
    private static final String GRID_TILE_DATA = QS + "domain.model.GridTileData";
    private static final String ITEMS_PKG = QS + "domain.model.items.";
    private static final String INT_SIZE = "androidx.compose.ui.unit.IntSize";
    private static final String[] RESIZE_CLASSES = {
            "GridTileItem", "MediaPlayer", "LegacyMediaPlayer", "Bar", "BarWithTile", "QuickTile", "QuickTileBox"
    };
    private static final int STOCK_COLUMNS = 4;

    /* 9.0 에만 있는 클래스 (버전 속성이 없을 때 구분용) */
    private static final String NORMALIZER_90 = QS + "data.datasource.GridTileLayoutNormalizer";

    private Hook85() {}

    private static void log(String s) {
        Hooks.log(s);
        android.util.Log.i("QSGrid", s);
    }

    /** One UI 8.5 SystemUI 인지. ro.build.version.oneui(예: 80500) 우선, 없으면 클래스 구성으로 판단. */
    static boolean isOneUi85(ClassLoader cl) {
        int v = oneUiVersion();
        if (v > 0) return v >= 80500 && v < 90000;
        return Refl.findClassIfExists(NORMALIZER_90, cl) == null
                && Refl.findClassIfExists(GRID_KT, cl) != null
                && Refl.findClassIfExists(POSTPROCESSOR, cl) != null;
    }

    static int oneUiVersion() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("getInt", String.class, int.class);
            return (int) get.invoke(null, "ro.build.version.oneui", 0);
        } catch (Throwable t) {
            return 0;
        }
    }

    static void install(ClassLoader cl) {
        log("One UI 8.5 grid hooks (oneui=" + oneUiVersion() + ")");
        hookGridColumns(cl);
        hookRepack(cl);
        hookResizeLimits(cl);
    }

    /* ---------- 퀵패널 열 수 ---------- */
    private static void hookGridColumns(ClassLoader cl) {
        try {
            Class<?> kt = Refl.findClass(GRID_KT, cl);
            int count = 0;
            for (Method m : kt.getDeclaredMethods()) {
                if (!m.getName().startsWith(GRID_METHOD_PREFIX) || m.getName().contains("$")) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length < 3 || pt[1] != long.class || pt[2] != long.class) continue;
                Hooks.hookMethod(m, new MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        int cols = Hook.cols;
                        long packed = (long) param.args[1];
                        int c = (int) (packed >> 32);
                        if (c != STOCK_COLUMNS || c == cols) return;
                        param.args[1] = (((long) cols) << 32) | (packed & 0xFFFFFFFFL);
                        if (Hook.debug) log("8.5 grid columns " + c + " -> " + cols);
                    }
                });
                count++;
            }
            log("8.5 grid hook: " + count + " method(s)");
        } catch (Throwable t) {
            log("8.5 grid hook failed: " + t);
        }
    }

    /* ---------- 세로 4열 재패킹 끄고 N열 기준으로 정리 ---------- */
    private static void hookRepack(ClassLoader cl) {
        try {
            Class<?> post = Refl.findClass(POSTPROCESSOR, cl);
            Class<?> outCls = Refl.findClass(POST_OUTPUT, cl);
            Class<?> tileCls = Refl.findClass(GRID_TILE_DATA, cl);
            final Constructor<?> tileCtor = tileCls.getDeclaredConstructor(
                    String.class, String.class, int.class, int.class, int.class, int.class);
            final Constructor<?> outCtor = outCls.getDeclaredConstructor(List.class, List.class);
            tileCtor.setAccessible(true);
            outCtor.setAccessible(true);

            int count = 0;
            for (Method m : post.getDeclaredMethods()) {
                if (!m.getName().equals("processPostLoad")) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length != 4 || pt[2] != boolean.class) continue;
                Hooks.hookMethod(m, new MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!active(param)) return;
                        // 순정 4열 재패킹은 끄고, 정리는 after 에서 N열 기준으로
                        param.setObjectExtra("repack", param.args[2]);
                        param.args[2] = Boolean.FALSE;
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.getObjectExtra("repack") == null) return;
                        try {
                            Object res = param.getResult();
                            if (res == null) return;
                            List<?> dyn = (List<?>) Refl.getObjectField(res, "dynamicTileIncludedGridTileDataList");
                            List<?> upd = (List<?>) Refl.getObjectField(res, "repackUpdatedGridTileDataList");
                            List<Object> dynFit = fit(dyn, tileCtor);
                            List<Object> updFit = upd == dyn ? dynFit : fit(upd, tileCtor);
                            if (dynFit == null && updFit == null) return;
                            param.setResult(outCtor.newInstance(
                                    dynFit != null ? dynFit : dyn, updFit != null ? updFit : upd));
                            if (Hook.debug) log("8.5 repacked tiles into " + Hook.cols + " columns");
                        } catch (Throwable t) {
                            log("8.5 repack failed: " + t);
                        }
                    }
                });
                count++;
            }
            log("8.5 repack hook: " + count + " method(s)");
        } catch (Throwable t) {
            log("8.5 repack hook failed: " + t);
        }
    }

    private static boolean active(MethodHook.MethodHookParam param) {
        if (!Hook.repack || Hook.cols == STOCK_COLUMNS) return false;
        Object type = param.args[3];
        return type != null && "PORTRAIT".equals(type.toString());
    }

    /** 저장된 위치가 N열 안에 맞고 안 겹치면 그대로, 아니면 그 타일만 빈 칸으로 옮김. */
    private static List<Object> fit(List<?> tiles, Constructor<?> tileCtor) throws Exception {
        if (tiles == null || tiles.isEmpty()) return null;
        Map<String, int[]> orig = new HashMap<>();
        for (Object t : tiles) {
            orig.put(Hook.tileKey(t), new int[]{
                    Refl.getIntField(t, "spanX"), Refl.getIntField(t, "spanY"),
                    Refl.getIntField(t, "spanWidth"), Refl.getIntField(t, "spanHeight")});
        }
        return Hook.restoreTiles(tiles, orig, tileCtor);
    }

    /* ---------- 타일 크기 조절 최대 폭 4 -> 열 수 ---------- */
    private static void hookResizeLimits(ClassLoader cl) {
        final Method boxImpl;
        final Constructor<?> boxCtor;
        final Class<?> intSize;
        try {
            intSize = Refl.findClass(INT_SIZE, cl);
            Method bm = null;
            Constructor<?> bc = null;
            try {
                bm = intSize.getDeclaredMethod("box-impl", long.class);
                bm.setAccessible(true);
            } catch (NoSuchMethodException e) {
                bc = intSize.getDeclaredConstructor(long.class);
                bc.setAccessible(true);
            }
            boxImpl = bm;
            boxCtor = bc;
        } catch (Throwable t) {
            log("8.5 resize hooks skipped (IntSize): " + t);
            return;
        }
        MethodHook constraints = new MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                int cols = Hook.cols;
                if (cols <= STOCK_COLUMNS) return;
                Object c = param.getResult();
                if (c == null) return;
                long max = Refl.getLongField(c, "max");
                if ((int) (max >> 32) != STOCK_COLUMNS) return;
                int gridCols = (int) param.args[0];
                int w = gridCols > STOCK_COLUMNS ? Math.min(gridCols, cols) : cols;
                Refl.setLongField(c, "max", (((long) w) << 32) | (max & 0xFFFFFFFFL));
            }
        };
        MethodHook validate = new MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                int cols = Hook.cols;
                if (cols <= STOCK_COLUMNS) return;
                Object r = param.getResult();
                if (r == null || !intSize.isInstance(r)) return;
                long packed = Refl.getLongField(r, "packedValue");
                int rw = (int) (packed >> 32);
                int req = (int) (((long) param.args[1]) >> 32);
                if (rw != STOCK_COLUMNS || req <= STOCK_COLUMNS) return;
                int gridCols = (int) param.args[0];
                int offX = (int) (((long) param.args[2]) >> 32);
                int w = Math.min(Math.min(req, gridCols - offX), cols);
                if (w <= rw) return;
                try {
                    long v = (((long) w) << 32) | (packed & 0xFFFFFFFFL);
                    param.setResult(boxImpl != null ? boxImpl.invoke(null, v) : boxCtor.newInstance(v));
                } catch (Throwable t) {
                    if (Hook.debug) log("8.5 validate: " + t);
                }
            }
        };
        int count = 0;
        for (String name : RESIZE_CLASSES) {
            try {
                Class<?> cls = Refl.findClass(ITEMS_PKG + name, cl);
                for (Method m : cls.getDeclaredMethods()) {
                    if (Modifier.isAbstract(m.getModifiers())) continue;
                    Class<?>[] pt = m.getParameterTypes();
                    if (m.getName().equals("resizeConstraints") && pt.length == 1 && pt[0] == int.class) {
                        Hooks.hookMethod(m, constraints);
                        count++;
                    } else if (m.getName().startsWith("validateTileSpanSize") && pt.length == 4
                            && pt[0] == int.class && pt[1] == long.class && pt[2] == long.class
                            && m.getReturnType() == intSize) {
                        Hooks.hookMethod(m, validate);
                        count++;
                    }
                }
            } catch (Throwable t) {
                log("8.5 resize hook " + name + " failed: " + t);
            }
        }
        log("8.5 resize hooks: " + count);
    }
}
