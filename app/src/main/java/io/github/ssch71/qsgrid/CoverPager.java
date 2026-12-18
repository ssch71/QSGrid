/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.DisplayCutout;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 플립 커버 화면 퀵패널을 세로 스크롤 대신 좌우로 넘기는 페이지로.
 *
 * 근거 (One UI 9.0 SystemUI 디컴파일):
 * - 커버 퀵패널도 QuickSettingTilePanelKt.QuickSettingTilePanel 을 쓰고, LocalDisplayType == COVER 일 때
 *   coverPanelItems 를 4열 그리드로 그림. 칸이 넘치면 rememberScrollState() 로 만든 ScrollState 로 세로 스크롤.
 * - 그리드는 QuickSettingTilePanelScrollableGrid(…, SpannableGridState, ScrollState, …) 에 그려지고
 *   SpannableGridState.layoutInfo.cellHeight / isDragging() 이 있음.
 *
 * 방법: 커버 패널의 ScrollState 와 ComposeView 를 잡아 두고,
 * - 좌우 스와이프 -> 한 페이지(보이는 줄 수만큼) 스크롤 + 좌우 슬라이드 효과
 * - 세로 스크롤 후 손을 떼면 가장 가까운 페이지로 맞춤
 * - 편집 중 타일을 끌고 좌우 끝에 잠깐 머무르면 다음/이전 페이지
 * - 페이지 점은 디스플레이 컷아웃(플립5 커버 카메라 부분)을 피해 아래쪽에 그림
 * - 같은 줄 오른쪽에 편집/완료 버튼 (EditModeViewModelImpl#toggleEditMode)
 */
final class CoverPager {
    private static final String QS = "com.android.systemui.samsung.quicksetting.";
    private static final String SCENE_KT = QS + "ui.SecQuickSettingSceneKt";
    private static final String PANEL_KT = QS + "ui.panel.QuickSettingTilePanelKt";
    private static final String GRID_KT_85 = QS + "ui.panel.QuickSettingTileGridKt";
    private static final String COMPOSER = "androidx.compose.runtime.Composer";
    private static final String COMPOSITION_LOCAL = "androidx.compose.runtime.CompositionLocal";
    private static final String LOCALS_ANDROID = "androidx.compose.ui.platform.AndroidCompositionLocals_androidKt";
    private static final String COMPOSE_VIEW = "androidx.compose.ui.platform.AndroidComposeView";
    private static final String SCROLL_KT = "androidx.compose.foundation.ScrollKt";
    private static final String SCROLL_STATE = "androidx.compose.foundation.ScrollState";

    static volatile boolean enabled = true;
    static volatile boolean editButton = true;

    private static Method consume;
    private static Object localDisplayType, localView, localViewModel;
    private static Class<?> scrollStateCls;

    /* QuickSettingTilePanel(COVER) 안에서 처음 만들어지는 ScrollState 를 잡기 위한 표시 */
    private static final ThreadLocal<Boolean> capturing = new ThreadLocal<>();

    private static volatile WeakReference<View> viewRef = new WeakReference<>(null);
    /* 점·버튼을 그릴 뷰. AndroidComposeView 는 ViewGroup 오버레이를 안 그려서 바깥 ComposeView 에 그림 */
    private static volatile WeakReference<View> hostRef = new WeakReference<>(null);
    private static volatile WeakReference<Object> scrollRef = new WeakReference<>(null);
    private static volatile WeakReference<Object> gridRef = new WeakReference<>(null);
    private static volatile WeakReference<Object> vmRef = new WeakReference<>(null);

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile boolean panelErrLogged;

    private CoverPager() {}

    private static void log(String s) {
        Hooks.log(s);
        android.util.Log.i("QSGrid", s);
    }

    static void install(ClassLoader cl) {
        try {
            Class<?> composer = Refl.findClass(COMPOSER, cl);
            Class<?> local = Refl.findClass(COMPOSITION_LOCAL, cl);
            consume = composer.getMethod("consume", local);
            Class<?> scene = Refl.findClass(SCENE_KT, cl);
            localDisplayType = Refl.getStaticObjectField(scene, "LocalDisplayType");
            localViewModel = Refl.getStaticObjectField(scene, "LocalViewModel");
            localView = Refl.getStaticObjectField(Refl.findClass(LOCALS_ANDROID, cl), "LocalView");
            scrollStateCls = Refl.findClass(SCROLL_STATE, cl);
        } catch (Throwable t) {
            log("cover pager unavailable: " + t);
            return;
        }
        int n = 0;
        n += hookPanel(cl);
        n += hookRememberScroll(cl);
        n += hookGrid(cl, PANEL_KT, "QuickSettingTilePanelScrollableGrid");
        n += hookGrid(cl, GRID_KT_85, "QuickSettingTileGrid");
        n += hookTouch(cl);
        log("cover pager hooks: " + n);
    }

    /* ---------- 커버 패널 찾기 ---------- */
    private static int hookPanel(ClassLoader cl) {
        try {
            Class<?> kt = Refl.findClass(PANEL_KT, cl);
            int count = 0;
            for (Method m : kt.getDeclaredMethods()) {
                if (!m.getName().equals("QuickSettingTilePanel")) continue;
                final int ci = composerIndex(m.getParameterTypes());
                if (ci < 0) continue;
                Hooks.hookMethod(m, new MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!enabled) return;
                        try {
                            Object c = param.args[ci];
                            Object dt = consume.invoke(c, localDisplayType);
                            if (dt == null || !"COVER".equals(dt.toString())) return;
                            Object v = consume.invoke(c, localView);
                            if (v instanceof View && v != viewRef.get()) attach((View) v);
                            vmRef = new WeakReference<>(consume.invoke(c, localViewModel));
                            capturing.set(Boolean.TRUE);
                            param.setObjectExtra("cover", Boolean.TRUE);
                        } catch (Throwable t) {
                            if (!panelErrLogged) {
                                panelErrLogged = true;
                                log("cover panel hook error: " + t);
                            }
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.getObjectExtra("cover") != null) capturing.remove();
                    }
                });
                count++;
            }
            return count;
        } catch (Throwable t) {
            log("cover panel hook failed: " + t);
            return 0;
        }
    }

    private static int composerIndex(Class<?>[] pt) {
        for (int i = 0; i < pt.length; i++) {
            if (pt[i].getName().equals(COMPOSER)) return i;
        }
        return -1;
    }

    private static int hookRememberScroll(ClassLoader cl) {
        try {
            int count = Hooks.hookAllMethods(Refl.findClass(SCROLL_KT, cl), "rememberScrollState", new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (capturing.get() == null) return;
                    capturing.remove(); // 패널 안에서 처음 만든 것만
                    Object s = param.getResult();
                    if (s != null && scrollStateCls.isInstance(s) && s != scrollRef.get()) {
                        scrollRef = new WeakReference<>(s);
                        if (Hook.debug) log("cover scroll state captured");
                    }
                }
            }).size();
            return count;
        } catch (Throwable t) {
            log("cover scroll hook failed: " + t);
            return 0;
        }
    }

    private static int hookGrid(ClassLoader cl, String clsName, String prefix) {
        Class<?> kt = Refl.findClassIfExists(clsName, cl);
        if (kt == null) return 0;
        int count = 0;
        for (Method m : kt.getDeclaredMethods()) {
            if (!m.getName().startsWith(prefix) || m.getName().contains("$")) continue;
            Class<?>[] pt = m.getParameterTypes();
            int si = -1;
            for (int i = 0; i < pt.length; i++) if (pt[i] == scrollStateCls) { si = i; break; }
            if (si < 1 || !pt[si - 1].getName().endsWith("SpannableGridState")) continue;
            final int scrollIdx = si;
            try {
                Hooks.hookMethod(m, new MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        Object s = param.args[scrollIdx];
                        if (s != null && s == scrollRef.get() && param.args[scrollIdx - 1] != gridRef.get()) {
                            gridRef = new WeakReference<>(param.args[scrollIdx - 1]);
                        }
                    }
                });
                count++;
            } catch (Throwable t) {
                log("cover grid hook failed: " + t);
            }
        }
        return count;
    }

    private static int hookTouch(ClassLoader cl) {
        try {
            Class<?> cv = Refl.findClass(COMPOSE_VIEW, cl);
            Hooks.findAndHookMethod(cv, "dispatchTouchEvent", MotionEvent.class, new MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    View v = viewRef.get();
                    if (v == null || param.thisObject != v || !enabled) return;
                    MotionEvent cancel = Gesture.onTouch(v, (MotionEvent) param.args[0]);
                    if (cancel == Gesture.CONSUME) {
                        param.setResult(Boolean.TRUE);
                    } else if (cancel != null) {
                        param.args[0] = cancel;
                        param.setObjectExtra("cancel", cancel);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object c = param.getObjectExtra("cancel");
                    if (c != null) ((MotionEvent) c).recycle();
                }
            });
            return 1;
        } catch (Throwable t) {
            log("cover touch hook failed: " + t);
            return 0;
        }
    }

    /* ---------- 페이지 계산 ---------- */
    static final class Pages {
        int count = 1, current, pageH, max, value;

        int offset(int p) {
            return Math.max(0, Math.min(max, p * pageH));
        }
    }

    static Pages pages() {
        Object s = scrollRef.get();
        if (s == null) return null;
        try {
            Pages p = new Pages();
            int viewport = (int) Refl.callMethod(Refl.getObjectField(s, "viewportSize$delegate"), "getIntValue");
            p.max = (int) Refl.callMethod(s, "getMaxValue");
            p.value = (int) Refl.callMethod(s, "getValue");
            if (viewport <= 0 || p.max <= 0 || p.max == Integer.MAX_VALUE) return p;
            float cell = 0f;
            Object g = gridRef.get();
            if (g != null) {
                Object info = Refl.callMethod(g, "getLayoutInfo");
                cell = (float) Refl.getObjectField(info, "cellHeight");
            }
            int pageH = viewport;
            if (cell > 1f) {
                int rows = Math.max(1, (int) Math.floor(viewport / cell + 0.02f));
                int h = Math.round(rows * cell);
                if (h > 0 && h <= viewport) pageH = h;
            }
            p.pageH = pageH;
            p.count = 1 + (int) Math.ceil(p.max / (double) pageH);
            p.current = p.value >= p.max ? p.count - 1 : Math.round(p.value / (float) pageH);
            p.current = Math.max(0, Math.min(p.count - 1, p.current));
            return p;
        } catch (Throwable t) {
            if (Hook.debug) log("cover pages: " + t);
            return null;
        }
    }

    private static boolean isDragging() {
        Object g = gridRef.get();
        if (g == null) return false;
        try {
            return (boolean) Refl.callMethod(g, "isDragging");
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isEditing() {
        Object vm = vmRef.get();
        if (vm == null) return false;
        try {
            Object edit = Refl.getObjectField(Refl.getObjectField(vm, "$$delegate_0"), "editMode");
            return Boolean.TRUE.equals(Refl.callMethod(edit, "getValue"));
        } catch (Throwable t) {
            return false;
        }
    }

    private static void toggleEdit() {
        Object vm = vmRef.get();
        if (vm == null) return;
        try {
            Refl.callMethod(Refl.getObjectField(vm, "$$delegate_0"), "toggleEditMode");
        } catch (Throwable t) {
            log("cover edit toggle failed: " + t);
        }
        invalidateDots();
    }

    private static ValueAnimator scrollAnim;

    /** ScrollState 를 target 까지 부드럽게 (dispatchRawDelta 로, 메인 스레드) */
    static void scrollTo(int target, long duration, Runnable end) {
        final Object s = scrollRef.get();
        if (s == null) return;
        if (scrollAnim != null) scrollAnim.cancel();
        int from = (int) Refl.callMethod(s, "getValue");
        if (from == target) {
            if (end != null) end.run();
            return;
        }
        if (duration <= 0) {
            Refl.callMethod(s, "dispatchRawDelta", (float) (target - from));
            if (end != null) end.run();
            return;
        }
        ValueAnimator a = ValueAnimator.ofInt(from, target);
        a.setDuration(duration);
        a.setInterpolator(new DecelerateInterpolator(1.6f));
        a.addUpdateListener(an -> {
            int cur = (int) Refl.callMethod(s, "getValue");
            int want = (int) an.getAnimatedValue();
            if (want != cur) Refl.callMethod(s, "dispatchRawDelta", (float) (want - cur));
            invalidateDots();
        });
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                invalidateDots();
                if (end != null) end.run();
            }
        });
        scrollAnim = a;
        a.start();
    }

    /* ---------- 터치 ---------- */
    static final class Gesture {
        static final MotionEvent CONSUME = MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, 0, 0, 0);

        private static final int NONE = 0, PAGE = 1, PASS = 2, BUTTON = 3;
        private static int mode = NONE;
        private static float downX, downY;
        private static long downT;
        private static VelocityTracker vt;
        private static Runnable edgeFlip;
        private static int edgeSide;

        static MotionEvent onTouch(View v, MotionEvent ev) {
            float dp = v.getResources().getDisplayMetrics().density;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    if (dots.hitButton(ev.getX(), ev.getY())) {
                        mode = BUTTON;
                        dots.setPressed(true);
                        return CONSUME;
                    }
                    mode = NONE;
                    downX = ev.getX();
                    downY = ev.getY();
                    downT = SystemClock.uptimeMillis();
                    main.removeCallbacks(snapCheck);
                    if (vt != null) vt.recycle();
                    vt = VelocityTracker.obtain();
                    vt.addMovement(ev);
                    return null;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (mode == BUTTON) {
                        dots.setPressed(dots.hitButton(ev.getX(), ev.getY()));
                        return CONSUME;
                    }
                    if (vt != null) vt.addMovement(ev);
                    float dx = ev.getX() - downX, dy = ev.getY() - downY;
                    if (mode == NONE) {
                        int slop = ViewConfiguration.get(v.getContext()).getScaledTouchSlop();
                        if (Math.hypot(dx, dy) < slop) return null;
                        Pages p = pages();
                        long dt = SystemClock.uptimeMillis() - downT;
                        boolean horizontal = Math.abs(dx) > Math.abs(dy) * 1.2f;
                        // 편집 중에는 타일 끌기와 헷갈리지 않게 빠른 플링만 페이지로
                        boolean quick = !isEditing() || dt < 180;
                        int dir = dx < 0 ? 1 : -1;
                        boolean inRange = p != null && p.current + dir >= 0 && p.current + dir < p.count;
                        // 첫/마지막 페이지에서 바깥으로 밀면 순정(알림 화면 전환)에 맡김
                        if (p != null && p.count > 1 && horizontal && quick && inRange && !isDragging()) {
                            mode = PAGE;
                            MotionEvent c = MotionEvent.obtain(ev);
                            c.setAction(MotionEvent.ACTION_CANCEL);
                            return c;
                        }
                        mode = PASS;
                    }
                    if (mode == PAGE) {
                        Pages p = pages();
                        boolean edge = p == null || (dx > 0 && p.current == 0) || (dx < 0 && p.current == p.count - 1);
                        v.setTranslationX(dx * (edge ? 0.12f : 0.35f));
                        return CONSUME;
                    }
                    if (isDragging()) edgeHold(v, ev.getX(), dp);
                    return null;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (mode == BUTTON) {
                        boolean click = ev.getActionMasked() == MotionEvent.ACTION_UP
                                && dots.hitButton(ev.getX(), ev.getY());
                        dots.setPressed(false);
                        mode = NONE;
                        if (click) {
                            v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                            main.post(CoverPager::toggleEdit);
                        }
                        return CONSUME;
                    }
                    cancelEdge();
                    if (mode == PAGE) {
                        float dx = ev.getX() - downX;
                        float vx = 0;
                        if (vt != null) {
                            vt.addMovement(ev);
                            vt.computeCurrentVelocity(1000);
                            vx = vt.getXVelocity();
                        }
                        Pages p = pages();
                        boolean commit = ev.getActionMasked() == MotionEvent.ACTION_UP
                                && (Math.abs(dx) > v.getWidth() * 0.18f || Math.abs(vx) > 700 * dp);
                        int dir = (vx != 0 && Math.abs(vx) > 700 * dp) ? (vx < 0 ? 1 : -1) : (dx < 0 ? 1 : -1);
                        int target = p == null ? 0 : Math.max(0, Math.min(p.count - 1, p.current + dir));
                        if (commit && p != null && target != p.current) {
                            slide(v, dir, p.offset(target));
                        } else {
                            v.animate().translationX(0).setDuration(160).start();
                        }
                        mode = NONE;
                        return CONSUME;
                    }
                    if (mode == PASS && !isDragging()) main.postDelayed(snapCheck, 120);
                    mode = NONE;
                    return null;
                }
                default:
                    return mode == PAGE || mode == BUTTON ? CONSUME : null;
            }
        }

        /** 한 페이지 넘김: 밀려나가며 흐려지고 -> 스크롤 -> 반대편에서 들어옴 */
        private static void slide(View v, int dir, int target) {
            float w = v.getWidth() * 0.22f;
            v.animate().translationX(-dir * w).alpha(0.35f).setDuration(110)
                    .setInterpolator(new DecelerateInterpolator())
                    .withEndAction(() -> scrollTo(target, 0, () -> {
                        v.setTranslationX(dir * w);
                        v.animate().translationX(0).alpha(1f).setDuration(180)
                                .setInterpolator(new DecelerateInterpolator(1.5f)).start();
                        invalidateDots();
                    })).start();
        }

        /** 세로로 굴린 뒤 멈추면 가장 가까운 페이지에 맞춤 */
        private static final Runnable snapCheck = new Runnable() {
            @Override
            public void run() {
                Object s = scrollRef.get();
                if (s == null) return;
                try {
                    if ((boolean) Refl.callMethod(s, "isScrollInProgress") || isDragging()) {
                        main.postDelayed(this, 50);
                        return;
                    }
                } catch (Throwable t) {
                    return;
                }
                Pages p = pages();
                if (p == null || p.count <= 1) return;
                scrollTo(p.offset(p.current), 200, null);
            }
        };

        /** 편집 중 타일을 좌우 끝에 600ms 대고 있으면 페이지 넘김 */
        private static void edgeHold(View v, float x, float dp) {
            float edge = 28 * dp;
            int side = x < edge ? -1 : x > v.getWidth() - edge ? 1 : 0;
            if (side == edgeSide) return;
            cancelEdge();
            edgeSide = side;
            if (side == 0) return;
            edgeFlip = () -> {
                Pages p = pages();
                if (p == null || !isDragging()) return;
                int target = Math.max(0, Math.min(p.count - 1, p.current + side));
                if (target == p.current) return;
                scrollTo(p.offset(target), 260, () -> {
                    edgeSide = 0; // 계속 대고 있으면 다음 이동 때 다시 잡힘
                });
            };
            main.postDelayed(edgeFlip, 600);
        }

        private static void cancelEdge() {
            if (edgeFlip != null) main.removeCallbacks(edgeFlip);
            edgeFlip = null;
            edgeSide = 0;
        }
    }

    /* ---------- 페이지 점 ---------- */
    private static final Dots dots = new Dots();

    private static void attach(View v) {
        View oldHost = hostRef.get();
        if (oldHost != null) {
            try {
                oldHost.getOverlay().remove(dots);
                oldHost.getViewTreeObserver().removeOnPreDrawListener(dots);
            } catch (Throwable ignored) {
            }
        }
        viewRef = new WeakReference<>(v);
        v.post(() -> {
            try {
                View host = v.getParent() instanceof android.view.ViewGroup ? (View) v.getParent() : v;
                hostRef = new WeakReference<>(host);
                dots.setBounds(0, 0, host.getWidth(), host.getHeight());
                host.getOverlay().add(dots);
                host.getViewTreeObserver().addOnPreDrawListener(dots);
                host.addOnLayoutChangeListener((vv, l, t, r, b, ol, ot, or, ob) ->
                        dots.setBounds(0, 0, r - l, b - t));
                host.invalidate();
                log("cover panel attached: view=" + v.getClass().getSimpleName()
                        + " host=" + host.getClass().getSimpleName() + " " + host.getWidth() + "x" + host.getHeight());
            } catch (Throwable t) {
                log("cover dots attach failed: " + t);
            }
        });
    }

    static void invalidateDots() {
        if (Looper.myLooper() == Looper.getMainLooper()) dots.invalidateSelf();
        else main.post(dots::invalidateSelf);
    }

    static final class Dots extends Drawable implements ViewTreeObserver.OnPreDrawListener {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF btn = new android.graphics.RectF();
        private volatile boolean btnVisible, pressed;
        private int lastCount = -1, lastCur = -1;
        private boolean loggedDraw;
        private boolean lastEdit;

        boolean hitButton(float x, float y) {
            if (!btnVisible) return false;
            View v = viewRef.get();
            if (v != null && v != hostRef.get()) {
                x += v.getLeft();
                y += v.getTop();
            }
            float slop = v == null ? 0 : 6 * v.getResources().getDisplayMetrics().density;
            return x >= btn.left - slop && x <= btn.right + slop && y >= btn.top - slop && y <= btn.bottom + slop;
        }

        void setPressed(boolean p) {
            if (pressed != p) {
                pressed = p;
                invalidateSelf();
            }
        }

        @Override
        public boolean onPreDraw() {
            Pages p = enabled ? pages() : null;
            int c = p == null ? 0 : p.count, cur = p == null ? 0 : p.current;
            boolean edit = isEditing();
            if (c != lastCount || cur != lastCur || edit != lastEdit) {
                lastCount = c;
                lastCur = cur;
                lastEdit = edit;
                invalidateSelf();
            }
            return true;
        }

        @Override
        public void draw(Canvas canvas) {
            View v = hostRef.get();
            btnVisible = false;
            if (v == null) return;
            Pages p = enabled ? pages() : null;
            int count = p == null ? 0 : p.count;
            boolean showBtn = editButton && vmRef.get() != null;
            if (!loggedDraw) {
                loggedDraw = true;
                log("cover overlay draw: pages=" + count + " button=" + showBtn);
            }
            if (count <= 1 && !showBtn) return;

            float dp = v.getResources().getDisplayMetrics().density;
            float r = 3.5f * dp, gap = 8 * dp;
            float dotsW = count > 1 ? count * 2 * r + (count - 1) * gap : 0;
            float cy = v.getHeight() - 18 * dp;
            float bh = 28 * dp;

            String label = label(isEditing());
            text.setColor(0xFFFFFFFF);
            text.setTextSize(13 * v.getResources().getDisplayMetrics().scaledDensity);
            text.setTypeface(android.graphics.Typeface.create("sec", android.graphics.Typeface.BOLD));
            float bw = showBtn ? text.measureText(label) + 28 * dp : 0;

            // 컷아웃을 피한 가로 구간: 버튼은 오른쪽 끝, 점은 남은 곳 가운데
            float[] span = freeSpan(v, cy, bh / 2f, dotsW + bw + 16 * dp, dp);
            if (showBtn) {
                btn.set(span[1] - bw, cy - bh / 2f, span[1], cy + bh / 2f);
                paint.setColor(pressed ? 0x66FFFFFF : 0x33FFFFFF);
                canvas.drawRoundRect(btn, bh / 2f, bh / 2f, paint);
                Paint.FontMetrics fm = text.getFontMetrics();
                canvas.drawText(label, btn.centerX() - text.measureText(label) / 2f,
                        cy - (fm.ascent + fm.descent) / 2f, text);
                btnVisible = true;
            }
            if (count > 1) {
                float right = showBtn ? btn.left - 8 * dp : span[1];
                float center = v.getWidth() / 2f;
                // 화면 가운데에 둘 수 있으면 가운데, 아니면 남은 구간 가운데
                float cx = (center - dotsW / 2f >= span[0] && center + dotsW / 2f <= right)
                        ? center : (span[0] + right) / 2f;
                float x = cx - dotsW / 2f + r;
                for (int i = 0; i < count; i++) {
                    paint.setColor(i == p.current ? 0xF0FFFFFF : 0x66FFFFFF);
                    canvas.drawCircle(x, cy, r, paint);
                    x += 2 * r + gap;
                }
            }
        }

        private static String label(boolean editing) {
            java.util.Locale l = java.util.Locale.getDefault();
            String lang = l.getLanguage();
            if ("ko".equals(lang)) return editing ? "완료" : "편집";
            if ("ja".equals(lang)) return editing ? "完了" : "編集";
            if ("zh".equals(lang)) {
                boolean hant = "Hant".equals(l.getScript()) || "TW".equals(l.getCountry())
                        || "HK".equals(l.getCountry()) || "MO".equals(l.getCountry());
                return editing ? "完成" : (hant ? "編輯" : "编辑");
            }
            return editing ? "Done" : "Edit";
        }

        /**
         * 높이 cy±halfH 줄에서 컷아웃(플립5 커버 카메라)과 겹치는 부분을 뺀 가로 구간 중
         * need 이상 넓은 구간. 화면 오른쪽 끝을 품는 구간을 먼저, 없으면 가장 넓은 구간.
         */
        private static float[] freeSpan(View v, float cy, float halfH, float need, float dp) {
            float margin = 24 * dp, pad = 8 * dp;
            float lo = margin, hi = v.getWidth() - margin;
            List<float[]> blocks = new ArrayList<>();
            try {
                WindowInsets wi = v.getRootWindowInsets();
                DisplayCutout dc = wi == null ? null : wi.getDisplayCutout();
                if (dc != null) {
                    int[] loc = new int[2];
                    v.getLocationInWindow(loc);
                    for (Rect b : dc.getBoundingRects()) {
                        float top = b.top - loc[1] - pad, bottom = b.bottom - loc[1] + pad;
                        if (bottom < cy - halfH || top > cy + halfH) continue;
                        blocks.add(new float[]{b.left - loc[0] - pad, b.right - loc[0] + pad});
                    }
                }
            } catch (Throwable ignored) {
            }
            if (blocks.isEmpty()) return new float[]{lo, hi};
            blocks.sort((a, b) -> Float.compare(a[0], b[0]));
            List<float[]> free = new ArrayList<>();
            float start = lo;
            for (float[] b : blocks) {
                if (b[0] > start) free.add(new float[]{start, Math.min(b[0], hi)});
                start = Math.max(start, b[1]);
            }
            if (start < hi) free.add(new float[]{start, hi});
            float[] best = null;
            for (float[] f : free) {
                if (f[1] - f[0] < need) continue;
                if (f[1] >= hi) return f;
                if (best == null || f[1] - f[0] > best[1] - best[0]) best = f;
            }
            return best != null ? best : new float[]{lo, hi};
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
