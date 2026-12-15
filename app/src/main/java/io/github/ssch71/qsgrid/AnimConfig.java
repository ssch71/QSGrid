/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.animation.TimeInterpolator;
import android.content.SharedPreferences;
import android.view.animation.PathInterpolator;

/**
 * 퀵패널 애니메이션 설정 (프리셋 + 커스텀 값). 설정 앱과 SystemUI 훅이 같이 쓴다.
 */
final class AnimConfig {
    static final String STOCK = "stock";
    static final String CLASSIC = "classic";
    static final String FAST = "fast";
    static final String SMOOTH = "smooth";
    static final String CUSTOM = "custom";

    static final String[] PRESETS = {STOCK, CLASSIC, FAST, SMOOTH, CUSTOM};
    static final String C_STOCK = "stock";
    static final String C_BEZIER = "bezier";
    static final String[] CURVES = {C_STOCK, "standard", "decel", "strong", "smooth", "bounce", "linear", C_BEZIER};
    private static final float[][] CURVE_POINTS = {
            null,
            {0.4f, 0f, 0.2f, 1f},
            {0f, 0f, 0.2f, 1f},
            {0.22f, 1f, 0.36f, 1f},
            {0.45f, 0f, 0.55f, 1f},
            {0.37f, 0.3f, 0.14f, 1.34f},   // One UI 팝오버 기본 곡선
            {0f, 0f, 1f, 1f},
            null,
    };

    static final int SCALE_MIN = 25, SCALE_MAX = 300;

    static final int OPEN = 0, CLOSE = 1, TRANS = 2, SWITCH = 3;
    static final String[] SEG_KEYS = {"open", "close", "trans", "switch"};
    /** 손을 떼며 던지는 플링에서 곡선 끝부분만 쓸 때, 순정 곡선 대신 쓰는 끝 모양 (FlingAnimationUtils 와 비슷) */
    static final float[] FLING_END = {0.35f, 1f};

    /* 키 */
    static final String K_PRESET = "anim_preset";
    static final String K_SEEDED = "anim_custom_seeded";
    static final String K_SPRING = Prefs.K_ANIM;   // 예전 "팝오버 애니메이션 강화" 체크박스 키 그대로 사용
    static final String K_STIFF = "anim_spring_stiffness";
    static final String K_DAMP = "anim_spring_damping";
    static final String K_MIN_SCALE = "anim_spring_min_scale";
    static final String K_DROP = "anim_spring_drop";

    static String kScale(int seg) { return "anim_" + SEG_KEYS[seg] + "_scale"; }
    static String kCurve(int seg) { return "anim_" + SEG_KEYS[seg] + "_curve"; }
    static String kBezier(int seg) { return "anim_" + SEG_KEYS[seg] + "_bezier"; }

    static final class Seg {
        int scale = 100;
        String curve = C_STOCK;
        String bezier = "0.4,0,0.2,1";
        private TimeInterpolator cached;
        private String cachedFor;

        Seg() {}

        Seg(int scale, String curve) {
            this.scale = scale;
            this.curve = curve;
        }

        Seg copy() {
            Seg s = new Seg(scale, curve);
            s.bezier = bezier;
            return s;
        }

        boolean isStock() {
            return scale == 100 && C_STOCK.equals(curve);
        }

        /** 고른 곡선의 베지어 점 4개. null = 순정 유지 */
        float[] points() {
            if (C_BEZIER.equals(curve)) return parseBezier(bezier);
            int i = indexOf(CURVES, curve);
            return i >= 0 ? CURVE_POINTS[i] : null;
        }

        /** null = 원래 보간 그대로 */
        synchronized TimeInterpolator interpolator() {
            String key = curve + "|" + bezier;
            if (key.equals(cachedFor)) return cached;
            float[] p = points();
            cached = p == null ? null : new PathInterpolator(p[0], p[1], p[2], p[3]);
            cachedFor = key;
            return cached;
        }

        @Override
        public String toString() {
            return scale + "%/" + (C_BEZIER.equals(curve) ? "bezier(" + bezier + ")" : curve);
        }
    }

    String preset = STOCK;
    final Seg[] segs = {new Seg(), new Seg(), new Seg(), new Seg()};
    boolean spring;
    int stiffness = 420;    // N/m 비슷한 단위
    int damping = 55;       // 감쇠비 x100
    int minScale = 90;      // 시작 크기 %
    int drop = 48;          // 위로 올라간 거리 dp

    Seg seg(int i) {
        return segs[i];
    }

    boolean segsStock() {
        for (Seg s : segs) if (!s.isStock()) return false;
        return true;
    }

    AnimConfig copyAs(String id) {
        AnimConfig c = new AnimConfig();
        c.preset = id;
        for (int i = 0; i < segs.length; i++) c.segs[i] = segs[i].copy();
        c.spring = spring;
        c.stiffness = stiffness;
        c.damping = damping;
        c.minScale = minScale;
        c.drop = drop;
        return c;
    }

