/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import java.util.LinkedHashMap;
import java.util.Map;

final class Prefs {
    static final String PKG = "io.github.ssch71.qsgrid";
    static final String FILE = "settings";

    static final String K_COLS = "cols";
    static final String K_QUICK = "quick_tiles";
    static final String K_RES = "res_overrides";
    static final String K_METHODS = "method_overrides";
    static final String K_DEBUG = "debug";

    static final int DEF_COLS = 6;
    static final int DEF_QUICK = 8;

    /* AOSP 기본 이름. 삼성 전용 이름은 디버그 로그로 찾아서 추가. */
    static final String DEF_RES =
            "quick_settings_num_columns={cols}\n" +
            "quick_qs_panel_max_tiles={quick}\n" +
            "# 디버그 로그(logcat -s QSGrid)로 찾은 삼성 리소스 이름을 여기 추가\n" +
            "# 예) sec_quick_settings_num_columns={cols}\n";

    static final String DEF_METHODS =
            "# jadx로 찾은 int 반환 메서드를 덮어쓰기\n" +
            "# 형식: 패키지.클래스#메서드={cols} 또는 {quick} 또는 숫자\n";

    private Prefs() {}

    /** "name=value" 줄 파싱. {cols}/{quick} 치환. 주석(#)과 빈 줄 무시. */
    static Map<String, Integer> parse(String text, int cols, int quick) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (text == null) return out;
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int eq = line.lastIndexOf('=');
            if (eq <= 0) continue;
            String key = line.substring(0, eq).trim();
            String val = line.substring(eq + 1).trim()
                    .replace("{cols}", String.valueOf(cols))
                    .replace("{quick}", String.valueOf(quick));
            try {
                out.put(key, Integer.parseInt(val));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }
}
