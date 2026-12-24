/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * 접힌 묶음 알림 카드가 다른 카드보다 밝게 보이는 것을 고침. ("알림 배경 통일" 스위치에 포함)
 *
 * 근거 (One UI 9.0 SystemUI 디컴파일):
 * - 접힌 묶음은 첫 자식이 앞 카드, 둘째 자식이 뒤 카드(알파 0.5, 가로 0.92). 뒤 카드는
 *   NotificationChildrenContainer.updateState 에서 clipTopAmount = 높이 - mOverLappedSize 로
 *   아래로 나온 띠만 남김.
 * - 그런데 블러를 쓰면 initBackground 가 배경색을 0(투명)으로 두고, 밝기는 뷰 배경인 BackgroundBlurDrawable 의
 *   색 보정에서 나옴. clipTopAmount 는 onDraw 의 배경색만 자르고 블러에는 setBlurGradient 만 걸려서,
 *   앞 카드 밑에도 뒤 카드 블러가 깔리고 앞 카드가 그만큼 밝아짐.
 *
 * 그래서 접혀 있는 동안 뒤 카드의 블러는 알파 0 으로 숨기고, 나온 띠만 onDraw 에서 반투명 색으로 그린다.
 * 펼치는 중/펼친 상태, 잠금화면, 헤드업은 순정 그대로.
 */
final class GroupBlurHook {
    private static final String PKG = "com.android.systemui.statusbar.notification.";
    private static final String BLUR = "com.android.internal.graphics.drawable.BackgroundBlurDrawable";
    /* 라이트 모드 띠 색. 뷰 알파 0.5 가 곱해져 순정 띠 밝기와 비슷해짐 (스크린샷 실측) */
    private static final int LIGHT_STRIP = Color.argb(148, 255, 255, 255);

    private static Class<?> rowClass, blurClass;
    private static Field clipTop, clipBottom, parentField, swiping, onKeyguard, blurAlpha, background,
            children, radii, bgWidth;
    private static Method groupExpanded, groupChanging, pinned, actualHeight;

    /* 블러를 숨겨 둔 뒤 카드 (UI 스레드에서만 씀) */
    private static final Set<Object> hidden = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Path path = new Path();
    private static boolean logged;

    private GroupBlurHook() {}

    static void install(ClassLoader cl) {
        try {
            Class<?> act = Refl.findClass(PKG + "row.ActivatableNotificationView", cl);
            Class<?> bg = Refl.findClass(PKG + "row.NotificationBackgroundView", cl);
            Class<?> ncc = Refl.findClass(PKG + "stack.NotificationChildrenContainer", cl);
            rowClass = Refl.findClass(PKG + "row.ExpandableNotificationRow", cl);
            blurClass = Refl.findClass(BLUR, cl);

            // 하나라도 없으면 예외 -> 훅을 하나도 걸지 않음
            clipTop = Refl.field(rowClass, "mClipTopAmount");
            clipBottom = Refl.field(rowClass, "mClipBottomAmount");
            parentField = Refl.field(rowClass, "mNotificationParent");
            swiping = Refl.field(rowClass, "mIsUserSwipingToExpandRow");
            onKeyguard = Refl.field(rowClass, "mOnKeyguard");
            blurAlpha = Refl.field(rowClass, "mBlurAlpha");
            background = Refl.field(rowClass, "mBackgroundNormal");
            children = Refl.field(ncc, "mAttachedChildren");
            radii = Refl.field(bg, "mCornerRadii");
            bgWidth = Refl.field(bg, "mBgWidth");
            groupExpanded = method(rowClass, "isGroupExpanded");
            groupChanging = method(rowClass, "isGroupExpansionChanging");
            pinned = method(rowClass, "isPinned");
            actualHeight = method(bg, "getActualHeight");
            Method clipping = method(ncc, "updateChildrenClipping");
            Method initBlur = method(act, "initBlurBackground");
            Method gradient = method(act, "setBlurGradient", float.class, float.class, int.class);
            Method drawableAlpha = method(act, "updateBlurDrawableAlpha", float.class);
            Method draw = method(bg, "onDraw", Canvas.class);

            // 순정이 블러 알파를 다시 켜는 곳마다 숨김을 유지
            MethodHook keep = new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (isBackCard(param.thisObject)) hide(param.thisObject);
                }
            };
            Hooks.hookMethod(initBlur, keep);
            Hooks.hookMethod(gradient, keep);
            Hooks.hookMethod(drawableAlpha, keep);

