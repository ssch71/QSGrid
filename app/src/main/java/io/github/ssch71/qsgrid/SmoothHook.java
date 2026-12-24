/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.content.Context;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

/**
 * 태블릿 팝오버 퀵패널 애니메이션 부담 줄이기.
 *
 * 폰의 전체 화면 퀵패널에는 없고 팝오버에만 있는 일 (One UI 9.0 디컴파일 기준):
 *  1. PanelPopOverManager#setBlurArea: 크기나 위치가 조금만 바뀌어도 배경 1개 + 그림자 2개에 setLayoutParams
 *     -> 움직이는 동안 셰이드 창 전체를 매 프레임 다시 재고 배치함.
 *     여기서는 LayoutParams 값만 바꿔 두고 그 세 뷰만 직접 재고 배치한다 (좌우로 밀 때는 translationX 만).
 *  2. SecQSBlurShadowView#setAlpha: 알파가 바뀔 때마다 그림자 반경(60px * 알파)도 바꿔서 매 프레임 새로 흐림을 만들고,
 *     뷰 알파 때문에 패널만 한 임시 버퍼를 두 장 더 씀.
 *     여기서는 반경을 고정하고 그림자 색의 투명도로만 흐려지게 한다 (완전히 열린 모습은 순정과 같음).
 * 조건이 맞지 않거나 예외가 나면 그 호출은 순정 코드가 그대로 처리한다.
 */
final class SmoothHook {
    private static final String POPOVER = "com.android.systemui.shade.PanelPopOverManager";
    private static final String SHADOW = "com.android.systemui.blur.SecQSBlurShadowView";
    private static final String DEVICE_STATE = "com.android.systemui.util.DeviceState";

    static volatile boolean enabled = true;
    private static Class<?> deviceState;
    private static boolean areaFailed, shadowFailed;

    private SmoothHook() {}

