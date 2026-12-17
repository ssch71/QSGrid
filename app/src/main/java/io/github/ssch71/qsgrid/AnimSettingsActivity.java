/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.Toast;

import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.SeekBarPreference;
import androidx.preference.SwitchPreferenceCompat;

import com.google.android.material.color.DynamicColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** 퀵패널 애니메이션: 프리셋 + 커스텀 세부 조절. 바꾸는 즉시 다음 애니메이션부터 적용된다. */
public class AnimSettingsActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        ActionBar ab = getSupportActionBar();
        if (ab != null) ab.setDisplayHomeAsUpEnabled(true);
        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(android.R.id.content, new AnimFragment())
                    .commit();
        }
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }

    public static class AnimFragment extends PreferenceFragmentCompat {
        private static final String[] SEG_CATS = {"cat_open", "cat_close", "cat_trans", "cat_switch"};

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            boolean active = UiPrefs.setup(getPreferenceManager(), requireContext());
            setPreferencesFromResource(R.xml.prefs_anim, rootKey);

            Preference warn = findPreference("inactive_warning");
            if (warn != null) warn.setVisible(!active);

            String[] labels = getResources().getStringArray(R.array.preset_labels);
            String[] descs = getResources().getStringArray(R.array.preset_descs);
            ListPreference preset = findPreference(AnimConfig.K_PRESET);
            if (preset != null) {
                preset.setSummaryProvider(p -> {
                    int i = AnimConfig.indexOf(AnimConfig.PRESETS, ((ListPreference) p).getValue());
                    if (i < 0) i = 0;
                    return labels[i] + "\n" + descs[i];
                });
                preset.setOnPreferenceChangeListener((p, v) -> {
                    String id = (String) v;
                    SharedPreferences sp = getPreferenceManager().getSharedPreferences();
                    if (AnimConfig.CUSTOM.equals(id) && !sp.getBoolean(AnimConfig.K_SEEDED, false)) {
                        // 처음 커스텀으로 바꿀 때는 지금 프리셋 값에서 시작
                        seed(AnimConfig.preset(((ListPreference) p).getValue()));
                        sp.edit().putBoolean(AnimConfig.K_SEEDED, true).apply();
                    }
                    showDetail(AnimConfig.CUSTOM.equals(id));
                    return true;
                });
                showDetail(AnimConfig.CUSTOM.equals(preset.getValue()));
            }

            for (int i = 0; i < SEG_CATS.length; i++) {
                ListPreference curve = findPreference(AnimConfig.kCurve(i));
                EditTextPreference bezier = findPreference(AnimConfig.kBezier(i));
                if (curve == null || bezier == null) continue;
                bezier.setVisible(AnimConfig.C_BEZIER.equals(curve.getValue()));
                curve.setOnPreferenceChangeListener((p, v) -> {
                    bezier.setVisible(AnimConfig.C_BEZIER.equals(v));
                    return true;
                });
                bezier.setOnPreferenceChangeListener((p, v) -> {
                    if (AnimConfig.parseBezier((String) v) != null) return true;
                    Toast.makeText(requireContext(), R.string.bezier_invalid, Toast.LENGTH_LONG).show();
                    return false;
                });
            }

            Preference reset = findPreference("custom_reset");
            if (reset != null) {
                reset.setOnPreferenceClickListener(p -> {
                    new MaterialAlertDialogBuilder(requireContext())
                            .setTitle(R.string.reset_title)
                            .setMessage(R.string.reset_confirm)
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(R.string.reset_ok, (d, w) -> {
                                // 커스텀 값을 모두 순정 값(100%, 순정 곡선, 튕김 끔)으로
                                seed(AnimConfig.preset(AnimConfig.STOCK));
                                Toast.makeText(requireContext(), R.string.reset_done, Toast.LENGTH_SHORT).show();
                            })
                            .show();
                    return true;
                });
            }
        }

        /* LSPosed 연결이 늦게 오거나 끊기면 경고를 갱신하고, 원격 값을 가져왔으면 화면을 다시 그린다 */
        private final App.Listener service = (bound, reloaded) -> {
            if (!isAdded()) return;
            if (reloaded) {
                requireActivity().recreate();
                return;
            }
            Preference warn = findPreference("inactive_warning");
            if (warn != null) warn.setVisible(!bound);
        };

        @Override
        public void onStart() {
            super.onStart();
            App.addListener(service);
            Preference warn = findPreference("inactive_warning");
            if (warn != null) warn.setVisible(!App.isActive());
        }

        @Override
        public void onStop() {
            App.removeListener(service);
            super.onStop();
        }

        private void showDetail(boolean custom) {
            Preference hint = findPreference("custom_hint");
            if (hint != null) hint.setVisible(!custom);
            for (String key : SEG_CATS) {
                Preference cat = findPreference(key);
                if (cat != null) cat.setVisible(custom);
            }
            // 팝오버 튕김은 태블릿 팝오버에만 걸린다
            Preference spring = findPreference("cat_spring");
            if (spring != null) spring.setVisible(custom && UiPrefs.isTablet());
            Preference springHidden = findPreference("spring_hidden_note");
            if (springHidden != null) springHidden.setVisible(custom && !UiPrefs.isTablet());
            Preference reset = findPreference("custom_reset");
            if (reset != null) reset.setVisible(custom);
        }

        private void seed(AnimConfig c) {
            for (int i = 0; i < c.segs.length; i++) {
                AnimConfig.Seg s = c.segs[i];
                SeekBarPreference scale = findPreference(AnimConfig.kScale(i));
                if (scale != null) scale.setValue(s.scale);
                ListPreference curve = findPreference(AnimConfig.kCurve(i));
                if (curve != null) curve.setValue(s.curve);
                EditTextPreference bezier = findPreference(AnimConfig.kBezier(i));
                if (bezier != null) {
                    bezier.setText(s.bezier);
                    bezier.setVisible(AnimConfig.C_BEZIER.equals(s.curve));
                }
            }
            SwitchPreferenceCompat spring = findPreference(AnimConfig.K_SPRING);
            if (spring != null) spring.setChecked(c.spring);
            setInt(AnimConfig.K_STIFF, c.stiffness);
            setInt(AnimConfig.K_DAMP, c.damping);
            setInt(AnimConfig.K_MIN_SCALE, c.minScale);
            setInt(AnimConfig.K_DROP, c.drop);
        }

        private void setInt(String key, int v) {
            SeekBarPreference p = findPreference(key);
            if (p != null) p.setValue(v);
        }
    }
}
