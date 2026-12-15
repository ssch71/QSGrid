/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.EditTextPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.SwitchPreferenceCompat;

import com.google.android.material.color.DynamicColors;

/** 메인 설정. 값은 바꾸는 즉시 저장되고 SystemUI 쪽 훅이 바로 다시 읽는다. */
public class SettingsActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(android.R.id.content, new MainFragment())
                    .commit();
        }
    }

    public static class MainFragment extends PreferenceFragmentCompat {
        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            boolean active = UiPrefs.setup(getPreferenceManager(), requireContext());
            setPreferencesFromResource(R.xml.prefs_main, rootKey);

            Preference warn = findPreference("inactive_warning");
            if (warn != null) warn.setVisible(!active);

            // 폰은 애니메이션 + 타일 8개 스위치만, 태블릿은 열 수·폭·Now Bar 등 태블릿 전용 옵션까지
            boolean tablet = UiPrefs.isTablet();
            setVisible("cat_quick", !tablet);
            setVisible("cat_grid", tablet);
            setVisible("cat_layout", tablet);
            SwitchPreferenceCompat eight = findPreference("quick_eight");
            if (eight != null) {
                eight.setChecked(getPreferenceManager().getSharedPreferences()
                        .getInt(Prefs.K_QUICK, Prefs.DEF_QUICK) != Prefs.STOCK_QUICK);
                eight.setOnPreferenceChangeListener((p, v) -> {
                    getPreferenceManager().getSharedPreferences().edit()
                            .putInt(Prefs.K_QUICK, (Boolean) v ? Prefs.DEF_QUICK : Prefs.STOCK_QUICK)
                            .apply();
                    return true;
                });
            }

            for (String key : new String[]{Prefs.K_RES, Prefs.K_METHODS}) {
                EditTextPreference et = findPreference(key);
                if (et != null) et.setOnBindEditTextListener(UiPrefs::multiline);
            }

            Preference anim = findPreference("anim_screen");
            if (anim != null) {
                anim.setOnPreferenceClickListener(p -> {
                    startActivity(new Intent(requireContext(), AnimSettingsActivity.class));
                    return true;
                });
            }

            Preference restart = findPreference("restart_systemui");
            if (restart != null) {
                restart.setOnPreferenceClickListener(p -> {
                    try {
                        Runtime.getRuntime().exec(new String[]{"su", "-c", "killall com.android.systemui"});
                    } catch (Exception e) {
                        Toast.makeText(requireContext(), getString(R.string.restart_failed, e.getMessage()),
                                Toast.LENGTH_LONG).show();
                    }
                    return true;
                });
            }
        }

        private void setVisible(String key, boolean visible) {
            Preference p = findPreference(key);
            if (p != null) p.setVisible(visible);
        }

        @Override
        public void onResume() {
            super.onResume();
            Preference anim = findPreference("anim_screen");
            if (anim != null) {
                String id = AnimConfig.presetId(getPreferenceManager().getSharedPreferences());
                anim.setSummary(UiPrefs.presetLabel(requireContext(), id));
            }
        }
    }
}
