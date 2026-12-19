/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

/**
 * "알림 더보기"(중요하지 않은 알림 묶음) 카드를 다른 알림과 같은 배경으로.
 *
 * 근거 (One UI 9.0 SystemUI 디컴파일): ActivatableNotificationView.updateCurrentBackgroundDimmedAlpha 가
 * 중요하지 않은 알림이면 updateInsignificantAlpha(접힘 0 / 펼침 1) 를 부르고, 이 값으로
 * 배경 투명도를 (다크 56 / 라이트 102) ~ 사용자 알림 투명도(mCustomedAlpha) 사이에서 정함.
 * 접힌 "알림 더보기" 만 더 연하게 보이는 이유. 켜면 항상 1 (= 다른 알림과 같은 투명도) 을 씀.
 */
final class NotiBlurHook {
    private static final String VIEW = "com.android.systemui.statusbar.notification.row.ActivatableNotificationView";

    static volatile boolean unify = true;

    private NotiBlurHook() {}

    static void install(ClassLoader cl) {
        try {
            Class<?> c = Refl.findClass(VIEW, cl);
            Hooks.findAndHookMethod(c, "updateInsignificantAlpha", float.class, new MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (unify) param.args[0] = 1.0f;
                }
            });
            Hooks.log("noti blur unify hook ok");
        } catch (Throwable t) {
            Hooks.log("noti blur unify hook failed: " + t);
        }
    }
}
