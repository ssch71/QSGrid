/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.os.SystemClock;
import android.view.View;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 퀵패널 애니메이션 길이/곡선 조절.
 *
 * 근거 (삼성 SystemUI 디컴파일, One UI 8.x 계열):
 *  - 셰이드 펼치기/접기 플링: NotificationPanelViewController 가
 *    com.android.wm.shell.animation.FlingAnimationUtils#apply(Animator, cur, end, vel[, maxDist]) 로
 *    길이와 보간을 정한다 (mFlingAnimationUtils / mFlingAnimationUtilsClosing).
 *  - 함께 보기 -> 전체 퀵패널 플링: QuickSettingsControllerImpl 이 같은 FlingAnimationUtils#apply 를 쓴다.
 *  - 팝오버 크기 전환: PanelPopOverManager#transitionBlurAnim(boolean) 안에서
 *    ValueAnimator.ofInt(..) 를 480ms / 300ms, PathInterpolator(0.37, 0.3, 0.14, 1.34) 로 돌린다.
 *  - 팝오버 스프링(실험): PanelPopOverManager#setBlurArea 이후 mView 에 scale/translationY.
 * One UI 9 에서 이름이 바뀌었으면 훅 개수가 0 으로 로그에 남는다 (adb logcat -s QSGrid).
 */
final class AnimHook {
    private static final String[] FLING_CLASSES = {
            "com.android.wm.shell.animation.FlingAnimationUtils",
            "com.android.wm.shell.shared.animation.FlingAnimationUtils",
            "com.android.systemui.statusbar.FlingAnimationUtils",
    };
    private static final String POPOVER = "com.android.systemui.shade.PanelPopOverManager";

    private static final int OPEN_OR_CLOSE = 100;

    private static ClassLoader cl;
    private static XSharedPreferences prefs;
    private static boolean debug;
    private static volatile AnimConfig cfg = AnimConfig.preset(AnimConfig.STOCK);
    private static long lastCheck;
    private static boolean startHooked, springHooked, springActive;

    private static final ThreadLocal<int[]> transDepth = ThreadLocal.withInitial(() -> new int[1]);
    /** 이미 손댄 애니메이터 -> 우리가 넣은 길이 (같은 애니메이터에 두 번 배율이 걸리지 않게) */
    private static final Map<Animator, Long> touched = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Animator, Boolean> tagged = Collections.synchronizedMap(new WeakHashMap<>());
    private static final PopOverSpring spring = new PopOverSpring();

    private AnimHook() {}

    private static void log(String s) {
        XposedBridge.log("QSGrid: " + s);
        android.util.Log.i("QSGrid", s);
    }

    static void init(ClassLoader loader, XSharedPreferences p, boolean dbg) {
        cl = loader;
        prefs = p;
        debug = dbg;
        cfg = AnimConfig.load(p);
        log("anim: " + cfg);
        hookFling();
        hookTransitionBlur();
        ensureLazyHooks();
    }

    /** 설정 파일이 바뀌었으면 다시 읽는다 (SystemUI 재시작 없이 적용). 300ms 에 한 번만 확인. */
    private static void refresh() {
        long now = SystemClock.uptimeMillis();
        if (now - lastCheck < 300) return;
        lastCheck = now;
        try {
            if (prefs != null && prefs.hasFileChanged()) {
                prefs.reload();
                cfg = AnimConfig.load(prefs);
                log("anim reloaded: " + cfg);
                ensureLazyHooks();
            }
        } catch (Throwable t) {
            if (debug) log("anim reload failed: " + t);
        }
    }

    /** 필요할 때만 거는 훅 (기본 프리셋이면 안 건다) */
    private static void ensureLazyHooks() {
        AnimConfig c = cfg;
        if (!startHooked && !c.seg(AnimConfig.TRANS).isStock()) hookAnimatorStart();
        if (!springHooked && c.spring) hookSpring();
    }

