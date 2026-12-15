/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.util.Log;

import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/** libxposed 로 훅을 거는 곳. Hook 이 로드될 때 module 을 넣어 준다. */
final class Hooks {
    private static final String TAG = "QSGrid";
    static volatile XposedModule module;

    private Hooks() {}

    static XposedInterface.HookHandle hookMethod(Executable m, MethodHook h) {
        return module.hook(m)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> MethodHook.run(h, chain));
    }

    /** 이 클래스에 선언된 같은 이름의 메서드를 모두 훅 (추상 메서드 제외). */
    static List<XposedInterface.HookHandle> hookAllMethods(Class<?> c, String name, MethodHook h) {
        List<XposedInterface.HookHandle> out = new ArrayList<>();
        for (Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals(name) || Modifier.isAbstract(m.getModifiers())) continue;
            out.add(hookMethod(m, h));
        }
        return out;
    }

    /** 마지막 인자가 훅, 그 앞은 매개변수 타입. */
    static XposedInterface.HookHandle findAndHookMethod(Class<?> c, String name, Object... typesAndHook) {
        if (typesAndHook.length == 0 || !(typesAndHook[typesAndHook.length - 1] instanceof MethodHook)) {
            throw new IllegalArgumentException("no hook given");
        }
        Class<?>[] types = new Class<?>[typesAndHook.length - 1];
        for (int i = 0; i < types.length; i++) types[i] = (Class<?>) typesAndHook[i];
        try {
            return hookMethod(c.getDeclaredMethod(name, types), (MethodHook) typesAndHook[types.length]);
        } catch (NoSuchMethodException e) {
            throw new RuntimeException(e);
        }
    }

    static void log(String s) {
        XposedModule m = module;
        if (m != null) {
            try {
                m.log(Log.INFO, TAG, s);
                return;
            } catch (Throwable ignored) {
            }
        }
        Log.i(TAG, s);
    }
}
