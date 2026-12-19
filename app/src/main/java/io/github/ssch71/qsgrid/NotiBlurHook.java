/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import java.lang.reflect.Method;

/**
 * 알림 카드 배경(블러·투명도)을 모두 같게.
 *
 * 근거 (One UI 9.0 SystemUI 디컴파일):
 * - "알림 더보기"(중요하지 않은 알림 묶음): updateCurrentBackgroundDimmedAlpha -> updateInsignificantAlpha(접힘 0)
 *   으로 배경 투명도를 (다크 56 / 라이트 102) 로 낮춤 -> 항상 1 을 넘겨 사용자 알림 투명도로.
 * - 앱이 직접 그린 커스텀 알림(예: KT 데이터): ActivatableNotificationView.isBlurBackground 와
 *   NotificationColorPicker.isNeedToUpdated 가 NotificationColorPicker.isCustom 이면 블러·투명도를 뺌.
 *   이 두 곳 안에서만 커스텀이 아닌 것처럼 보이게 함 (글씨색 등 다른 곳의 판정은 그대로).
 *   색을 입힌(colorized) 알림은 앱 색을 지키려고 그대로 둠.
 */
final class NotiBlurHook {
    private static final String VIEW = "com.android.systemui.statusbar.notification.row.ActivatableNotificationView";
    private static final String ROW = "com.android.systemui.statusbar.notification.row.ExpandableNotificationRow";
    private static final String PICKER = "noticolorpicker.NotificationColorPicker";

    static volatile boolean unify = true;

    /* 블러·배경 투명도를 정하는 중인지 (이때만 커스텀 판정을 바꿈) */
    private static final ThreadLocal<Integer> scope = new ThreadLocal<>();

    private NotiBlurHook() {}

    private static void enter() {
        Integer v = scope.get();
        scope.set(v == null ? 1 : v + 1);
    }

    private static void exit() {
        Integer v = scope.get();
        if (v == null || v <= 1) scope.remove();
        else scope.set(v - 1);
    }

    private static boolean inScope() {
        return unify && scope.get() != null;
    }

    private static boolean colorized(Object row) {
        try {
            Object adapter = Refl.getObjectField(row, "mEntryAdapter");
            Object sbn = adapter == null ? null : Refl.callMethod(adapter, "getSbn");
            Object n = sbn == null ? null : Refl.callMethod(sbn, "getNotification");
            return n != null && (boolean) Refl.callMethod(n, "isColorized");
        } catch (Throwable t) {
            return true; // 모르면 건드리지 않음
        }
    }

    static void install(ClassLoader cl) {
        int n = 0;
        try {
            Class<?> c = Refl.findClass(VIEW, cl);
            Hooks.findAndHookMethod(c, "updateInsignificantAlpha", float.class, new MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (unify) param.args[0] = 1.0f;
                }
            });
            n++;
            MethodHook scoped = new MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    enter();
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    exit();
                }
            };
            for (String m : new String[]{"isBlurBackground", "updateCurrentBackgroundDimmedAlpha",
                    "updateInsignificantAlpha", "initBlurBackground"}) {
                try {
                    Hooks.hookAllMethods(c, m, scoped);
                    n++;
                } catch (Throwable t) {
                    Hooks.log("noti blur scope " + m + ": " + t);
                }
            }
        } catch (Throwable t) {
            Hooks.log("noti blur view hooks failed: " + t);
        }
        try {
            Class<?> picker = Refl.findClass(PICKER, cl);
            Class<?> row = Refl.findClass(ROW, cl);
            Method isCustom = picker.getDeclaredMethod("isCustom", row);
            Hooks.hookMethod(isCustom, new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (inScope() && Boolean.TRUE.equals(param.getResult()) && !colorized(param.args[0])) {
                        param.setResult(false);
                    }
                }
            });
            n++;
            // isCustom 이 isNeedToUpdated 안에 인라인될 수 있어 여기서도 같은 판정
            Method need = picker.getDeclaredMethod("isNeedToUpdated", row);
            Hooks.hookMethod(need, new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!inScope() || Boolean.TRUE.equals(param.getResult())) return;
                    Object r = param.args[0];
                    if (colorized(r)) return;
                    try {
                        Object adapter = Refl.getObjectField(r, "mEntryAdapter");
                        if (adapter == null) return;
                        boolean promotedOngoing = (boolean) Refl.callMethod(adapter, "isPromotedState")
                                && (boolean) Refl.callMethod(adapter, "isOngoingActivity");
                        boolean progress = (boolean) Refl.callMethod(adapter, "isProgressStyle");
                        if (!promotedOngoing && !progress) param.setResult(true);
                    } catch (Throwable ignored) {
                    }
                }
            });
            n++;
        } catch (Throwable t) {
            Hooks.log("noti blur picker hooks failed: " + t);
        }
        Hooks.log("noti blur unify hooks: " + n);
    }
}
