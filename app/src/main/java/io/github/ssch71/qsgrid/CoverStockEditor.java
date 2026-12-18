/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.content.Context;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * 커버 화면 퀵패널 편집 = 내부 화면 순정 버튼 편집기(QSCMainViewController -> QSTileCustomizerController)를
 * 커버 디스플레이 컨텍스트 + 커버 호스트(SubscreenQSHostAdapter)로 하나 더 만들어 커버에 띄움.
 * 드래그·초기화·저장(changeTilesByUser)·애니메이션은 순정 그대로.
 *
 * 순정 편집기는 "함께 보기 버튼 정확히 N개" 용이라 커버일 때만 바꿈:
 * - QSTopTileCustomizer: 위 칸 1 x N -> 4 x 4 (넘치면 페이지), "N개 선택" 문구 숨김
 * - SecQSPanelResourcePicker#getQsTileMinNum: 커버 컨텍스트면 큰 수 (추가 막힘 해제)
 * - 완료: 개수 검사 없이 저장 후 닫기
 */
final class CoverStockEditor {
    private static final String CUST = "com.android.systemui.qs.customize.";
    private static final String MAIN_CTRL = CUST + "viewcontroller.QSCMainViewController";
    private static final String TILE_CTRL = CUST + "viewcontroller.QSTileCustomizerController";
    private static final String MAIN_VIEW = CUST + "view.QSCMainView";
    private static final String TOP_CUSTOMIZER = CUST + "view.QSTopTileCustomizer";
    private static final String EDIT_RES = CUST + "SecQSSettingEditResources";
    private static final String PICKER = "com.android.systemui.qs.SecQSPanelResourcePicker";

    static final int NO_LIMIT = 999;

    private static volatile Object[] mainCtrlArgs, editResArgs;
    private static volatile WeakReference<Object> mainCtrl = new WeakReference<>(null);
    private static Constructor<?> mainCtrlCtor, editResCtor, mainViewCtor;

    /* 지금 커버에 떠 있는 편집기 */
    private static WeakReference<Object> ours = new WeakReference<>(null);
    private static WeakReference<FrameLayout> overlay = new WeakReference<>(null);
    private static WeakReference<View> ourPanel = new WeakReference<>(null);

    private CoverStockEditor() {}

    private static void log(String s) {
        CoverQs.log(s);
    }