    static AnimConfig preset(String id) {
        AnimConfig c = new AnimConfig();
        c.preset = id;
        switch (id) {
            case CLASSIC:
                // 예전 One UI 처럼 일정한 표준 곡선, 조금 여유 있게
                c.segs[OPEN] = new Seg(115, "standard");
                c.segs[CLOSE] = new Seg(100, "standard");
                c.segs[TRANS] = new Seg(115, "standard");
                c.segs[SWITCH] = new Seg(115, "standard");
                break;
            case FAST:
                // 절반 정도 길이, 바로 멈추는 강한 감속
                c.segs[OPEN] = new Seg(50, "strong");
                c.segs[CLOSE] = new Seg(45, "strong");
                c.segs[TRANS] = new Seg(50, "strong");
                c.segs[SWITCH] = new Seg(50, "strong");
                break;
            case SMOOTH:
                // 훨씬 길게, 끝에서 천천히 미끄러지듯 멈춤
                c.segs[OPEN] = new Seg(175, "decel");
                c.segs[CLOSE] = new Seg(150, "decel");
                c.segs[TRANS] = new Seg(165, "smooth");
                c.segs[SWITCH] = new Seg(165, "decel");
                break;
            default:
                c.preset = indexOf(PRESETS, id) >= 0 ? id : STOCK;
                break;
        }
        return c;
    }

    /** 저장된 프리셋. 예전 버전에서 팝오버 애니메이션을 켜 뒀다면 커스텀(스프링 켬)으로 이어받음. */
    static String presetId(SharedPreferences p) {
        String id = p.getString(K_PRESET, null);
        if (id == null) return p.getBoolean(K_SPRING, false) ? CUSTOM : STOCK;
        return indexOf(PRESETS, id) >= 0 ? id : STOCK;
    }

    static AnimConfig load(SharedPreferences p) {
        String id = presetId(p);
        return CUSTOM.equals(id) ? loadCustom(p) : preset(id);
    }

    static boolean hasCustom(SharedPreferences p) {
        return p.contains(kScale(OPEN));
    }

    static AnimConfig loadCustom(SharedPreferences p) {
        AnimConfig c = new AnimConfig();
        c.preset = CUSTOM;
        for (int i = 0; i < c.segs.length; i++) {
            Seg s = c.segs[i];
            s.scale = clamp(p.getInt(kScale(i), 100), SCALE_MIN, SCALE_MAX);
            String curve = p.getString(kCurve(i), C_STOCK);
            s.curve = indexOf(CURVES, curve) >= 0 ? curve : C_STOCK;
            s.bezier = p.getString(kBezier(i), s.bezier);
        }
        c.spring = p.getBoolean(K_SPRING, false);
        c.stiffness = clamp(p.getInt(K_STIFF, c.stiffness), 100, 1500);
        c.damping = clamp(p.getInt(K_DAMP, c.damping), 10, 100);
        c.minScale = clamp(p.getInt(K_MIN_SCALE, c.minScale), 70, 100);
        c.drop = clamp(p.getInt(K_DROP, c.drop), 0, 96);
        return c;
    }

    void saveCustom(SharedPreferences.Editor e) {
        for (int i = 0; i < segs.length; i++) {
            e.putInt(kScale(i), segs[i].scale);
            e.putString(kCurve(i), segs[i].curve);
            e.putString(kBezier(i), segs[i].bezier);
        }
        e.putBoolean(K_SPRING, spring);
        e.putInt(K_STIFF, stiffness);
        e.putInt(K_DAMP, damping);
        e.putInt(K_MIN_SCALE, minScale);
        e.putInt(K_DROP, drop);
    }

    /** "x1,y1,x2,y2". x는 0..1, y는 -1..2. 잘못되면 null. */
    static float[] parseBezier(String s) {
        if (s == null) return null;
        String[] parts = s.trim().split("[,\\s]+");
        if (parts.length != 4) return null;
        float[] p = new float[4];
        try {
            for (int i = 0; i < 4; i++) p[i] = Float.parseFloat(parts[i]);
        } catch (NumberFormatException e) {
            return null;
        }
        if (p[0] < 0f || p[0] > 1f || p[2] < 0f || p[2] > 1f) return null;
        if (p[1] < -1f || p[1] > 2f || p[3] < -1f || p[3] > 2f) return null;
        return p;
    }

    static int indexOf(String[] arr, String v) {
        for (int i = 0; i < arr.length; i++) if (arr[i].equals(v)) return i;
        return -1;
    }

    static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    @Override
    public String toString() {
        return preset + " open=" + segs[OPEN] + " close=" + segs[CLOSE] + " trans=" + segs[TRANS]
                + " spring=" + (spring ? stiffness + "/" + damping + "/" + minScale + "%/" + drop + "dp" : "off");
    }
}
