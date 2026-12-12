/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public class SettingsActivity extends Activity {
    private SharedPreferences prefs;
    private boolean moduleActive = true;

    @SuppressWarnings("deprecation")
    private SharedPreferences openPrefs() {
        try {
            return getSharedPreferences(Prefs.FILE, Context.MODE_WORLD_READABLE);
        } catch (SecurityException e) {
            moduleActive = false;
            return getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = openPrefs();
        int pad = dp(16);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        if (!moduleActive) {
            root.addView(text("⚠ LSPosed에서 모듈이 활성화되지 않았어. 설정이 SystemUI에 전달되지 않아.", true));
        }

        root.addView(text("퀵패널 열 수 (기본 6)", true));
        EditText cols = number(prefs.getInt(Prefs.K_COLS, Prefs.DEF_COLS));
        root.addView(cols);

        root.addView(text("함께 보기 — 한 번 내렸을 때 타일 수 (기본 8)", true));
        EditText quick = number(prefs.getInt(Prefs.K_QUICK, Prefs.DEF_QUICK));
        root.addView(quick);

        root.addView(text("integer 리소스 덮어쓰기 (이름=값, {cols} {quick} 사용 가능)", true));
        EditText res = multi(prefs.getString(Prefs.K_RES, Prefs.DEF_RES));
        root.addView(res);

        root.addView(text("int 반환 메서드 덮어쓰기 (클래스#메서드=값)", true));
        EditText methods = multi(prefs.getString(Prefs.K_METHODS, Prefs.DEF_METHODS));
        root.addView(methods);

        CheckBox wide = new CheckBox(this);
        wide.setText("퀵패널 폭을 알림창 폭과 같게");
        wide.setChecked(prefs.getBoolean(Prefs.K_WIDE, true));
        root.addView(wide);

        CheckBox repack = new CheckBox(this);
        repack.setText("기존 4열 배치를 열 수에 맞게 자동 재배치");
        repack.setChecked(prefs.getBoolean(Prefs.K_REPACK, true));
        root.addView(repack);

        root.addView(text("실험적 기능", true));
        CheckBox anim = new CheckBox(this);
        anim.setText("팝오버 열기/닫기 애니메이션 강화");
        anim.setChecked(prefs.getBoolean(Prefs.K_ANIM, false));
        root.addView(anim);

        CheckBox debug = new CheckBox(this);
        debug.setText("디버그 로그 (adb logcat -s QSGrid 로 후보 리소스 이름 출력)");
        debug.setChecked(prefs.getBoolean(Prefs.K_DEBUG, false));
        root.addView(debug);

        Button save = new Button(this);
        save.setText("저장");
        save.setOnClickListener(v -> {
            prefs.edit()
                    .putInt(Prefs.K_COLS, parseInt(cols, Prefs.DEF_COLS))
                    .putInt(Prefs.K_QUICK, parseInt(quick, Prefs.DEF_QUICK))
                    .putString(Prefs.K_RES, res.getText().toString())
                    .putString(Prefs.K_METHODS, methods.getText().toString())
                    .putBoolean(Prefs.K_DEBUG, debug.isChecked())
                    .putBoolean(Prefs.K_WIDE, wide.isChecked())
                    .putBoolean(Prefs.K_REPACK, repack.isChecked())
                    .putBoolean(Prefs.K_ANIM, anim.isChecked())
                    .apply();
            Toast.makeText(this, "저장됨 — SystemUI 재시작 필요", Toast.LENGTH_SHORT).show();
        });
        root.addView(save);

        Button restart = new Button(this);
        restart.setText("SystemUI 재시작 (루트)");
        restart.setOnClickListener(v -> {
            try {
                Runtime.getRuntime().exec(new String[]{"su", "-c", "killall com.android.systemui"});
            } catch (Exception e) {
                Toast.makeText(this, "실패: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
        root.addView(restart);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    private int parseInt(EditText et, int def) {
        try {
            return Integer.parseInt(et.getText().toString().trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private TextView text(String s, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setPadding(0, dp(12), 0, dp(4));
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private EditText number(int v) {
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setText(String.valueOf(v));
        return et;
    }

    private EditText multi(String s) {
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setSingleLine(false);
        et.setMinLines(4);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setTypeface(Typeface.MONOSPACE);
        et.setTextSize(12);
        et.setText(s);
        return et;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
