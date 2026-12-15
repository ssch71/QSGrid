/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.widget.EditText;

import androidx.preference.PreferenceManager;

/** 설정 화면 전용 (SystemUI 쪽에선 쓰지 않음) */
final class UiPrefs {
    private UiPrefs() {}

    /**
     * 설정 화면이 쓸 SharedPreferences 지정. LSPosed 가 모듈을 켜 둬야 MODE_WORLD_READABLE 이 된다.
     * @return 모듈이 활성화돼 SystemUI 가 읽을 수 있으면 true
     */
    @SuppressWarnings("deprecation")
    static boolean setup(PreferenceManager pm, Context ctx) {
        boolean active;
        try {
            ctx.getSharedPreferences(Prefs.FILE, Context.MODE_WORLD_READABLE);
            active = true;
        } catch (SecurityException e) {
            active = false;
        }
        pm.setSharedPreferencesName(Prefs.FILE);
        pm.setSharedPreferencesMode(active ? Context.MODE_WORLD_READABLE : Context.MODE_PRIVATE);
        SharedPreferences sp = pm.getSharedPreferences();
        SharedPreferences.Editor e = sp.edit();
        boolean dirty = false;
        if (!sp.contains(Prefs.K_RES)) { e.putString(Prefs.K_RES, Prefs.DEF_RES); dirty = true; }
        if (!sp.contains(Prefs.K_METHODS)) { e.putString(Prefs.K_METHODS, Prefs.DEF_METHODS); dirty = true; }
        // 화면이 기본값을 써 넣기 전에, 예전 버전의 팝오버 애니메이션 설정을 프리셋으로 옮김
        if (!sp.contains(AnimConfig.K_PRESET)) { e.putString(AnimConfig.K_PRESET, AnimConfig.presetId(sp)); dirty = true; }
        // 예전 버전에서 커스텀 값을 저장해 뒀다면 다시 덮어쓰지 않음
        if (!sp.contains(AnimConfig.K_SEEDED) && AnimConfig.hasCustom(sp)) { e.putBoolean(AnimConfig.K_SEEDED, true); dirty = true; }
        if (dirty) e.apply();
        return active;
    }

    /**
     * SystemUI 쪽 Hook.isTablet() 과 같은 기준 (smallestScreenWidthDp >= 600).
     * 같은 기준이어야 화면에 보이는 옵션과 실제로 걸리는 훅이 맞는다.
     */
    static boolean isTablet() {
        try {
            return android.content.res.Resources.getSystem().getConfiguration().smallestScreenWidthDp >= 600;
        } catch (Throwable t) {
            return true;
        }
    }

    /** 덮어쓰기 목록 입력창: 여러 줄, 고정폭 */
    static void multiline(EditText et) {
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setSingleLine(false);
        et.setMinLines(4);
        et.setMaxLines(12);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setTypeface(Typeface.MONOSPACE);
        et.setTextSize(13);
    }

    static String presetLabel(Context ctx, String id) {
        String[] labels = ctx.getResources().getStringArray(R.array.preset_labels);
        int i = AnimConfig.indexOf(AnimConfig.PRESETS, id);
        return labels[i < 0 ? 0 : i];
    }
}
