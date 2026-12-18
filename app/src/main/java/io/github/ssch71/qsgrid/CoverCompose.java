/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * (실험) 커버 화면 퀵패널을 내부 화면과 같은 Compose 퀵패널로 교체.
 *
 * 근거 (One UI 9.0 SystemUI 디컴파일):
 * - 메인 퀵패널: SecQSPanelCompose(ViewController) 가 SecQSPanelComposeRoot 안에 ComposeView 를 붙이고
 *   SecQuickSettingScene 을 그림.
 * - SecQuickSettingScene 은 LocalDisplayType 을 DisplayKt.isCoverDisplay(context) 로 정하고,
 *   COVER 면 coverPanelItems(4열) 를 그리고 편집 모드·저장(SaveEventCoordinator, COVER)까지 있음.
 *   SecCoverQSPanelCompose 클래스는 남아 있지만 이 빌드에선 쓰이지 않음.
 * 방법: 메인 SecQSPanelCompose 생성 인자를 잡아 두었다가, 커버 퀵패널 창에 커버 컨텍스트로
 *   SecQSPanelComposeRoot + SecQSPanelCompose 를 하나 더 만들어 View 패널 위에 덮음.
 * 실패하면 원래 View 패널을 그대로 둠.
 */
final class CoverCompose {
    private static final String QS = "com.android.systemui.samsung.quicksetting.";
    private static final String PANEL_COMPOSE = QS + "SecQSPanelCompose";
    private static final String ROOT = QS + "view.SecQSPanelComposeRoot";
    private static final String COVER_PANEL = "com.android.systemui.qp.SubroomQuickSettingsQSPanelBaseView";

    static volatile boolean enabled = false;

    private static volatile Object[] composeArgs;
    private static Constructor<?> composeCtor, rootCtor;
    private static final Map<View, Object[]> attached = new WeakHashMap<>(); // 패널 -> {root, controller}

    private CoverCompose() {}

    private static void log(String s) {
        CoverQs.log(s);
    }

    static void install(ClassLoader cl) {
        int n = 0;
        try {
            Class<?> pc = Refl.findClass(PANEL_COMPOSE, cl);
            rootCtor = Refl.findClass(ROOT, cl).getDeclaredConstructor(Context.class);
            rootCtor.setAccessible(true);
            for (Constructor<?> k : pc.getDeclaredConstructors()) {
                if (k.getParameterTypes().length < 3) continue;
                composeCtor = k;
                k.setAccessible(true);
                Hooks.hookMethod(k, new MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object root = param.args[0];
                        if (root instanceof View && CoverStockEditor.isCover(((View) root).getContext())) return;
                        composeArgs = param.args.clone();
                    }
                });
                n++;
            }
            Class<?> panel = Refl.findClass(COVER_PANEL, cl);
            Hooks.findAndHookMethod(panel, "onAttachedToWindow", new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    View p = (View) param.thisObject;
                    if (enabled) p.post(() -> attach(p));
                }
            });
            n++;
        } catch (Throwable t) {
            log("cover compose hooks failed: " + t);
        }
        log("cover compose hooks: " + n + " (enabled=" + enabled + ")");
    }

    private static void attach(View panel) {
        synchronized (attached) {
            if (attached.containsKey(panel)) return;
        }
        Object[] args = composeArgs;
        if (args == null || composeCtor == null) {
            log("cover compose: main SecQSPanelCompose not created yet");
            return;
        }
        if (!(panel.getParent() instanceof ViewGroup)) return;
        ViewGroup host = (ViewGroup) panel.getParent();
        View root = null;
        try {
            Context ctx = panel.getContext();
            root = (View) rootCtor.newInstance(ctx);
            Object[] a = args.clone();
            a[0] = root;
            Object ctrl = composeCtor.newInstance(a);
            host.addView(root, host.indexOfChild(panel) + 1, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            Refl.callMethod(ctrl, "init");
            panel.setVisibility(View.INVISIBLE);
            synchronized (attached) {
                attached.put(panel, new Object[]{root, ctrl});
            }
            log("cover compose attached on display " + ctx.getDisplay().getDisplayId()
                    + " host=" + host.getClass().getSimpleName());
        } catch (Throwable t) {
            log("cover compose attach failed: " + t);
            if (root != null && root.getParent() == host) host.removeView(root);
            panel.setVisibility(View.VISIBLE);
        }
    }

    static void onPrefs() {
        if (enabled) return;
        synchronized (attached) {
            for (Map.Entry<View, Object[]> e : attached.entrySet()) {
                View panel = e.getKey();
                View root = (View) e.getValue()[0];
                panel.post(() -> {
                    if (root.getParent() instanceof ViewGroup) ((ViewGroup) root.getParent()).removeView(root);
                    panel.setVisibility(View.VISIBLE);
                });
            }
            attached.clear();
        }
    }
}
