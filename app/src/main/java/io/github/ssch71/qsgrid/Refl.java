/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/** 훅 코드에서 쓰는 리플렉션 도우미. 찾은 필드/메서드는 캐시한다. */
final class Refl {
    private static final Map<String, Field> fields = new HashMap<>();
    private static final Map<String, Method> methods = new HashMap<>();

    private Refl() {}

    static Class<?> findClass(String name, ClassLoader cl) {
        try {
            return Class.forName(name, false, cl);
        } catch (ClassNotFoundException e) {
            throw new RuntimeException("class not found: " + name, e);
        }
    }

    static Class<?> findClassIfExists(String name, ClassLoader cl) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable t) {
            return null;
        }
    }

    static Field field(Class<?> c, String name) {
        String key = c.getName() + '#' + name;
        synchronized (fields) {
            Field f = fields.get(key);
            if (f != null) return f;
        }
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                synchronized (fields) {
                    fields.put(key, f);
                }
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new RuntimeException("field not found: " + key);
    }

    static Object getObjectField(Object o, String name) {
        try {
            return field(o.getClass(), name).get(o);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    static Object getStaticObjectField(Class<?> c, String name) {
        try {
            return field(c, name).get(null);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    static int getIntField(Object o, String name) {
        try {
            return field(o.getClass(), name).getInt(o);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    static long getLongField(Object o, String name) {
        try {
            return field(o.getClass(), name).getLong(o);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    static boolean getBooleanField(Object o, String name) {
        try {
            return field(o.getClass(), name).getBoolean(o);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    static void setIntField(Object o, String name, int v) {
        try {
            field(o.getClass(), name).setInt(o, v);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    static void setLongField(Object o, String name, long v) {
        try {
            field(o.getClass(), name).setLong(o, v);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    static void setBooleanField(Object o, String name, boolean v) {
        try {
            field(o.getClass(), name).setBoolean(o, v);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    static boolean getStaticBooleanField(Class<?> c, String name) {
        try {
            return field(c, name).getBoolean(null);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    static void setObjectField(Object o, String name, Object v) {
        try {
            field(o.getClass(), name).set(o, v);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    /** 이름과 인자 수, 타입이 맞는 메서드를 클래스 계층에서 찾아 호출. */
    static Object callMethod(Object o, String name, Object... args) {
        Method m = findMethod(o.getClass(), name, args);
        try {
            return m.invoke(o, args);
        } catch (InvocationTargetException e) {
            Throwable c = e.getCause();
            if (c instanceof RuntimeException) throw (RuntimeException) c;
            if (c instanceof Error) throw (Error) c;
            throw new RuntimeException(c);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    private static Method findMethod(Class<?> c, String name, Object[] args) {
        StringBuilder sb = new StringBuilder(c.getName()).append('#').append(name);
        for (Object a : args) sb.append(',').append(a == null ? "null" : a.getClass().getName());
        String key = sb.toString();
        synchronized (methods) {
            Method m = methods.get(key);
            if (m != null) return m;
        }
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (Method m : k.getDeclaredMethods()) {
                if (!m.getName().equals(name) || !matches(m.getParameterTypes(), args)) continue;
                m.setAccessible(true);
                synchronized (methods) {
                    methods.put(key, m);
                }
                return m;
            }
        }
        throw new RuntimeException("method not found: " + key);
    }

    private static boolean matches(Class<?>[] types, Object[] args) {
        if (types.length != args.length) return false;
        for (int i = 0; i < types.length; i++) {
            Object a = args[i];
            Class<?> t = types[i];
            if (a == null) {
                if (t.isPrimitive()) return false;
                continue;
            }
            if (t.isPrimitive()) t = box(t);
            if (!t.isInstance(a)) return false;
        }
        return true;
    }

    private static Class<?> box(Class<?> p) {
        if (p == int.class) return Integer.class;
        if (p == long.class) return Long.class;
        if (p == boolean.class) return Boolean.class;
        if (p == float.class) return Float.class;
        if (p == double.class) return Double.class;
        if (p == byte.class) return Byte.class;
        if (p == short.class) return Short.class;
        if (p == char.class) return Character.class;
        return Void.class;
    }
}