    static void install(ClassLoader cl) {
        int n = 0;
        try {
            deviceState = Refl.findClass(DEVICE_STATE, cl);
            n += Hooks.hookAllMethods(Refl.findClass(POPOVER, cl), "setBlurArea", new MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!enabled || areaFailed) return;
                    try {
                        if (setBlurArea(param.thisObject, (int) param.args[0], (int) param.args[1])) param.setResult(null);
                    } catch (Throwable t) {
                        areaFailed = true; // 구조가 다르면 다시 시도하지 않고 순정으로
                        Hooks.log("smooth area off: " + t);
                    }
                }
            }).size();
        } catch (Throwable t) {
            Hooks.log("smooth area hook failed: " + t);
        }
        try {
            n += Hooks.hookAllMethods(Refl.findClass(SHADOW, cl), "setAlpha", new MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!enabled || shadowFailed) return;
                    float f = (float) param.args[0];
                    if (!(f > 0f && f < 1f)) return;
                    param.setObjectExtra("f", f);
                    param.args[0] = 1f;
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object e = param.getObjectExtra("f");
                    if (e == null) return;
                    View v = (View) param.thisObject;
                    if (v.getAlpha() == 0f) return; // 순정이 숨기기로 한 상태
                    try {
                        float f = (float) e;
                        int color = Refl.getIntField(v, "color");
                        int a = Math.round((color >>> 24) * f);
                        ((Paint) Refl.getObjectField(v, "paint")).setShadowLayer(
                                (float) Refl.getObjectField(v, "radius"), (float) Refl.getObjectField(v, "dx"),
                                (float) Refl.getObjectField(v, "dy"), (color & 0x00FFFFFF) | (a << 24));
                    } catch (Throwable t) {
                        shadowFailed = true;
                        Hooks.log("smooth shadow off: " + t);
                    }
                }
            }).size();
        } catch (Throwable t) {
            Hooks.log("smooth shadow hook failed: " + t);
        }
        Hooks.log("smooth hooks: " + n);
    }

    /** 순정 setBlurArea + setShadowArea 와 같은 결과. 처리했으면 true, 순정에 맡길 거면 (아무것도 안 바꾸고) false. */
    private static boolean setBlurArea(Object m, int w, int h) {
        if (Refl.getBooleanField(m, "isAnimating") || w <= 0 || h <= 0) return false;
        View blur = (View) Refl.getObjectField(m, "blurView");
        View large = (View) Refl.getObjectField(m, "largeShadowView");
        View small = (View) Refl.getObjectField(m, "smallShadowView");
        if (!ready(blur) || !ready(large) || !ready(small)) return false;

        Object picker = Refl.getObjectField(m, "secQSPanelResourcePicker");
        float x = (float) Refl.callMethod(picker, "getQsFrameX");
        if (Float.isNaN(x)) return false;
        int top = Refl.getIntField(m, "blurViewTopMargin");
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) blur.getLayoutParams();
        if (lp.width == w && lp.height == h && lp.topMargin == top && blur.getTranslationX() == x) return true;

        Context ctx = (Context) Refl.getObjectField(m, "context");
        Object target = Refl.callMethod(Refl.getObjectField(picker, "resourcePickHelper"), "getTargetPicker");
        int room = screenWidth(ctx) - (int) Refl.callMethod(target, "getPanelWidth", ctx);
        float dx = room == 0 ? 0f : x * -4f / room;
        int dl = Refl.getIntField(m, "largeShadowViewDistanceFromBlur");
        int ds = Refl.getIntField(m, "smallShadowViewDistanceFromBlur");
        // 색은 순정이 처음 넣은 값을 그대로 씀. 아직 안 넣었거나 여백이 다르면 순정에 맡김
        float rl = (float) Refl.getObjectField(large, "radius");
        if (rl == 0f || (float) Refl.getObjectField(small, "radius") == 0f
                || (float) Refl.getObjectField(large, "contentInset") != dl
                || (float) Refl.getObjectField(small, "contentInset") != ds) return false;

        Refl.setObjectField(large, "dx", dx);
        place(large, w + 2 * dl, h + 2 * dl, top - dl, x);
        place(small, w + 2 * ds, h + 2 * ds, top - ds, x);
        place(blur, w, h, top, x);
        return true;
    }

    private static int screenWidth(Context ctx) {
        try {
            java.lang.reflect.Method g = screenWidthMethod;
            if (g == null) {
                g = deviceState.getDeclaredMethod("getScreenWidth", Context.class);
                g.setAccessible(true);
                screenWidthMethod = g;
            }
            return (int) g.invoke(null, ctx);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    private static java.lang.reflect.Method screenWidthMethod;

    /** 이미 한 번 배치됐고, 부모가 FrameLayout 이고, 위쪽 기준일 때만 직접 배치할 수 있음 */
    private static boolean ready(View v) {
        if (v == null || v.getVisibility() == View.GONE || v.getWidth() <= 0 || v.getHeight() <= 0) return false;
        if (v.isLayoutRequested() || !(v.getParent() instanceof FrameLayout)) return false;
        if (!(v.getLayoutParams() instanceof FrameLayout.LayoutParams)) return false;
        int g = ((FrameLayout.LayoutParams) v.getLayoutParams()).gravity;
        return g == -1 || (g & Gravity.VERTICAL_GRAVITY_MASK) == Gravity.TOP;
    }

    private static void place(View v, int w, int h, int topMargin, float x) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
        if (lp.width != w || lp.height != h || lp.topMargin != topMargin) {
            // setLayoutParams 를 부르지 않음 = 창 전체 재배치 없음. 값은 남겨서 다음 전체 배치 때도 같은 결과
            lp.width = w;
            lp.height = h;
            lp.topMargin = topMargin;
            FrameLayout p = (FrameLayout) v.getParent();
            int g = lp.gravity == -1 ? Gravity.TOP | Gravity.START : lp.gravity;
            int hg = Gravity.getAbsoluteGravity(g, p.getLayoutDirection()) & Gravity.HORIZONTAL_GRAVITY_MASK;
            int pl = p.getPaddingLeft(), pr = p.getWidth() - p.getPaddingRight();
            int l;
            if (hg == Gravity.CENTER_HORIZONTAL) l = pl + (pr - pl - w) / 2 + lp.leftMargin - lp.rightMargin;
            else if (hg == Gravity.RIGHT) l = pr - w - lp.rightMargin;
            else l = pl + lp.leftMargin;
            int t = p.getPaddingTop() + topMargin;
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
            v.layout(l, t, l + w, t + h);
        }
        if (v.getTranslationX() != x) v.setTranslationX(x);
    }
}
