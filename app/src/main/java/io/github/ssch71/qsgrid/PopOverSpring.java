/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.view.Choreographer;
import android.view.View;

/**
 * 팝오버(노티/퀵패널) 루트 뷰에 스프링 기반 scale/translationY 를 입힌다.
 * 목표값은 셰이드 펼침 정도(0..1)에서 나오고, 손가락보다 살짝 늦게 따라오며 끝에서 튕긴다.
 */
final class PopOverSpring implements Choreographer.FrameCallback {
    private static final float MIN_SCALE = 0.9f;
    private static final float STIFFNESS = 420f;
    private static final float DAMPING_RATIO = 0.55f;
    private static final float DROP_DP = 48f;

    private View panel;
    private float scale = 1f, velocity = 0f, target = 1f;
    private long lastFrameNanos;
    private boolean running;

    void update(View panel, View anchor, boolean popOver, float expansion) {
        if (panel != this.panel) {
            reset();
            this.panel = panel;
        }
        if (!popOver || expansion <= 0f) {
            reset();
            return;
        }
        float e = Math.max(0f, Math.min(1f, expansion));
        float eased = 1f - (1f - e) * (1f - e) * (1f - e);    // easeOutCubic
        target = MIN_SCALE + (1f - MIN_SCALE) * eased;
        if (!running && scale == 1f && velocity == 0f && e < 1f) {
            // 접힌 상태에서 새로 열기 시작: 피벗 잡고 목표값에서 출발
            setPivot(panel, anchor);
            scale = target;
        }
        if (!running) {
            running = true;
            lastFrameNanos = 0;
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    private static void setPivot(View panel, View anchor) {
        if (anchor == null || anchor.getWidth() == 0) {
            panel.setPivotX(panel.getWidth() / 2f);
            panel.setPivotY(0f);
            return;
        }
        int[] a = new int[2], p = new int[2];
        anchor.getLocationInWindow(a);
        panel.getLocationInWindow(p);
        panel.setPivotX(a[0] - p[0] + anchor.getWidth() / 2f);
        panel.setPivotY(a[1] - p[1]);
    }

    @Override
    public void doFrame(long now) {
        if (!running || panel == null) return;
        float dt = lastFrameNanos == 0 ? 1f / 120f : Math.min((now - lastFrameNanos) / 1e9f, 1f / 30f);
        lastFrameNanos = now;
        float damping = 2f * DAMPING_RATIO * (float) Math.sqrt(STIFFNESS);
        float accel = -STIFFNESS * (scale - target) - damping * velocity;
        velocity += accel * dt;
        scale += velocity * dt;
        boolean settled = Math.abs(scale - target) < 0.0005f && Math.abs(velocity) < 0.005f;
        if (settled) {
            scale = target;
            velocity = 0f;
        }
        apply();
        if (settled) {
            running = false;
            if (target >= 1f) identity();
        } else {
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    private void apply() {
        float density = panel.getResources().getDisplayMetrics().density;
        float drop = (scale - 1f) / (1f - MIN_SCALE) * DROP_DP * density; // 0.9 -> -48dp, 1 -> 0, 오버슈트 -> 살짝 아래
        panel.setScaleX(scale);
        panel.setScaleY(scale);
        panel.setTranslationY(drop);
    }

    private void identity() {
        if (panel == null) return;
        panel.setScaleX(1f);
        panel.setScaleY(1f);
        panel.setTranslationY(0f);
    }

    void reset() {
        if (running) Choreographer.getInstance().removeFrameCallback(this);
        running = false;
        scale = 1f;
        velocity = 0f;
        target = 1f;
        identity();
    }
}