            Hooks.hookMethod(clipping, new MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    // 펼치기 시작하면 먼저 되돌리고, 그라데이션 등은 순정이 이어서 정함
                    if (hidden.isEmpty()) return;
                    for (Object row : (List<?>) children.get(param.thisObject)) {
                        if (hidden.contains(row) && !isBackCard(row)) show(row);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    for (Object row : (List<?>) children.get(param.thisObject)) {
                        if (isBackCard(row)) hide(row);
                    }
                }
            });

            Hooks.hookMethod(draw, new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    View v = (View) param.thisObject;
                    Object row = v.getParent();
                    if (isBackCard(row) && blurClass.isInstance(v.getBackground())) {
                        drawStrip((Canvas) param.args[0], v, row);
                    }
                }
            });
            Hooks.log("group card blur hooks: 5");
        } catch (Throwable t) {
            Hooks.log("group card blur hooks failed: " + t);
        }
    }

    private static Method method(Class<?> c, String name, Class<?>... types) throws NoSuchMethodException {
        Method m = c.getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m;
    }

    /** 알림창에서 접혀 있는 묶음의, 앞 카드 뒤로 겹친 카드인지. */
    private static boolean isBackCard(Object row) throws ReflectiveOperationException {
        if (!NotiBlurHook.unify || !rowClass.isInstance(row) || clipTop.getInt(row) <= 0) return false;
        Object p = parentField.get(row);
        return p != null
                && !onKeyguard.getBoolean(p)
                && !swiping.getBoolean(p)
                && !(boolean) groupChanging.invoke(p)
                && !(boolean) groupExpanded.invoke(p)
                && !(boolean) pinned.invoke(p);
    }

    private static Drawable blurOf(Object row) throws IllegalAccessException {
        View bg = (View) background.get(row);
        Drawable d = bg == null ? null : bg.getBackground();
        return blurClass.isInstance(d) ? d : null;
    }

    private static void hide(Object row) throws IllegalAccessException {
        Drawable d = blurOf(row);
        if (d == null) return;
        d.setAlpha(0);
        if (hidden.add(row)) ((View) background.get(row)).invalidate(); // 띠를 그리게
        if (!logged) {
            logged = true;
            Hooks.log("group back card blur hidden");
        }
    }

    private static void show(Object row) throws IllegalAccessException {
        hidden.remove(row);
        Drawable d = blurOf(row);
        if (d != null) d.setAlpha((int) (blurAlpha.getFloat(row) * 255f));
        ((View) background.get(row)).invalidate(); // 띠를 지우게
    }

    private static void drawStrip(Canvas canvas, View v, Object row) throws ReflectiveOperationException {
        int h = (int) actualHeight.invoke(v);
        int top = clipTop.getInt(row);
        int bottom = h - Math.max(clipBottom.getInt(row), 0);
        if (top >= bottom) return;
        int w = v.getWidth();
        int bw = bgWidth.getInt(v);
        int inset = bw > 0 && bw < w ? (w - bw) / 2 : 0;
        paint.setColor(stripColor(v));
        path.rewind();
        path.addRoundRect(inset, 0, w - inset, h, (float[]) radii.get(v), Path.Direction.CW);
        canvas.save();
        canvas.clipRect(0, top, w, bottom);
        canvas.drawPath(path, paint);
        canvas.restore();
    }

    /** 다크 모드는 블러를 끈 카드에 쓰는 순정 알림 배경색(투명도 포함)을 그대로 씀. */
    private static int stripColor(View v) {
        int night = v.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        if (night != android.content.res.Configuration.UI_MODE_NIGHT_YES) return LIGHT_STRIP;
        try {
            ClassLoader cl = rowClass.getClassLoader();
            Object dep = Refl.getStaticObjectField(Refl.findClass("com.android.systemui.Dependency", cl), "sDependency");
            Object picker = Refl.callMethod(dep, "getDependencyInner",
                    Refl.findClass("noticolorpicker.NotificationColorPicker", cl));
            return (int) Refl.callMethod(picker, "getNotificationDefaultBgColor");
        } catch (Throwable t) {
            return Color.argb(56, 255, 255, 255);
        }
    }
}