    /* ---------- 펼치기 / 접기 / 퀵패널 확장 플링 ---------- */
    private static void hookFling() {
        XC_MethodHook h = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    refresh();
                    if (cfg.segsStock()) return;
                    if (!(param.args[0] instanceof Animator)) return;
                    Animator a = (Animator) param.args[0];
                    if (tagged.containsKey(a)) return;      // 4인자 apply -> 5인자 apply 중복
                    int seg = caller();
                    if (seg < 0) return;
                    if (seg == OPEN_OR_CLOSE) {
                        float cur = (float) param.args[1], end = (float) param.args[2];
                        seg = end > cur ? AnimConfig.OPEN : AnimConfig.CLOSE;
                    }
                    if (cfg.seg(seg).isStock()) return;
                    tag(a, seg);
                } catch (Throwable t) {
                    if (debug) log("fling hook: " + t);
                }
            }
        };
        int total = 0;
        for (String name : FLING_CLASSES) {
            Class<?> c = XposedHelpers.findClassIfExists(name, cl);
            if (c == null) continue;
            int count = 0;
            for (Method m : c.getDeclaredMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (!m.getName().equals("apply") || pt.length < 4) continue;
                if (!Animator.class.isAssignableFrom(pt[0]) || pt[1] != float.class || pt[2] != float.class) continue;
                XposedBridge.hookMethod(m, h);
                count++;
            }
            log("anim fling hook: " + name + " " + count + " method(s)");
            total += count;
        }
        if (total == 0) log("anim fling hook: FlingAnimationUtils not found");
    }

    /** 플링을 건 쪽이 누구인지 스택으로 판별. 퀵패널과 상관없는 플링(알림 밀기 등)은 -1. */
    private static int caller() {
        String first = null;
        for (StackTraceElement e : new Throwable().getStackTrace()) {
            String n = e.getClassName();
            if (n.contains("QuickSettingsController")) return AnimConfig.TRANS;
            if (n.contains("NotificationPanelViewController")) return OPEN_OR_CLOSE;
            if (first == null && !n.contains("FlingAnimationUtils")
                    && (n.startsWith("com.android.systemui") || n.startsWith("com.samsung"))) {
                first = n + "#" + e.getMethodName();
            }
        }
        if (debug) log("anim fling from other caller, skipped: " + first);
        return -1;
    }

    /** 시작 직전(다른 setDuration 이 끝난 뒤)에 길이/곡선을 바꾼다. */
    private static void tag(Animator a, final int seg) {
        tagged.put(a, Boolean.TRUE);
        a.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationStart(Animator animation) {
                animation.removeListener(this);
                adjust(animation, seg, false);
            }
        });
    }

    private static void adjust(Animator a, int seg, boolean withDelay) {
        AnimConfig.Seg s = cfg.seg(seg);
        if (s.isStock()) return;
        long before = a.getDuration();
        Long mine = touched.get(a);
        if (mine != null && mine == before) return;
        if (a instanceof AnimatorSet && before < 0) {
            for (Animator child : ((AnimatorSet) a).getChildAnimations()) adjust(child, seg, true);
        } else if (before > 0 && s.scale != 100) {
            a.setDuration(Math.max(1L, before * s.scale / 100));
        }
        if (withDelay && s.scale != 100 && a.getStartDelay() > 0) {
            a.setStartDelay(a.getStartDelay() * s.scale / 100);
        }
        TimeInterpolator ip = s.interpolator();
        if (ip != null && !(a instanceof AnimatorSet && before < 0)) a.setInterpolator(ip);
        touched.put(a, a.getDuration());
        if (debug) {
            log("anim " + AnimConfig.SEG_KEYS[seg] + ": " + before + "ms -> " + a.getDuration() + "ms " + s);
        }
    }

    /* ---------- 팝오버 크기 전환 (함께 보기 <-> 전체 퀵패널) ---------- */
    private static void hookTransitionBlur() {
        try {
            Class<?> mgr = XposedHelpers.findClass(POPOVER, cl);
            XC_MethodHook h = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    refresh();
                    transDepth.get()[0]++;
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    int[] d = transDepth.get();
                    if (d[0] > 0) d[0]--;
                }
            };
            int n = XposedBridge.hookAllMethods(mgr, "transitionBlurAnim", h).size();
            log("anim transition hook: " + n + " method(s)");
        } catch (Throwable t) {
            log("anim transition hook failed: " + t);
        }
    }

    /** transitionBlurAnim 안에서 시작되는 애니메이터만 바꾼다. */
    private static void hookAnimatorStart() {
        startHooked = true;
        XC_MethodHook h = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (transDepth.get()[0] == 0) return;
                try {
                    adjust((Animator) param.thisObject, AnimConfig.TRANS, true);
                } catch (Throwable t) {
                    if (debug) log("anim start hook: " + t);
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(ValueAnimator.class, "start", h);
            XposedHelpers.findAndHookMethod(AnimatorSet.class, "start", h);
            log("anim start hook ok");
        } catch (Throwable t) {
            log("anim start hook failed: " + t);
        }
    }

    /* ---------- 팝오버 스프링 (실험적) ---------- */
    private static void hookSpring() {
        springHooked = true;
        try {
            Class<?> mgr = XposedHelpers.findClass(POPOVER, cl);
            XposedBridge.hookAllMethods(mgr, "setBlurArea", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        refresh();
                        AnimConfig c = cfg;
                        if (!c.spring) {
                            if (springActive) {
                                spring.reset();
                                springActive = false;
                            }
                            return;
                        }
                        Object m = param.thisObject;
                        View panel = (View) XposedHelpers.getObjectField(m, "mView");
                        if (panel == null) return;
                        View anchor = (View) XposedHelpers.getObjectField(m, "blurView");
                        boolean pop = (boolean) XposedHelpers.callMethod(m, "getNeedToPopOver");
                        float e = (float) XposedHelpers.callMethod(m, "getShadeExpansion");
                        spring.configure(c.minScale / 100f, c.stiffness, c.damping / 100f, c.drop);
                        springActive = true;
                        spring.update(panel, anchor, pop, e);
                    } catch (Throwable t) {
                        if (debug) log("popover anim: " + t);
                    }
                }
            });
            log("popover spring hook ok");
        } catch (Throwable t) {
            log("popover spring hook failed: " + t);
        }
    }
}
