/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.app.Application;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/**
 * 설정 앱 쪽. 화면은 앱 안의 설정 파일에 저장하고, LSPosed 서비스가 연결돼 있으면
 * 바뀐 값을 LSPosed 원격 설정으로 그대로 옮긴다. SystemUI 쪽 훅은 원격 설정을 읽고
 * 변경 알림을 받아 바로 반영한다.
 */
public class App extends Application {
    private static final String TAG = "QSGrid";
    /** 앱 안에서만 쓰는 키 (원격으로 보내지 않음) */
    private static final String K_SYNCED = "_remote_synced";

    /** bound: LSPosed 연결 여부, reloaded: 원격 값을 앱으로 가져와 화면을 다시 그려야 하는지 */
    interface Listener {
        void onServiceChanged(boolean bound, boolean reloaded);
    }

    private static volatile XposedService service;
    private static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private static final Handler main = new Handler(Looper.getMainLooper());

    private SharedPreferences local;
    /** 앱을 처음 열었을 때 앱 쪽 설정이 비어 있었는지 (앱 데이터를 지운 경우 등) */
    private boolean freshLocal;
    /* SharedPreferences 는 리스너를 약하게 잡으므로 필드로 유지 */
    private final SharedPreferences.OnSharedPreferenceChangeListener mirror = (sp, key) -> {
        if (key == null || key.startsWith("_")) return;
        SharedPreferences remote = remote();
        if (remote == null) return;
        SharedPreferences.Editor e = remote.edit();
        put(e, key, sp.getAll().get(key));
        e.apply();
    };

    @Override
    public void onCreate() {
        super.onCreate();
        local = getSharedPreferences(Prefs.FILE, MODE_PRIVATE);
        freshLocal = local.getAll().isEmpty();
        local.registerOnSharedPreferenceChangeListener(mirror);
        XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
            @Override
            public void onServiceBind(@NonNull XposedService s) {
                service = s;
                boolean reloaded = sync();
                notifyListeners(true, reloaded);
            }

            @Override
            public void onServiceDied(@NonNull XposedService s) {
                if (service == s) service = null;
                notifyListeners(service != null, false);
            }
        });
    }

    static boolean isActive() {
        return service != null;
    }

    static void addListener(Listener l) {
        listeners.add(l);
    }

    static void removeListener(Listener l) {
        listeners.remove(l);
    }

    private static void notifyListeners(boolean bound, boolean reloaded) {
        main.post(() -> {
            for (Listener l : listeners) l.onServiceChanged(bound, reloaded);
        });
    }

    private static SharedPreferences remote() {
        XposedService s = service;
        if (s == null) return null;
        try {
            return s.getRemotePreferences(Prefs.FILE);
        } catch (Throwable t) {
            Log.w(TAG, "remote prefs unavailable", t);
            return null;
        }
    }

    /**
     * 연결될 때마다 앱 설정 전체를 원격으로 보낸다 (연결이 끊긴 동안 바꾼 값 포함).
     * 앱 데이터를 지운 뒤 처음 연결될 때만, 원격에 남아 있던 값을 먼저 가져온다.
     * 예전 버전(1.11 이하)에서 쓰던 앱 설정이 있으면 그 값을 원격으로 옮긴다.
     * @return 원격 값을 앱으로 가져왔으면 true
     */
    private synchronized boolean sync() {
        SharedPreferences remote = remote();
        if (remote == null) return false;
        boolean reloaded = false;
        if (!local.getBoolean(K_SYNCED, false)) {
            Map<String, ?> r = remote.getAll();
            if (freshLocal && !r.isEmpty()) {
                SharedPreferences.Editor e = local.edit();
                for (Map.Entry<String, ?> en : r.entrySet()) put(e, en.getKey(), en.getValue());
                e.commit();
                reloaded = true;
            }
        }
        SharedPreferences.Editor e = remote.edit();
        for (Map.Entry<String, ?> en : local.getAll().entrySet()) {
            if (!en.getKey().startsWith("_")) put(e, en.getKey(), en.getValue());
        }
        e.apply();
        local.edit().putBoolean(K_SYNCED, true).apply();
        return reloaded;
    }

    @SuppressWarnings("unchecked")
    private static void put(SharedPreferences.Editor e, String key, Object v) {
        if (v == null) e.remove(key);
        else if (v instanceof Integer) e.putInt(key, (Integer) v);
        else if (v instanceof Boolean) e.putBoolean(key, (Boolean) v);
        else if (v instanceof String) e.putString(key, (String) v);
        else if (v instanceof Long) e.putLong(key, (Long) v);
        else if (v instanceof Float) e.putFloat(key, (Float) v);
        else if (v instanceof Set) e.putStringSet(key, (Set<String>) v);
    }
}
