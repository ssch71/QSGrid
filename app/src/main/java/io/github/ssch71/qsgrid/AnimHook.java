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
import android.content.SharedPreferences;
import android.view.View;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;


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
    private static volatile AnimConfig cfg = AnimConfig.preset(AnimConfig.STOCK);
    private static boolean startHooked, springHooked, springActive;

    private static final ThreadLocal<int[]> transDepth = ThreadLocal.withInitial(() -> new int[1]);
    /** 이미 손댄 애니메이터 -> 우리가 넣은 길이 (같은 애니메이터에 두 번 배율이 걸리지 않게) */
    private static final Map<Animator, Long> touched = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Animator, Boolean> tagged = Collections.synchronizedMap(new WeakHashMap<>());
    private static final PopOverSpring spring = new PopOverSpring();

    private AnimHook() {}

    private static void log(String s) {
        Hooks.log(s);
        android.util.Log.i("QSGrid", s);
    }

    static void setClassLoader(ClassLoader loader) {
        cl = loader;
    }

    static void install() {
        hookFling();
        hookTransitionBlur();
        ensureLazyHooks();
    }

    /** Hook 이 설정을 (다시) 읽을 때마다 불림 */
    static void onPrefs(SharedPreferences p) {
        cfg = AnimConfig.load(p);
        log("anim: " + cfg);
        if (cl != null) ensureLazyHooks();
    }

    private static boolean debug() {
        return Hook.debug;
    }

    /** 필요할 때만 거는 훅 (기본 프리셋이면 안 건다) */
    private static synchronized void ensureLazyHooks() {
        AnimConfig c = cfg;
        if (!startHooked && !c.seg(AnimConfig.TRANS).isStock()) hookAnimatorStart();
        if (!springHooked && c.spring) hookSpring();
    }

    /* ---------- 펼치기 / 접기 / 퀵패널 확장 플링 ---------- */
    private static void hookFling() {
        MethodHook h = new MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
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
                    if (debug()) log("fling hook: " + t);
                }
            }
        };
        int total = 0;
        for (String name : FLING_CLASSES) {
            Class<?> c = Refl.findClassIfExists(name, cl);
            if (c == null) continue;
            int count = 0;
            for (Method m : c.getDeclaredMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (!m.getName().equals("apply") || pt.length < 4) continue;
                if (!Animator.class.isAssignableFrom(pt[0]) || pt[1] != float.class || pt[2] != float.class) continue;
                Hooks.hookMethod(m, h);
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
        // 스택 위쪽(가까운 호출자)부터 본다. 좌우 전환도 SecNotificationPanelViewController 를 거치므로
        // PanelSlideEventHandler 를 먼저 걸러야 펼치기/접기로 잘못 분류되지 않는다.
        for (StackTraceElement e : new Throwable().getStackTrace()) {
            String n = e.getClassName();
            if (n.contains("PanelSlideEventHandler")) return AnimConfig.SWITCH;
            if (n.contains("SubScreen")) return -1;     // 플립 커버 화면 퀵패널
            if (n.contains("QuickSettingsController")) return AnimConfig.TRANS;
            if (n.contains("NotificationPanelViewController")) return OPEN_OR_CLOSE;
            if (first == null && !n.contains("FlingAnimationUtils")
                    && (n.startsWith("com.android.systemui") || n.startsWith("com.samsung"))) {
                first = n + "#" + e.getMethodName();
            }
        }
        if (debug()) log("anim fling from other caller, skipped: " + first);
        return -1;
    }

    /** 시작 직전(다른 setDuration 이 끝난 뒤)에 길이/곡선을 바꾼다. */
    private static void tag(Animator a, final int seg) {
        tagged.put(a, Boolean.TRUE);
        a.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationStart(Animator animation) {
                animation.removeListener(this);
                adjustFling(animation, seg);
            }
        });
    }

    /* 손을 뗄 때의 플링 길이 보정. 플링은 손 속도에 맞춰 짧게(빠르게 던지면 100ms 안팎) 잡히므로
     * 배율만 곱하면 차이가 거의 안 느껴진다. 배율이 1보다 크면 최소 길이, 작으면 최대 길이도 같이 맞춘다. */
    private static final long FLING_FLOOR_MS = 240, FLING_CEIL_MS = 360;

    /**
     * 플링 애니메이터의 길이/곡선을 바꾼다. 곡선을 통째로 바꾸면 손을 뗀 순간 속도가 튀어 어색하므로,
     * 원래 곡선의 시작 기울기(= 손 속도)를 새 길이에 맞춰 이어 붙이고 끝 모양만 고른 곡선을 따른다.
     */
    private static void adjustFling(Animator a, int seg) {
        AnimConfig.Seg s = cfg.seg(seg);
        if (s.isStock() || !(a instanceof ValueAnimator)) {
            adjust(a, seg, false);
            return;
        }
        long before = a.getDuration();
        if (before <= 0) return;
        Long mine = touched.get(a);
        if (mine != null && mine == before) return;
        float scale = s.scale / 100f;
        long after = Math.round(before * scale);
        if (scale > 1f) after = Math.max(after, Math.round(FLING_FLOOR_MS * scale));
        else if (scale < 1f) after = Math.min(after, Math.round(FLING_CEIL_MS * scale));
        after = Math.max(16L, after);

        TimeInterpolator orig = ((ValueAnimator) a).getInterpolator();
        float k0 = startSlope(orig);
        float k = Math.max(0f, Math.min(8f, k0 * after / (float) before));
        float[] p = s.points();
        float x2 = p != null ? p[2] : AnimConfig.FLING_END[0];
        float y2 = p != null ? p[3] : AnimConfig.FLING_END[1];
        float x1 = 0.3f;
        if (k * x1 > 1f) x1 = 1f / k;
        float y1 = x1 * k;
        a.setDuration(after);
        a.setInterpolator(new android.view.animation.PathInterpolator(x1, y1, x2, y2));
        touched.put(a, after);
        if (debug()) {
            log("anim " + AnimConfig.SEG_KEYS[seg] + " fling: " + before + "ms -> " + after + "ms, start slope "
                    + k0 + " -> " + k + ", end " + x2 + "," + y2);
        }
    }

    /** 보간 곡선의 시작 기울기 (0 근처에서 진행률/시간). 알 수 없으면 1. */
    private static float startSlope(TimeInterpolator ip) {
        if (ip == null) return 1f;
        try {
            float t = 0.01f;
            float k = ip.getInterpolation(t) / t;
            return Float.isNaN(k) || Float.isInfinite(k) ? 1f : Math.max(0f, k);
        } catch (Throwable t) {
            return 1f;
        }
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
        if (debug()) {
            log("anim " + AnimConfig.SEG_KEYS[seg] + ": " + before + "ms -> " + a.getDuration() + "ms " + s);
        }
    }

    /* ---------- 팝오버 크기 전환 (함께 보기 <-> 전체 퀵패널) ---------- */
    private static void hookTransitionBlur() {
        try {
            Class<?> mgr = Refl.findClass(POPOVER, cl);
            MethodHook h = new MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    transDepth.get()[0]++;
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    int[] d = transDepth.get();
                    if (d[0] > 0) d[0]--;
                }
            };
            int n = Hooks.hookAllMethods(mgr, "transitionBlurAnim", h).size();
            log("anim transition hook: " + n + " method(s)");
        } catch (Throwable t) {
            log("anim transition hook failed: " + t);
        }
    }

    /** transitionBlurAnim 안에서 시작되는 애니메이터만 바꾼다. */
    private static void hookAnimatorStart() {
        startHooked = true;
        MethodHook h = new MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (transDepth.get()[0] == 0) return;
                try {
                    adjust((Animator) param.thisObject, AnimConfig.TRANS, true);
                } catch (Throwable t) {
                    if (debug()) log("anim start hook: " + t);
                }
            }
        };
        try {
            Hooks.findAndHookMethod(ValueAnimator.class, "start", h);
            Hooks.findAndHookMethod(AnimatorSet.class, "start", h);
            log("anim start hook ok");
        } catch (Throwable t) {
            log("anim start hook failed: " + t);
        }
    }

    /* ---------- 팝오버 스프링 (실험적) ---------- */
    private static void hookSpring() {
        springHooked = true;
        try {
            Class<?> mgr = Refl.findClass(POPOVER, cl);
            Hooks.hookAllMethods(mgr, "setBlurArea", new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        AnimConfig c = cfg;
                        if (!c.spring) {
                            if (springActive) {
                                spring.reset();
                                springActive = false;
                            }
                            return;
                        }
                        Object m = param.thisObject;
                        View panel = (View) Refl.getObjectField(m, "mView");
                        if (panel == null) return;
                        View anchor = (View) Refl.getObjectField(m, "blurView");
                        boolean pop = (boolean) Refl.callMethod(m, "getNeedToPopOver");
                        float e = (float) Refl.callMethod(m, "getShadeExpansion");
                        spring.configure(c.minScale / 100f, c.stiffness, c.damping / 100f, c.drop);
                        springActive = true;
                        spring.update(panel, anchor, pop, e);
                    } catch (Throwable t) {
                        if (debug()) log("popover anim: " + t);
                    }
                }
            });
            log("popover spring hook ok");
        } catch (Throwable t) {
            log("popover spring hook failed: " + t);
        }
    }
}
