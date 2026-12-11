/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.content.res.Resources;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.IXposedHookInitPackageResources;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_InitPackageResources;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class Hook implements IXposedHookLoadPackage, IXposedHookInitPackageResources {
    private static final String TAG = "QSGrid";
    private static final String SYSUI = "com.android.systemui";
    private static final String[] DEBUG_KEYWORDS = {
            "column", "tile", "row", "qs", "quick", "panel", "grid", "span"
    };

    private static int cols = Prefs.DEF_COLS;
    private static int quick = Prefs.DEF_QUICK;
    private static boolean debug;
    private static Map<String, Integer> resOverrides = Collections.emptyMap();
    private static Map<String, Integer> methodOverrides = Collections.emptyMap();
    private static boolean loaded;

    private static final Map<Integer, String> nameCache = new HashMap<>();
    private static final Set<String> logged = new HashSet<>();

    private static void log(String s) {
        XposedBridge.log(TAG + ": " + s);
        android.util.Log.i(TAG, s);
    }

    private static synchronized void loadPrefs() {
        if (loaded) return;
        loaded = true;
        XSharedPreferences p = new XSharedPreferences(Prefs.PKG, Prefs.FILE);
        p.reload();
        if (!p.getFile().canRead()) log("prefs not readable, using defaults");
        cols = clamp(p.getInt(Prefs.K_COLS, Prefs.DEF_COLS), 2, 10);
        quick = clamp(p.getInt(Prefs.K_QUICK, Prefs.DEF_QUICK), 1, 16);
        debug = p.getBoolean(Prefs.K_DEBUG, false);
        resOverrides = Prefs.parse(p.getString(Prefs.K_RES, Prefs.DEF_RES), cols, quick);
        methodOverrides = Prefs.parse(p.getString(Prefs.K_METHODS, Prefs.DEF_METHODS), cols, quick);
        log("cols=" + cols + " quick=" + quick + " res=" + resOverrides + " methods=" + methodOverrides);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /* XML(@integer/...) 참조까지 잡기 위한 리소스 치환 */
    @Override
    public void handleInitPackageResources(XC_InitPackageResources.InitPackageResourcesParam resparam) {
        if (!SYSUI.equals(resparam.packageName)) return;
        loadPrefs();
        for (Map.Entry<String, Integer> e : resOverrides.entrySet()) {
            try {
                resparam.res.setReplacement(SYSUI, "integer", e.getKey(), e.getValue());
                log("res replaced: integer/" + e.getKey() + " -> " + e.getValue());
            } catch (Throwable t) {
                log("res not found: integer/" + e.getKey());
            }
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!SYSUI.equals(lpparam.packageName)) return;
        loadPrefs();
        hookGetInteger();
        hookMethods(lpparam.classLoader);
    }

    /* 코드에서 getInteger()로 읽는 값 치환 + 디버그 시 후보 이름 로깅 */
    private void hookGetInteger() {
        XposedHelpers.findAndHookMethod(Resources.class, "getInteger", int.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                int id = (int) param.args[0];
                if ((id >>> 24) != 0x7f) return;
                String name = entryName((Resources) param.thisObject, id);
                if (name == null) return;
                Integer ov = resOverrides.get(name);
                if (ov != null) {
                    if (debug && logged.add("ov:" + name)) {
                        log("getInteger " + name + " " + param.getResult() + " -> " + ov);
                    }
                    param.setResult(ov);
                } else if (debug && interesting(name) && logged.add(name)) {
                    log("candidate integer/" + name + " = " + param.getResult());
                }
            }
        });
    }

    private static String entryName(Resources res, int id) {
        synchronized (nameCache) {
            if (nameCache.containsKey(id)) return nameCache.get(id);
        }
        String name = null;
        try {
            name = res.getResourceEntryName(id);
        } catch (Throwable ignored) {
        }
        synchronized (nameCache) {
            nameCache.put(id, name);
        }
        return name;
    }

    private static boolean interesting(String name) {
        String n = name.toLowerCase();
        for (String k : DEBUG_KEYWORDS) if (n.contains(k)) return true;
        return false;
    }

    /* "클래스#메서드=값" 형태의 int 반환 메서드 덮어쓰기 */
    private void hookMethods(ClassLoader cl) {
        for (Map.Entry<String, Integer> e : methodOverrides.entrySet()) {
            String spec = e.getKey();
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
                            if (debug && logged.add("m:" + spec)) {
                                log(spec + " " + param.getResult() + " -> " + value);
                            }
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
