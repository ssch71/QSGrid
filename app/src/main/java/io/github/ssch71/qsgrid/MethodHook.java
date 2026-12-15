/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import java.lang.reflect.Executable;
import java.util.HashMap;
import java.util.Map;

import io.github.libxposed.api.XposedInterface;

/**
 * libxposed 의 인터셉터 체인(Chain) 위에 "앞/뒤 콜백" 방식을 얹은 작은 어댑터.
 * 예전 훅 코드를 거의 그대로 쓰려고 만든 것. 콜백에서 난 예외는 잡아서 로그만 남기고
 * 원래 호출은 그대로 진행한다 (예전 XposedBridge 와 같은 동작).
 */
abstract class MethodHook {

    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
    }

    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
    }

    static final class MethodHookParam {
        final Executable method;
        final Object thisObject;
        final Object[] args;
        private Object result;
        private Throwable throwable;
        private boolean returnEarly;
        private Map<String, Object> extra;

        MethodHookParam(XposedInterface.Chain chain) {
            method = chain.getExecutable();
            thisObject = chain.getThisObject();
            args = chain.getArgs().toArray();
        }

        Object getResult() {
            return result;
        }

        void setResult(Object r) {
            result = r;
            throwable = null;
            returnEarly = true;
        }

        Throwable getThrowable() {
            return throwable;
        }

        boolean hasThrowable() {
            return throwable != null;
        }

        void setThrowable(Throwable t) {
            throwable = t;
            result = null;
            returnEarly = true;
        }

        Object getObjectExtra(String key) {
            return extra == null ? null : extra.get(key);
        }

        void setObjectExtra(String key, Object o) {
            if (extra == null) extra = new HashMap<>();
            extra.put(key, o);
        }
    }

    static Object run(MethodHook hook, XposedInterface.Chain chain) throws Throwable {
        MethodHookParam p = new MethodHookParam(chain);
        try {
            hook.beforeHookedMethod(p);
        } catch (Throwable t) {
            Hooks.log("before hook error in " + p.method + ": " + t);
            p.result = null;
            p.throwable = null;
            p.returnEarly = false;
        }
        if (!p.returnEarly) {
            try {
                p.result = chain.proceed(p.args);
            } catch (Throwable t) {
                p.throwable = t;
            }
        }
        Object r = p.result;
        Throwable th = p.throwable;
        try {
            hook.afterHookedMethod(p);
        } catch (Throwable t) {
            Hooks.log("after hook error in " + p.method + ": " + t);
            p.result = r;
            p.throwable = th;
        }
        if (p.throwable != null) throw p.throwable;
        return p.result;
    }
}