    static boolean isCover(Context c) {
        if (c == null) return false;
        try {
            Display d = c.getDisplay();
            return d != null && d.getDisplayId() != Display.DEFAULT_DISPLAY;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isCover(Object view) {
        return view instanceof View && isCover(((View) view).getContext());
    }

    static void install(ClassLoader cl) {
        int n = 0;
        try {
            Class<?> mc = Refl.findClass(MAIN_CTRL, cl);
            Class<?> er = Refl.findClass(EDIT_RES, cl);
            mainViewCtor = Refl.findClass(MAIN_VIEW, cl).getDeclaredConstructor(Context.class, android.util.AttributeSet.class);
            mainViewCtor.setAccessible(true);
            for (Constructor<?> k : mc.getDeclaredConstructors()) {
                if (k.getParameterTypes().length < 3) continue;
                mainCtrlCtor = k;
                k.setAccessible(true);
                Hooks.hookMethod(k, new MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject == ours.get()) return;
                        mainCtrlArgs = param.args.clone();
                        mainCtrl = new WeakReference<>(param.thisObject);
                    }
                });
                n++;
            }
            for (Constructor<?> k : er.getDeclaredConstructors()) {
                if (k.getParameterTypes().length < 3) continue;
                editResCtor = k;
                k.setAccessible(true);
                Hooks.hookMethod(k, new MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!isCover((Context) param.args[0])) editResArgs = param.args.clone();
                    }
                });
                n++;
            }
            // 닫히면 커버 위 오버레이도 치움
            Hooks.hookAllMethods(mc, "close", new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject == ours.get()) removeOverlay();
                }
            });
            n++;
        } catch (Throwable t) {
            log("cover stock editor hooks failed: " + t);
        }
        n += hookLimits(cl);
        log("cover stock editor hooks: " + n);
    }

    private static int hookLimits(ClassLoader cl) {
        int n = 0;
        // 개수 제한: 커버 컨텍스트면 사실상 없음
        try {
            Class<?> picker = Refl.findClass(PICKER, cl);
            Hooks.findAndHookMethod(picker, "getQsTileMinNum", Context.class, new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (ours.get() != null && isCover((Context) param.args[0])) param.setResult(NO_LIMIT);
                }
            });
            n++;
        } catch (Throwable t) {
            log("cover min num hook failed: " + t);
        }
        // 위 칸 4 x 4, 문구 숨김
        try {
            Class<?> top = Refl.findClass(TOP_CUSTOMIZER, cl);
            for (Constructor<?> k : top.getDeclaredConstructors()) {
                Hooks.hookMethod(k, new MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!isCover(param.thisObject)) return;
                        try {
                            Object v = param.thisObject;
                            Refl.setIntField(v, "mActiveRows", 4);
                            Refl.setIntField(v, "mActiveColumns", 4);
                            Refl.setObjectField(v, "mActiveShowLabel", Boolean.TRUE);
                            View summary = ((View) v).findViewById(2114587254);
                            if (summary != null) summary.setVisibility(View.GONE);
                            log("cover customizer: active 4x4");
                        } catch (Throwable t) {
                            log("cover customizer layout: " + t);
                        }
                    }
                });
                n++;
            }
        } catch (Throwable t) {
            log("cover top customizer hook failed: " + t);
        }
        // 완료: 개수 검사 없이 저장 + 닫기 (완료 버튼 리스너를 바꿔 끼움)
        try {
            Class<?> tc = Refl.findClass(TILE_CTRL, cl);
            MethodHook done = new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object ctrl = param.thisObject;
                    if (ours.get() == null || !isCover(Refl.getObjectField(ctrl, "mView"))) return;
                    try {
                        View btn = (View) Refl.getObjectField(ctrl, "mDoneButton");
                        if (btn == null) return;
                        btn.setOnClickListener(v -> {
                            try {
                                Refl.setObjectField(ctrl, "doneCallback", Refl.getObjectField(ctrl, "mDoneCallBack"));
                            } catch (Throwable ignored) {
                            }
                            try {
                                Refl.callMethod(ctrl, "save");
                                log("cover customizer done: saved");
                            } catch (Throwable t) {
                                log("cover customizer save: " + t);
                            }
                            try {
                                Refl.callMethod(ctrl, "close");
                            } catch (Throwable t) {
                                log("cover customizer close: " + t);
                                removeOverlay();
                            }
                        });
                    } catch (Throwable t) {
                        log("cover done button: " + t);
                    }
                }
            };
            Hooks.hookAllMethods(tc, "onViewAttached", done);
            Hooks.hookAllMethods(tc, "onConfigurationChanged", done);
            n += 2;
        } catch (Throwable t) {
            log("cover done hook failed: " + t);
        }
        return n;
    }

    /* ---------- 열기 / 닫기 ---------- */
    static void open(View panel) {
        try {
            if (ours.get() != null) return;
            Object[] ca = mainCtrlArgs, ea = editResArgs;
            if (ca == null || ea == null || mainCtrlCtor == null || editResCtor == null) {
                log("cover stock editor: main editor not ready (ctrl=" + (ca != null) + " res=" + (ea != null) + ")");
                return;
            }
            Object ctrlOfPanel = CoverQs.controllerOf(panel);
            Object host = ctrlOfPanel == null ? null : Refl.getObjectField(ctrlOfPanel, "mSubScreenTileHost");
            if (host == null) {
                log("cover stock editor: no cover host");
                return;
            }
            Context ctx = panel.getContext();

            Object[] ra = ea.clone();
            ra[0] = ctx;
            ra[2] = host;
            Object res = editResCtor.newInstance(ra);

            View mainView = (View) mainViewCtor.newInstance(ctx, null);
            Object[] cargs = ca.clone();
            cargs[0] = mainView;
            cargs[1] = ctx;
            cargs[2] = res;
            Object ctrl = mainCtrlCtor.newInstance(cargs);
            Object main = mainCtrl.get();
            if (main != null) {
                try {
                    Refl.setObjectField(ctrl, "transitionAnimator", Refl.getObjectField(main, "transitionAnimator"));
                } catch (Throwable ignored) {
                }
            }
            ours = new WeakReference<>(ctrl);
            ourPanel = new WeakReference<>(panel);

            // 커버 창 전체를 덮는 자리
            ViewGroup root = null;
            for (android.view.ViewParent p = panel.getParent(); p instanceof ViewGroup; p = p.getParent()) {
                if (p instanceof FrameLayout) root = (ViewGroup) p;
            }
            if (root == null) {
                log("cover stock editor: no root");
                ours = new WeakReference<>(null);
                return;
            }
            FrameLayout box = new FrameLayout(ctx);
            box.setClickable(true);
            box.addView(mainView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            root.addView(box, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            overlay = new WeakReference<>(box);

            Refl.callMethod(ctrl, "init");
            mainView.post(() -> {
                try {
                    Refl.callMethod(ctrl, "show", (Object) null);
                    log("cover stock editor shown on display " + ctx.getDisplay().getDisplayId());
                } catch (Throwable t) {
                    log("cover stock editor show failed: " + t);
                    removeOverlay();
                }
            });
        } catch (Throwable t) {
            log("cover stock editor open failed: " + t);
            removeOverlay();
        }
    }

    static void close(View panel) {
        Object ctrl = ours.get();
        if (ctrl == null) return;
        if (panel != null && ourPanel.get() != panel) return;
        try {
            Refl.callMethod(ctrl, "close");
        } catch (Throwable t) {
            log("cover stock editor close: " + t);
        }
        removeOverlay();
    }

    private static void removeOverlay() {
        FrameLayout box = overlay.get();
        overlay = new WeakReference<>(null);
        ours = new WeakReference<>(null);
        if (box != null && box.getParent() instanceof ViewGroup) {
            box.post(() -> {
                if (box.getParent() instanceof ViewGroup) ((ViewGroup) box.getParent()).removeView(box);
            });
        }
    }
}
