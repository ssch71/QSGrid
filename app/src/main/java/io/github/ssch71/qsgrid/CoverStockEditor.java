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

    /* 커버용 오브젝트 (내부 화면 편집기의 '추가할 수 있는 버튼'에 같이 보여줌) */
    private static final String COVER_OBJECTS = "sub_media_panel,sub_brightness";
    private static volatile boolean opening;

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
            // 커버 편집기 닫기: 순정 close() 는 메인 퀵패널 transitionAnimator 를 써서 커버에선 NPE.
            // 같은 정리를 직접 하고 순정은 건너뜀.
            Hooks.hookAllMethods(mc, "close", new MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.thisObject != ours.get()) return;
                    closeOurs(param.thisObject);
                    param.setResult(null);
                }
            });
            n++;
        } catch (Throwable t) {
            log("cover stock editor hooks failed: " + t);
        }
        n += hookLimits(cl);
        n += hookStockList();
        log("cover stock editor hooks: " + n);
    }

    /** 편집기를 여는 동안 sec_quick_settings_tiles_stock 에 미디어·밝기를 붙임 (그래야 순정 편집기가 타일로 만들어 목록에 넣음) */
    private static int hookStockList() {
        try {
            Hooks.findAndHookMethod(android.content.res.Resources.class, "getString", int.class, new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!opening) return;
                    try {
                        android.content.res.Resources r = (android.content.res.Resources) param.thisObject;
                        int id = (int) param.args[0];
                        if (!"sec_quick_settings_tiles_stock".equals(r.getResourceEntryName(id))) return;
                        Object v = param.getResult();
                        if (v instanceof String && !((String) v).contains("sub_media_panel")) {
                            param.setResult(v + "," + COVER_OBJECTS);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            log("cover stock list hook failed: " + t);
            return 0;
        }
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
            // 순정은 화면 방향 고정용 더미 창(타입 2140)을 띄우는데, 커버 패널 창 컨텍스트(2017)로는
            // 못 띄워서 터짐. 커버엔 방향 고정이 필요 없으니 이미 있는 것처럼 두고 창 관리자는 비움.
            try {
                Object helper = Refl.getObjectField(ctrl, "customizerWindowHelper");
                Refl.setObjectField(helper, "windowRootView", new View(ctx));
                Refl.setObjectField(helper, "mWindowManager", null);
            } catch (Throwable t) {
                log("cover stock editor window helper: " + t);
                return;
            }
            ours = new WeakReference<>(ctrl);
            ourPanel = new WeakReference<>(panel);

            // 커버 창 전체를 덮는 자리
            // 창 맨 바깥에 붙여야 알림 화면 전환(좌우) 컨테이너에 같이 끌려가지 않음
            ViewGroup root = panel.getRootView() instanceof ViewGroup ? (ViewGroup) panel.getRootView() : null;
            if (root == null) {
                for (android.view.ViewParent p = panel.getParent(); p instanceof ViewGroup; p = p.getParent()) {
                    if (p instanceof FrameLayout) root = (ViewGroup) p;
                }
            }
            if (root == null) {
                log("cover stock editor: no root");
                ours = new WeakReference<>(null);
                return;
            }
            FrameLayout box = new FrameLayout(ctx) {
                @Override
                public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
                    // 편집 중엔 위쪽(패널 닫기·알림 전환)이 터치를 가로채지 못하게
                    if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN && getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    super.dispatchTouchEvent(ev);
                    return true;
                }
            };
            box.setClickable(true);
            box.setBackgroundColor(0xF2121212); // 뒤 퀵패널이 비치지 않게
            box.addView(mainView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            root.addView(box, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            overlay = new WeakReference<>(box);

            Refl.callMethod(ctrl, "init");
            mainView.post(() -> {
                opening = true;
                try {
                    Refl.callMethod(ctrl, "show", (Object) null);
                    log("cover stock editor shown on display " + ctx.getDisplay().getDisplayId());
                } catch (Throwable t) {
                    log("cover stock editor show failed: " + t);
                    try {
                        Refl.callMethod(ctrl, "close");
                    } catch (Throwable ignored) {
                    }
                    removeOverlay();
                } finally {
                    opening = false;
                }
            });
        } catch (Throwable t) {
            log("cover stock editor open failed: " + t);
            removeOverlay();
        }
    }

    private static void closeOurs(Object ctrl) {
        try {
            if (!Refl.getBooleanField(ctrl, "isShown")) {
                removeOverlay();
                return;
            }
            Refl.setBooleanField(ctrl, "isShown", false);
            Object res = Refl.getObjectField(ctrl, "editResources");
            Refl.setBooleanField(res, "isCurrentTopEdit", false);
            Refl.setObjectField(res, "tileTopAdapter", null);
            try {
                Object repo = Refl.callMethod(ctrl, "getViewControllerRepo");
                Object[] vcs = (Object[]) Refl.getObjectField(repo, "viewControllers");
                java.util.Arrays.fill(vcs, null);
            } catch (Throwable ignored) {
            }
            ((ViewGroup) Refl.getObjectField(ctrl, "primeContainer")).removeAllViews();
            ((ViewGroup) Refl.getObjectField(ctrl, "subContainer")).removeAllViews();
            ((View) Refl.getObjectField(ctrl, "mView")).setVisibility(View.GONE);
            // 편집 중 표시 해제 (show 애니메이션 시작 때 켜짐)
            try {
                ClassLoader cl = ctrl.getClass().getClassLoader();
                Class<?> dep = Class.forName("com.android.systemui.Dependency", false, cl);
                Object d = Refl.getStaticObjectField(dep, "sDependency");
                Class<?> amb = Class.forName("com.android.systemui.statusbar.notification.stack.AmbientState", false, cl);
                Object a = Refl.callMethod(d, "getDependencyInner", amb);
                if (a != null) Refl.setBooleanField(a, "mQsEditMode", false);
            } catch (Throwable t) {
                log("cover editor ambient: " + t);
            }
            log("cover stock editor closed");
        } catch (Throwable t) {
            log("cover stock editor close: " + t);
        }
        removeOverlay();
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
