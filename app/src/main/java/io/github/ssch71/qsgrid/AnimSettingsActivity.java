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
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** 퀵패널 애니메이션: 프리셋 선택 + 커스텀 세부 조절 */
public class AnimSettingsActivity extends Activity {
    private static final String[] SEG_TITLES = {
            "펼치기 (내릴 때)",
            "접기 (올릴 때)",
            "확장 전환 (함께 보기 ↔ 전체 퀵패널)",
    };

    private SharedPreferences prefs;
    private boolean moduleActive = true;

    private String selected;
    private String lastPreset = AnimConfig.STOCK;
    private AnimConfig custom;
    private boolean customTouched;

    private TextView desc;
    private LinearLayout detail;
    private final List<View> inputs = new ArrayList<>();
    private final Slider[] scale = new Slider[3];
    private final Spinner[] curve = new Spinner[3];
    private final EditText[] bezier = new EditText[3];
    private CheckBox springOn;
    private Slider stiff, damp, minScale, drop;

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
        setTitle("퀵패널 애니메이션");
        prefs = openPrefs();
        int pad = dp(16);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        if (!moduleActive) {
            root.addView(text("⚠ LSPosed에서 모듈이 활성화되지 않았어. 설정이 SystemUI에 전달되지 않아.", true));
        }

        root.addView(text("프리셋", true));
        RadioGroup group = new RadioGroup(this);
        for (int i = 0; i < AnimConfig.PRESETS.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(i + 1);
            rb.setText(AnimConfig.PRESET_LABELS[i]);
            group.addView(rb);
        }
        root.addView(group);
        desc = text("", false);
        root.addView(desc);

        root.addView(text("세부 조절", true));
        root.addView(small("커스텀을 고르면 바꿀 수 있어요. 다른 프리셋에선 그 프리셋 값을 보여줘요."));

