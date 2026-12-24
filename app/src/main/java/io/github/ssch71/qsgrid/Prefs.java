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
    static final String K_RES = "res_overrides_v2";
    static final String K_METHODS = "method_overrides_v2";
    static final String K_DEBUG = "debug";
    static final String K_WIDE = "wide_panel";
    static final String K_REPACK = "repack";
    static final String K_ANIM = "exp_popover_anim";
    static final String K_NOWBAR_LEFT = "nowbar_left_portrait";
    static final String K_COVER_PAGING = "cover_paging";
    static final String K_COVER_EDIT = "cover_edit_button";
    static final String K_NOTI_UNIFY = "noti_unify_blur";
    static final String K_SMOOTH = "smooth_popover";
    static final String K_COVER_NOTI_MEDIA = "cover_noti_media";

    static final int DEF_COLS = 6;
    static final int DEF_QUICK = 8;
    static final int STOCK_QUICK = 6;

    /* One UI 9 SystemUI 기준 (QQS 타일 수 / 편집 화면 지정 개수) */
    static final String DEF_RES =
            "sec_quick_qs_panel_max_columns={quick}\n" +
            "quick_qs_tile_min_num={quick}\n";

    static final String DEF_METHODS =
            "# 형식: 패키지.클래스#메서드={cols} 또는 {quick} 또는 숫자\n";

    private Prefs() {}

    /**
     * "name=value" 줄 파싱. {cols}/{quick} 치환. 주석(#)과 빈 줄 무시.
     * quick 이 순정 값(6)이면 {quick} 줄은 건너뛰어 순정 리소스를 그대로 둔다 (폰에서 8개 스위치를 끈 경우).
     */
    static Map<String, Integer> parse(String text, int cols, int quick) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (text == null) return out;
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int eq = line.lastIndexOf('=');
            if (eq <= 0) continue;
            String key = line.substring(0, eq).trim();
            if (quick == STOCK_QUICK && line.contains("{quick}")) continue;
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
