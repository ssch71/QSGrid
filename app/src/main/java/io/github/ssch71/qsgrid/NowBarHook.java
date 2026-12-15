/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.PointF;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 상태바 Now Bar(진행 중 활동) 카드를 세로 화면에서도 왼쪽에 연다.
 *
 * 근거 (삼성 SystemUI 디컴파일, One UI 8.x 계열):
 * OngoingCardController 가 카드 위치를 PointF 로 계산할 때
 *   태블릿 && orientation == LANDSCAPE  -> x = dimen/ongoing_activity_card_tablet_landscape_left_margin - marginStart
 *   그 외(세로)                          -> x = (mExpandedView.width - mCardStackView.width) / 2 - marginStart  (가운데)
 * 세로일 때 가운데 값이 나오면 가로와 같은 왼쪽 여백으로 바꾼다.
 */
final class NowBarHook {
    private static final String CONTROLLER =
            "com.android.systemui.statusbar.phone.ongoingactivity.OngoingCardController";
    private static final String LEFT_MARGIN = "ongoing_activity_card_tablet_landscape_left_margin";

    private NowBarHook() {}

    private static void log(String s) {
        XposedBridge.log("QSGrid: " + s);
        android.util.Log.i("QSGrid", s);
    }

    static void install(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass(CONTROLLER, cl);
            XC_MethodHook h = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!Hook.nowBarLeft) return;
                    try {
                        adjust(param);
                    } catch (Throwable t) {
                        if (Hook.debug) log("now bar: " + t);
                    }
                }
            };
            int count = 0;
            for (Method m : c.getDeclaredMethods()) {
                if (m.getReturnType() != PointF.class || m.getParameterTypes().length != 0) continue;
                if (java.lang.reflect.Modifier.isStatic(m.getModifiers())) continue;
                XposedBridge.hookMethod(m, h);
                count++;
            }
            log("now bar hook: " + count + " method(s)");
        } catch (Throwable t) {
            log("now bar hook failed: " + t);
        }
    }

    private static void adjust(XC_MethodHook.MethodHookParam param) {
        PointF p = (PointF) param.getResult();
        if (p == null) return;
        Object self = param.thisObject;
        Context ctx = (Context) XposedHelpers.getObjectField(self, "mContext");
        Resources res = ctx.getResources();
        if (res.getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE) return;
        View expanded = (View) XposedHelpers.getObjectField(self, "mExpandedView");
        View stack = (View) XposedHelpers.getObjectField(self, "mCardStackView");
        if (expanded == null || stack == null || stack.getWidth() == 0) return;

        float center = (expanded.getWidth() - stack.getWidth()) / 2f;
        int marginStart = 0;
        ViewGroup.LayoutParams lp = stack.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            marginStart = ((ViewGroup.MarginLayoutParams) lp).getMarginStart();
        }
        // 가운데 정렬 값일 때만 바꾼다 (다른 PointF 계산은 건드리지 않음)
        if (Math.abs(p.x - (center - marginStart)) > 1.5f) return;

        float left;
        int id = res.getIdentifier(LEFT_MARGIN, "dimen", "com.android.systemui");
        try {
            left = id != 0 ? res.getDimension(id) : 16f * res.getDisplayMetrics().density;
        } catch (Resources.NotFoundException e) {
            left = 16f * res.getDisplayMetrics().density;
        }
        if (left >= center) return;
        float x = left - marginStart;
        if (Hook.debug) log("now bar card x " + p.x + " -> " + x);
        param.setResult(new PointF(x, p.y));
    }
}