        detail = new LinearLayout(this);
        detail.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < 3; i++) buildSegment(i);
        buildSpring();
        root.addView(detail);

        Button save = new Button(this);
        save.setText("저장");
        save.setOnClickListener(v -> save());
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
        root.addView(small("저장하면 다음에 퀵패널을 내릴 때부터 적용돼요. 바뀌지 않으면 SystemUI를 재시작해 주세요."));

        custom = AnimConfig.loadCustom(prefs);
        String id = AnimConfig.presetId(prefs);
        if (!AnimConfig.CUSTOM.equals(id)) lastPreset = id;
        group.setOnCheckedChangeListener((g, checkedId) -> select(AnimConfig.PRESETS[checkedId - 1]));
        group.check(AnimConfig.indexOf(AnimConfig.PRESETS, id) + 1);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    private void select(String id) {
        if (AnimConfig.CUSTOM.equals(selected)) custom = read();
        if (AnimConfig.CUSTOM.equals(id)) {
            // 커스텀을 처음 고르면 방금 보던 프리셋 값에서 시작
            if (!AnimConfig.hasCustom(prefs) && !customTouched && selected != null) {
                AnimConfig base = AnimConfig.preset(lastPreset);
                base.spring = custom.spring;
                custom = base.copyAs(AnimConfig.CUSTOM);
            }
            customTouched = true;
            bind(custom);
        } else {
            lastPreset = id;
            bind(AnimConfig.preset(id));
        }
        selected = id;
        desc.setText(AnimConfig.PRESET_DESC[AnimConfig.indexOf(AnimConfig.PRESETS, id)]);
        boolean editable = AnimConfig.CUSTOM.equals(id);
        for (View v : inputs) v.setEnabled(editable);
        detail.setAlpha(editable ? 1f : 0.5f);
    }

    private void save() {
        SharedPreferences.Editor e = prefs.edit();
        e.putString(AnimConfig.K_PRESET, selected);
        if (AnimConfig.CUSTOM.equals(selected)) {
            AnimConfig c = read();
            for (int i = 0; i < 3; i++) {
                AnimConfig.Seg s = c.seg(i);
                if (AnimConfig.C_BEZIER.equals(s.curve) && AnimConfig.parseBezier(s.bezier) == null) {
                    Toast.makeText(this, SEG_TITLES[i] + ": 베지어 값이 올바르지 않아요 (예: 0.4, 0, 0.2, 1)",
                            Toast.LENGTH_LONG).show();
                    return;
                }
            }
            c.saveCustom(e);
            custom = c;
        }
        e.apply();
        Toast.makeText(this, "저장됨 — " + AnimConfig.PRESET_LABELS[AnimConfig.indexOf(AnimConfig.PRESETS, selected)],
                Toast.LENGTH_SHORT).show();
    }

    /* ---------- 화면 <-> 설정 ---------- */

    private void bind(AnimConfig c) {
        for (int i = 0; i < 3; i++) {
            AnimConfig.Seg s = c.seg(i);
            scale[i].set(s.scale);
            int ci = AnimConfig.indexOf(AnimConfig.CURVES, s.curve);
            curve[i].setSelection(Math.max(0, ci));
            bezier[i].setText(s.bezier);
            bezier[i].setVisibility(AnimConfig.C_BEZIER.equals(s.curve) ? View.VISIBLE : View.GONE);
        }
        springOn.setChecked(c.spring);
        stiff.set(c.stiffness);
        damp.set(c.damping);
        minScale.set(c.minScale);
        drop.set(c.drop);
    }

    private AnimConfig read() {
        AnimConfig c = new AnimConfig();
        c.preset = AnimConfig.CUSTOM;
        for (int i = 0; i < 3; i++) {
            AnimConfig.Seg s = c.seg(i);
            s.scale = scale[i].get();
            s.curve = AnimConfig.CURVES[Math.max(0, curve[i].getSelectedItemPosition())];
            s.bezier = bezier[i].getText().toString().trim();
        }
        c.spring = springOn.isChecked();
        c.stiffness = stiff.get();
        c.damping = damp.get();
        c.minScale = minScale.get();
        c.drop = drop.get();
        return c;
    }

    /* ---------- 구성 요소 ---------- */

    private void buildSegment(int i) {
        detail.addView(text(SEG_TITLES[i], true));
        scale[i] = new Slider("길이", AnimConfig.SCALE_MIN, AnimConfig.SCALE_MAX, 5, "%");
        detail.addView(scale[i].view);

        TextView lbl = small("곡선");
        detail.addView(lbl);
        Spinner sp = new Spinner(this);
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, AnimConfig.CURVE_LABELS);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(ad);
        curve[i] = sp;
        inputs.add(sp);
        detail.addView(sp);

        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setHint("x1, y1, x2, y2  (예: 0.4, 0, 0.2, 1)");
        et.setTypeface(Typeface.MONOSPACE);
        et.setVisibility(View.GONE);
        bezier[i] = et;
        inputs.add(et);
        detail.addView(et);

        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                et.setVisibility(AnimConfig.C_BEZIER.equals(AnimConfig.CURVES[pos]) ? View.VISIBLE : View.GONE);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    private void buildSpring() {
        detail.addView(text("팝오버 튕김 (실험적)", true));
        springOn = new CheckBox(this);
        springOn.setText("펼칠 때 팝오버가 살짝 커지며 끝에서 튕기게");
        inputs.add(springOn);
        detail.addView(springOn);
        stiff = new Slider("강도", 100, 1500, 10, "");
        damp = new Slider("감쇠", 10, 100, 1, "%");
        minScale = new Slider("시작 크기", 70, 100, 1, "%");
        drop = new Slider("내려오는 거리", 0, 96, 2, "dp");
        detail.addView(stiff.view);
        detail.addView(damp.view);
        detail.addView(minScale.view);
        detail.addView(drop.view);
        detail.addView(small("감쇠가 낮을수록 더 많이 튕겨요. 100%면 튕기지 않아요."));
    }

    /** 이름 + 값 + SeekBar */
    private final class Slider {
        final LinearLayout view;
        final TextView label;
        final SeekBar bar;
        final String name, unit;
        final int min, step;

        Slider(String name, int min, int max, int step, String unit) {
            this.name = name;
            this.min = min;
            this.step = step;
            this.unit = unit;
            view = new LinearLayout(AnimSettingsActivity.this);
            view.setOrientation(LinearLayout.VERTICAL);
            label = small(name);
            bar = new SeekBar(AnimSettingsActivity.this);
            bar.setMax((max - min) / step);
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                    update();
                }

                @Override
                public void onStartTrackingTouch(SeekBar sb) {
                }

                @Override
                public void onStopTrackingTouch(SeekBar sb) {
                }
            });
            view.addView(label);
            view.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            inputs.add(bar);
            update();
        }

        void set(int v) {
            bar.setProgress(Math.round((v - min) / (float) step));
            update();
        }

        int get() {
            return min + bar.getProgress() * step;
        }

        private void update() {
            label.setText(name + "  " + get() + unit);
        }
    }

    private TextView text(String s, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setPadding(0, dp(12), 0, dp(4));
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private TextView small(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(13);
        tv.setPadding(0, dp(6), 0, dp(2));
        return tv;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
