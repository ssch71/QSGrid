/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Region;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 커버 화면 퀵패널 편집 화면. 내부 화면 편집(One UI 9 Compose)과 같은 모양·동작으로 커버 크기에 맞춤.
 * - 위: [초기화]  ...  [완료], "순서를 변경하려면 길게 누르세요."
 * - 버튼마다 − 배지 (누르면 빼기), 미디어·밝기는 넓은 오브젝트, 길게 눌러 끌면 순서 (좌우 끝에 대면 페이지)
 * - 내부 화면처럼 한 장에 세로 스크롤
 * - 아래 "⊕ 항목 추가" -> 추가할 수 있는 항목 목록, 누르면 끝에 추가하고 그 페이지로
 * - 완료: 커버 호스트 changeTilesByUser 로 저장 후 패널을 다시 그림
 * 페이지 나누기는 CoverQs.distribute 와 같은 규칙 (미디어·밝기는 첫 페이지).
 */
final class CoverEditor extends View {
    private static WeakReference<CoverEditor> current = new WeakReference<>(null);

    /* ---------- 열고 닫기 ---------- */
    static void open(View panel) {
        try {
            if (current.get() != null) return;
            Object ctrl = CoverQs.controllerOf(panel);
            Object host = ctrl == null ? null : Refl.getObjectField(ctrl, "mSubScreenTileHost");
            if (host == null) {
                CoverQs.log("cover editor: no host (controller=" + ctrl + ")");
                return;
            }
            ViewGroup root = panel.getRootView() instanceof ViewGroup ? (ViewGroup) panel.getRootView() : null;
            if (root == null) return;
            CoverEditor e = new CoverEditor(panel.getContext(), panel, ctrl, host);
            root.addView(e, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            e.setAlpha(0f);
            e.animate().alpha(1f).setDuration(160).start();
            current = new WeakReference<>(e);
            CoverQs.log("cover editor opened: " + e.items.size() + " items, " + e.avail.size() + " addable");
        } catch (Throwable t) {
            CoverQs.log("cover editor open failed: " + t);
        }
    }

    static void close(View panel, boolean save) {
        CoverEditor e = current.get();
        if (e == null || (panel != null && e.panel.get() != panel)) return;
        current = new WeakReference<>(null);
        if (save) e.save();
        e.animate().alpha(0f).setDuration(140).withEndAction(() -> {
            if (e.getParent() instanceof ViewGroup) ((ViewGroup) e.getParent()).removeView(e);
        }).start();
    }

    /* ---------- 모델 ---------- */
    static final class Item {
        final String spec;
        final CharSequence label;
        final Drawable icon;
        final int span;
        final boolean on;

        Item(String spec, CharSequence label, Drawable icon, int span, boolean on) {
            this.spec = spec;
            this.label = label;
            this.icon = icon;
            this.span = span;
            this.on = on;
        }
    }

    private final WeakReference<View> panel;
    private final Object ctrl, host;
    private final List<String> original = new ArrayList<>();
    private final List<Item> items = new ArrayList<>();
    private final List<Item> avail = new ArrayList<>();
    private final Map<String, Item> known = new HashMap<>();
    private final int brightnessSpan;
    /* 버튼마다 가로 칸 수 (내부처럼 크기 조절) */
    private final Map<String, Integer> spanOf = new HashMap<>();
    /* 버튼마다 세로 줄 수 (1 또는 2, 미디어·밝기는 1) */
    private final Map<String, Integer> rowsOf = new HashMap<>();

    private static final int COLS = 4, ROWS = 4;

    private CoverEditor(Context ctx, View panel, Object ctrl, Object host) {
        super(ctx);
        this.panel = new WeakReference<>(panel);
        this.ctrl = ctrl;
        this.host = host;
        setClickable(true);
        setBackgroundColor(0xF5141414);

        int bs = 3;
        try {
            Class<?> rune = Class.forName("com.android.systemui.QpRune", false, host.getClass().getClassLoader());
            if (!Refl.getStaticBooleanField(rune, "QUICK_SUBSCREEN_PANEL_QUICKSHARE")) bs = 4;
        } catch (Throwable ignored) {
        }
        brightnessSpan = bs;

        for (Object t : (Collection<?>) Refl.callMethod(host, "getTiles")) learn(t);
        for (Object s : (List<?>) Refl.callMethod(host, "getSpecs")) original.add(String.valueOf(s));
        for (String s : CoverQs.inSavedOrder(ctx, original)) items.add(itemFor(s));
        CoverQs.loadSpans(ctx);
        for (Item i : items) {
            Integer v = CoverQs.storedSpan(i.spec);
            spanOf.put(i.spec, v != null ? v : i.span);
            rowsOf.put(i.spec, CoverQs.storedRows(i.spec));
        }
        readGeometry(panel);

        Object main = CoverQs.mainHost.get();
        if (main != null) {
            try {
                for (Object t : (Collection<?>) Refl.callMethod(main, "getTiles")) learn(t);
            } catch (Throwable t) {
                CoverQs.log("cover editor main tiles: " + t);
            }
        }
        try {
            for (Object s : (List<?>) Refl.callMethod(host, "getDefaultTileList")) itemFor(String.valueOf(s));
        } catch (Throwable ignored) {
        }
        itemFor(CoverQs.MEDIA);
        itemFor(CoverQs.BRIGHTNESS);
        rebuildAvail();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        // 편집 중엔 바깥(패널 닫기·알림 전환)이 터치를 가로채지 못하게
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN && getParent() != null) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        return super.dispatchTouchEvent(ev);
    }

    private void learn(Object tile) {
        try {
            String spec = (String) Refl.callMethod(tile, "getTileSpec");
            if (spec == null) return;
            Item old = known.get(spec);
            if (old != null && old.icon != null) return;
            CharSequence label = null;
            Drawable icon = null;
            boolean on = false;
            Object state = Refl.callMethod(tile, "getState");
            if (state != null) {
                try {
                    label = (CharSequence) Refl.getObjectField(state, "label");
                } catch (Throwable ignored) {
                }
                try {
                    on = Refl.getIntField(state, "state") == 2;
                } catch (Throwable ignored) {
                }
                try {
                    Object ic = Refl.getObjectField(state, "icon");
                    if (ic == null) {
                        Object sup = Refl.getObjectField(state, "iconSupplier");
                        if (sup instanceof java.util.function.Supplier) ic = ((java.util.function.Supplier<?>) sup).get();
                    }
                    if (ic != null) icon = (Drawable) Refl.callMethod(ic, "getDrawable", getContext());
                } catch (Throwable ignored) {
                }
            }
            if (TextUtils.isEmpty(label)) {
                try {
                    label = (CharSequence) Refl.callMethod(tile, "getTileLabel");
                } catch (Throwable ignored) {
                }
            }
            if (icon != null) icon = icon.mutate();
            known.put(spec, new Item(spec, TextUtils.isEmpty(label) ? spec : label, icon, 1, on));
        } catch (Throwable t) {
            CoverQs.log("cover editor tile: " + t);
        }
    }

    private Item itemFor(String spec) {
        Item k = known.get(spec);
        if (k != null && (k.span > 1 || !CoverQs.isSpecial(spec))) return k;
        Item it;
        if (CoverQs.MEDIA.equals(spec)) it = new Item(spec, CoverQs.Labels.media(), null, 3, false);
        else if (CoverQs.BRIGHTNESS.equals(spec)) it = new Item(spec, CoverQs.Labels.brightness(), null, brightnessSpan, false);
        else it = k != null ? k : new Item(spec, spec, null, 1, false);
        known.put(spec, it);
        return it;
    }

    private void rebuildAvail() {
        Set<String> used = new LinkedHashSet<>();
        for (Item i : items) used.add(i.spec);
        avail.clear();
        for (Item i : known.values()) {
            if (used.contains(i.spec)) continue;
            if (!CoverQs.isSpecial(i.spec)) {
                if (i.icon == null) continue;
                try {
                    if ((boolean) Refl.callMethod(host, "isUnsupportedTile", i.spec)) continue;
                } catch (Throwable ignored) {
                }
            }
            avail.add(i);
        }
        avail.sort((a, b) -> {
            boolean sa = CoverQs.isSpecial(a.spec), sb = CoverQs.isSpecial(b.spec);
            if (sa != sb) return sa ? -1 : 1;
            return a.label.toString().compareTo(b.label.toString());
        });
    }

    private int span(Item it) {
        Integer v = spanOf.get(it.spec);
        return v != null ? v : it.span;
    }

    private int rows(Item it) {
        Integer v = rowsOf.get(it.spec);
        return v != null ? v : 1;
    }

    private static int minSpan(Item it) {
        return CoverQs.isSpecial(it.spec) ? 2 : 1;
    }

    private void save() {
        List<String> now = new ArrayList<>();
        for (Item i : items) now.add(i.spec);
        // 크기: 기본과 다른 것만 저장
        Map<String, int[]> sizes = new HashMap<>();
        for (Item i : items) {
            int sp = span(i), r = rows(i);
            if (sp != i.span || r != 1) sizes.put(i.spec, new int[]{sp, r});
        }
        CoverQs.saveSpans(getContext(), sizes);
        CoverQs.saveOrder(getContext(), now);
        if (now.equals(original)) {
            View p = panel.get();
            if (p != null) p.postDelayed(this::refreshPanel, 200);
            return;
        }
        try {
            Refl.callMethod(host, "changeTilesByUser", new ArrayList<>(original), now);
            CoverQs.log("cover tiles saved: " + now);
            // 순정 저장이 늦거나 빠지는 경우가 있어 저장 목록(Secure)도 직접 맞춤
            Context c = getContext().getApplicationContext() != null ? getContext().getApplicationContext() : getContext();
            List<String> keep = new ArrayList<>(now);
            postDelayed(() -> CoverQs.writeTileList(c, keep), 600);
        } catch (Throwable t) {
            CoverQs.log("cover tiles save failed: " + t);
            return;
        }
        // 호스트가 새 목록을 반영한 뒤 패널을 다시 그림 (순정 setTiles 는 개수가 같으면 건너뜀)
        View p = panel.get();
        if (p != null) {
            p.postDelayed(this::refreshPanel, 350);
            p.postDelayed(this::refreshPanel, 1000);
        }
    }

    private void refreshPanel() {
        try {
            List<String> specs = new ArrayList<>();
            for (Object s : (List<?>) Refl.callMethod(host, "getSpecs")) specs.add(String.valueOf(s));
            Refl.callMethod(ctrl, "removeAllTileViews");
            Refl.callMethod(ctrl, "setTiles");
            CoverQs.log("cover panel refreshed: " + specs);
        } catch (Throwable t) {
            CoverQs.log("cover panel refresh: " + t);
        }
    }

    /* ---------- 배치 ---------- */
    static final class Slot {
        Item item;
        int index, page, x, y;
        final RectF rect = new RectF();
    }

    private final List<Slot> slots = new ArrayList<>();
    private int pageCount = 1;
    private int contentRows;
    private float gridScroll;

    private float maxGridScroll() {
        return Math.max(0, contentRows * cellH - gridArea.height());
    }

    private void layoutItems() {
        slots.clear();
        int[] spans = new int[items.size()];
        for (int i = 0; i < spans.length; i++) spans[i] = span(items.get(i));
        int[] hs = new int[items.size()];
        for (int i = 0; i < hs.length; i++) hs[i] = rows(items.get(i));
        int[][] place = CoverQs.pack(spans, hs, COLS); // 내부처럼 한 장 + 세로 스크롤, 크기 다른 버튼 채우기
        contentRows = 0;
        for (int i = 0; i < place.length; i++) contentRows = Math.max(contentRows, place[i][2] + hs[i]);
        int pages = 1;
        for (int i = 0; i < items.size(); i++) {
            Slot s = new Slot();
            s.item = items.get(i);
            s.index = i;
            s.page = place[i][0];
            s.x = place[i][1];
            s.y = place[i][2];
            slots.add(s);
            pages = Math.max(pages, s.page + 1);
        }
        pageCount = pages;
        if (curPage > pageCount - 1) curPage = pageCount - 1;
    }

    /* ---------- 치수 ---------- */
    private float dp;
    private float usableBottom = -1;
    private final RectF gridArea = new RectF(), doneBtn = new RectF(), resetBtn = new RectF(), addBtn = new RectF();
    private float cellW, cellH, tileD, hintY;

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        usableBottom = -1;
    }

    /** 가로 전체가 보이는 가장 아래 y (플립5/6 커버는 오른쪽 아래가 카메라로 잘림) */
    private float usableBottom() {
        if (usableBottom >= 0) return usableBottom;
        float w = getWidth(), h = getHeight();
        float result = h;
        try {
            WindowInsets wi = getRootWindowInsets();
            if (wi != null && Build.VERSION.SDK_INT >= 34 && wi.getDisplayShape() != null) {
                Path path = wi.getDisplayShape().getPath();
                Region r = new Region();
                r.setPath(path, new Region(-100000, -100000, 100000, 100000));
                int[] loc = new int[2];
                getLocationInWindow(loc);
                float step = 4 * dp;
                for (float y = h - 1; y > h * 0.5f; y -= step) {
                    boolean all = true;
                    for (float x = 12 * dp; x <= w - 12 * dp; x += step) {
                        if (!r.contains((int) (x + loc[0]), (int) (y + loc[1]))) { all = false; break; }
                    }
                    if (all) { result = y; break; }
                }
            } else {
                result = h * 0.82f;
            }
        } catch (Throwable t) {
            result = h * 0.82f;
        }
        usableBottom = result;
        return result;
    }

    /* 커버 패널의 실제 버튼 영역(카메라 위)과 편집 버튼 자리 (창 좌표) */
    private final android.graphics.Rect pagerWin = new android.graphics.Rect(), editWin = new android.graphics.Rect();

    private void readGeometry(View panel) {
        try {
            View pager = findByClass(panel, "SubscreenPagedTileLayout");
            if (pager != null) {
                int[] l = new int[2];
                pager.getLocationInWindow(l);
                pagerWin.set(l[0], l[1], l[0] + pager.getWidth(), l[1] + pager.getHeight());
            }
            View b = CoverQs.editButtonOf(panel);
            if (b != null && b.isShown()) {
                int[] l = new int[2];
                b.getLocationInWindow(l);
                editWin.set(l[0], l[1], l[0] + b.getWidth(), l[1] + b.getHeight());
            }
            CoverQs.log("cover editor geometry: pager=" + pagerWin + " edit=" + editWin);
        } catch (Throwable t) {
            CoverQs.log("cover editor geometry: " + t);
        }
    }

    private static View findByClass(View v, String simpleName) {
        if (v.getClass().getSimpleName().equals(simpleName)) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View f = findByClass(g.getChildAt(i), simpleName);
                if (f != null) return f;
            }
        }
        return null;
    }

    private void measureAreas() {
        dp = getResources().getDisplayMetrics().density;
        float w = getWidth(), h = usableBottom();
        float pad = 12 * dp;
        float bh = 32 * dp, top = 10 * dp;
        Paint t = textPaint(14, true);
        float dw = t.measureText(CoverQs.Labels.done()) + 32 * dp;
        doneBtn.set(w - pad - dw, top, w - pad, top + bh);
        float rw = t.measureText(CoverQs.Labels.reset()) + 32 * dp;
        resetBtn.set(pad, top, pad + rw, top + bh);
        hintY = doneBtn.bottom + 20 * dp;
        int[] me = new int[2];
        getLocationInWindow(me);
        float addH = 34 * dp;
        String addLabel = CoverQs.Labels.addItem();
        float aw = textPaint(14, true).measureText(addLabel) + 44 * dp;
        float gridTop = hintY + 10 * dp;
        float gridBottom;
        if (!pagerWin.isEmpty()) {
            // 순정 패널 버튼 영역 아래 끝까지 (플립5 커버는 그 아래 오른쪽이 카메라)
            gridBottom = pagerWin.bottom - me[1] - 14 * dp;
        } else {
            gridBottom = h - addH - 22 * dp;
        }
        if (!editWin.isEmpty()) {
            // "항목 추가"는 편집 버튼 자리(왼쪽 아래, 보이는 곳)에
            float cy = editWin.centerY() - me[1];
            float left = editWin.left - me[0];
            addBtn.set(left, cy - addH / 2, left + aw, cy + addH / 2);
        } else {
            addBtn.set(12 * dp, h - addH - 2 * dp, 12 * dp + aw, h - 2 * dp);
        }
        gridBottom = Math.min(gridBottom, addBtn.top - 14 * dp);
        cellW = (w - 2 * pad) / COLS;
        cellH = Math.min(cellW, (gridBottom - gridTop) / ROWS);
        float gw = cellW * COLS;
        gridArea.set((w - gw) / 2, gridTop, (w + gw) / 2, gridTop + cellH * ROWS);
        tileD = Math.min(cellW, cellH) * 0.84f;
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    private TextPaint textPaint(float sp, boolean bold) {
        text.setTextSize(sp * getResources().getDisplayMetrics().scaledDensity);
        text.setTypeface(Typeface.create("sec", bold ? Typeface.BOLD : Typeface.NORMAL));
        text.setColor(0xFFFFFFFF);
        return text;
    }

    private void pill(Canvas c, RectF r, String label, int bg) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(bg);
        c.drawRoundRect(r, r.height() / 2, r.height() / 2, paint);
        Paint t = textPaint(14, true);
        c.drawText(label, r.centerX() - t.measureText(label) / 2, r.centerY() - (t.ascent() + t.descent()) / 2, t);
    }

    /* ---------- 그리기 ---------- */
    private boolean addMode;
    private float pageOffset;
    private int curPage;
    private float addScroll;

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        if (getWidth() == 0) return;
        measureAreas();
        layoutItems();
        if (addMode) {
            drawAddSheet(c);
            return;
        }
        float w = getWidth();

        pill(c, resetBtn, CoverQs.Labels.reset(), 0x33FFFFFF);
        pill(c, doneBtn, CoverQs.Labels.done(), 0x33FFFFFF);
        Paint t = textPaint(13, false);
        t.setColor(0xCCFFFFFF);
        String hint = CoverQs.Labels.reorderHint();
        String h = TextUtils.ellipsize(hint, text, w - 24 * dp, TextUtils.TruncateAt.END).toString();
        c.drawText(h, (w - t.measureText(h)) / 2, hintY, t);

        c.save();
        c.clipRect(0, gridArea.top - 12 * dp, w, gridArea.bottom + 4 * dp);
        // 스크롤 막대 (내용이 넘칠 때)
        if (maxGridScroll() > 0) {
            float track = gridArea.height(), thumb = Math.max(24 * dp, track * gridArea.height() / (contentRows * cellH));
            float ty = gridArea.top + (track - thumb) * (gridScroll / maxGridScroll());
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x55FFFFFF);
            c.drawRoundRect(new RectF(w - 5 * dp, ty, w - 2 * dp, ty + thumb), 2 * dp, 2 * dp, paint);
        }
        for (Slot s : slots) {
            gridScroll = Math.max(0, Math.min(maxGridScroll(), gridScroll));
            float left = gridArea.left + s.x * cellW, top = gridArea.top + s.y * cellH - gridScroll;
            s.rect.set(left, top, left + span(s.item) * cellW, top + rows(s.item) * cellH);
            if (s.rect.bottom < gridArea.top - 12 * dp || s.rect.top > gridArea.bottom + 4 * dp) continue;
            if (drag != null && s.item == drag) continue;
            drawEditTile(c, s.item, s.rect, 1f);
        }
        c.restore();

        drawAddButton(c);

        if (drag != null) {
            RectF r = new RectF(dragX - span(drag) * cellW / 2, dragY - rows(drag) * cellH / 2,
                    dragX + span(drag) * cellW / 2, dragY + rows(drag) * cellH / 2);
            drawEditTile(c, drag, r, 1.08f);
        }
    }

    /** 내부 화면 편집과 같은 모양: 원형(켜짐 흰색) / 넓으면 알약 + 아이콘·이름, 왼쪽 위 − 배지, 오른쪽 아래 크기 손잡이 */
    private void drawEditTile(Canvas c, Item it, RectF cell, float scale) {
        float d = tileD * scale;
        int sp = span(it);
        boolean tall = rows(it) > 1;
        boolean wide = sp > 1;
        float sideInset = (cellW - tileD) / 2;
        float vInset = (cellH - tileD) / 2;
        RectF body = tall
                ? new RectF(cell.left + sideInset, cell.top + vInset, cell.right - sideInset, cell.bottom - vInset)
                : wide
                ? new RectF(cell.left + sideInset, cell.centerY() - d / 2, cell.right - sideInset, cell.centerY() + d / 2)
                : new RectF(cell.centerX() - d / 2, cell.centerY() - d / 2, cell.centerX() + d / 2, cell.centerY() + d / 2);
        boolean special = CoverQs.isSpecial(it.spec);
        boolean vertical = sp == 1 && tall; // 세운 밝기
        float rad = vertical ? body.width() / 2 : tall ? Math.min(d / 2, 24 * dp) : d / 2;
        paint.setStyle(Paint.Style.FILL);
        boolean big = wide || tall;
        // 1×1 은 원(켜짐 흰색), 나머지는 내부 화면처럼 연한 알약 위에 동그라미 아이콘
        paint.setColor(!big && it.on ? 0xFFF5F5F5 : 0x40FFFFFF);
        c.drawRoundRect(body, rad, rad, paint);

        int fg = !special && it.on ? 0xFF1A1A1A : 0xFFFFFFFF;
        if (special) {
            float is = Math.min(d * 0.42f, 22 * dp);
            float ix, iy;
            if (vertical) {
                ix = body.centerX() - is / 2;
                iy = body.bottom - body.width() / 2 - is / 2;
            } else if (tall) {
                ix = body.left + 16 * dp;
                iy = body.top + 16 * dp;
            } else {
                ix = body.left + d * 0.3f;
                iy = body.centerY() - is / 2;
            }
            if (CoverQs.MEDIA.equals(it.spec)) drawNote(c, ix + is / 2, iy + is / 2, is);
            else drawSun(c, ix + is / 2, iy + is / 2, is);
            if (!vertical) {
                Paint t = textPaint(13, true);
                t.setColor(0xFFFFFFFF);
                float tx = tall ? body.left + 16 * dp : ix + is + 8 * dp;
                float ty = tall ? body.bottom - 16 * dp : body.centerY() - (t.ascent() + t.descent()) / 2;
                String l = TextUtils.ellipsize(it.label, text, body.right - tx - 14 * dp, TextUtils.TruncateAt.END).toString();
                c.drawText(l, tx, ty, t);
            }
        } else if (big) {
            float cd = d * 0.84f;
            float pad = tall ? 10 * dp : (d - cd) / 2;
            float cx = body.left + pad + cd / 2;
            float cy = tall ? body.top + pad + cd / 2 : body.centerY();
            paint.setColor(it.on ? 0xFFF5F5F5 : 0x33FFFFFF);
            c.drawCircle(cx, cy, cd / 2, paint);
            float is = cd * 0.46f;
            if (it.icon != null) drawIcon(c, it.icon, cx - is / 2, cy - is / 2, is, it.on ? 0xFF1A1A1A : 0xFFFFFFFF);
            Paint t = textPaint(13, true);
            t.setColor(0xFFFFFFFF);
            float tx = tall ? body.left + 16 * dp : cx + cd / 2 + 8 * dp;
            float ty = tall ? body.bottom - 16 * dp : body.centerY() - (t.ascent() + t.descent()) / 2;
            String l = TextUtils.ellipsize(it.label, text, body.right - tx - 14 * dp, TextUtils.TruncateAt.END).toString();
            c.drawText(l, tx, ty, t);
        } else if (it.icon != null) {
            float is = d * 0.40f;
            drawIcon(c, it.icon, body.centerX() - is / 2, body.centerY() - is / 2, is, fg);
        } else {
            Paint t = textPaint(10, false);
            t.setColor(fg);
            String l = TextUtils.ellipsize(it.label, text, d - 8 * dp, TextUtils.TruncateAt.END).toString();
            c.drawText(l, body.centerX() - t.measureText(l) / 2, body.centerY() - (t.ascent() + t.descent()) / 2, t);
        }
        // 크기 손잡이 (오른쪽 아래 호)
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3 * dp);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(0xE6FFFFFF);
        float hr = Math.min(rad, d / 2) + 3 * dp;
        RectF arc = new RectF(body.right - 2 * hr + 3 * dp, body.bottom - 2 * hr + 3 * dp, body.right + 3 * dp, body.bottom + 3 * dp);
        c.drawArc(arc, 20, 50, false, paint);
        paint.setStyle(Paint.Style.FILL);
        // − 배지 (왼쪽 위)
        float br = 8.5f * dp, bx = body.left + br * 0.35f, by = body.top + br * 0.35f;
        paint.setColor(0xFFFAFAFA);
        c.drawCircle(bx, by, br, paint);
        paint.setColor(0xFFE5484D);
        paint.setStrokeWidth(2.2f * dp);
        c.drawLine(bx - br * 0.45f, by, bx + br * 0.45f, by, paint);
    }

    /** 이 칸의 크기 손잡이(오른쪽 아래) 영역인지 */
    private boolean onHandle(Slot s, float x, float y) {
        float sideInset = (cellW - tileD) / 2;
        float right = s.rect.right - sideInset;
        float bottom = rows(s.item) > 1 ? s.rect.bottom - (cellH - tileD) / 2 : s.rect.centerY() + tileD / 2;
        float r = 18 * dp;
        return Math.abs(x - right) < r && Math.abs(y - bottom) < r;
    }

    private void drawIcon(Canvas c, Drawable icon, float l, float t, float s, int tint) {
        icon.setBounds((int) l, (int) t, (int) (l + s), (int) (t + s));
        icon.setTint(tint);
        icon.draw(c);
    }

    private void drawNote(Canvas c, float cx, float cy, float s) {
        paint.setColor(0xFFFFFFFF);
        paint.setStyle(Paint.Style.FILL);
        c.drawCircle(cx - s * 0.15f, cy + s * 0.28f, s * 0.2f, paint);
        paint.setStrokeWidth(2.2f * dp);
        c.drawLine(cx + s * 0.04f, cy + s * 0.28f, cx + s * 0.04f, cy - s * 0.45f, paint);
        c.drawLine(cx + s * 0.04f, cy - s * 0.45f, cx + s * 0.35f, cy - s * 0.25f, paint);
    }

    private void drawSun(Canvas c, float cx, float cy, float s) {
        paint.setColor(0xFFFFFFFF);
        paint.setStyle(Paint.Style.FILL);
        c.drawCircle(cx, cy, s * 0.22f, paint);
        paint.setStrokeWidth(1.8f * dp);
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 8; i++) {
            double a = Math.PI / 4 * i;
            float r1 = s * 0.34f, r2 = s * 0.48f;
            c.drawLine(cx + (float) Math.cos(a) * r1, cy + (float) Math.sin(a) * r1,
                    cx + (float) Math.cos(a) * r2, cy + (float) Math.sin(a) * r2, paint);
        }
    }

    private void drawAddButton(Canvas c) {
        String label = CoverQs.Labels.addItem();
        Paint t = textPaint(14, true);
        float r = 9 * dp;
        float total = 2 * r + 8 * dp + t.measureText(label);
        float x = addBtn.centerX() - total / 2, cy = addBtn.centerY();
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.6f * dp);
        paint.setColor(0xFFFFFFFF);
        c.drawCircle(x + r, cy, r, paint);
        c.drawLine(x + r - r * 0.5f, cy, x + r + r * 0.5f, cy, paint);
        c.drawLine(x + r, cy - r * 0.5f, x + r, cy + r * 0.5f, paint);
        paint.setStyle(Paint.Style.FILL);
        c.drawText(label, x + 2 * r + 8 * dp, cy - (t.ascent() + t.descent()) / 2, t);
    }

    /* ---------- 항목 추가 화면 ---------- */
    private final RectF addArea = new RectF();
    private float addCellW, addCellH;

    private void drawAddSheet(Canvas c) {
        float w = getWidth(), h = usableBottom();
        Paint t = textPaint(17, true);
        c.drawText(CoverQs.Labels.addItem(), 16 * dp, doneBtn.centerY() - (t.ascent() + t.descent()) / 2, t);
        pill(c, doneBtn, CoverQs.Labels.done(), 0x33FFFFFF);
        int[] me = new int[2];
        getLocationInWindow(me);
        float bottom = pagerWin.isEmpty() ? h : Math.min(h, pagerWin.bottom - me[1]);
        addArea.set(12 * dp, doneBtn.bottom + 14 * dp, w - 12 * dp, bottom);
        addCellW = addArea.width() / COLS;
        addCellH = addCellW * 1.15f;
        int rows = (avail.size() + COLS - 1) / COLS;
        float maxScroll = Math.max(0, rows * addCellH - addArea.height());
        addScroll = Math.max(0, Math.min(maxScroll, addScroll));
        c.save();
        c.clipRect(0, addArea.top, w, addArea.bottom);
        float d = Math.min(addCellW, addCellH) * 0.66f;
        for (int i = 0; i < avail.size(); i++) {
            Item it = avail.get(i);
            float cx = addArea.left + (i % COLS + 0.5f) * addCellW;
            float top = addArea.top + (i / COLS) * addCellH - addScroll;
            if (top + addCellH < addArea.top || top > addArea.bottom) continue;
            float cy = top + d / 2 + 4 * dp;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x40FFFFFF);
            c.drawCircle(cx, cy, d / 2, paint);
            float is = d * 0.44f;
            if (CoverQs.MEDIA.equals(it.spec)) drawNote(c, cx, cy, is);
            else if (CoverQs.BRIGHTNESS.equals(it.spec)) drawSun(c, cx, cy, is);
            else if (it.icon != null) drawIcon(c, it.icon, cx - is / 2, cy - is / 2, is, 0xFFFFFFFF);
            Paint lt = textPaint(11, false);
            lt.setColor(0xDDFFFFFF);
            String l = TextUtils.ellipsize(it.label, text, addCellW - 4 * dp, TextUtils.TruncateAt.END).toString();
            c.drawText(l, cx - lt.measureText(l) / 2, cy + d / 2 + 14 * dp, lt);
            // + 배지
            float br = 9 * dp, bx = cx - d / 2 + br * 0.5f, by = cy - d / 2 + br * 0.5f;
            paint.setColor(0xFF3E91FF);
            c.drawCircle(bx, by, br, paint);
            paint.setColor(0xFFFFFFFF);
            paint.setStrokeWidth(2.2f * dp);
            paint.setStrokeCap(Paint.Cap.ROUND);
            c.drawLine(bx - br * 0.45f, by, bx + br * 0.45f, by, paint);
            c.drawLine(bx, by - br * 0.45f, bx, by + br * 0.45f, paint);
        }
        c.restore();
    }

    /* ---------- 터치 ---------- */
    private static final int T_NONE = 0, T_GRID = 1, T_PAGE = 3, T_DRAG = 5, T_BTN = 6, T_ADD = 7, T_ADDSCROLL = 8, T_RESIZE = 9;
    private Item resizing;
    private float resizeLeft, resizeTop;
    private int touch = T_NONE;
    private float downX, downY, lastY, dragX, dragY;
    private Item drag;
    private Runnable longPress, edgeFlip;
    private int edgeSide;

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        float x = ev.getX(), y = ev.getY();
        int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = x;
                downY = lastY = y;
                if (addMode) {
                    touch = doneBtn.contains(x, y) ? T_BTN : addArea.contains(x, y) ? T_ADD : T_NONE;
                } else if (doneBtn.contains(x, y) || resetBtn.contains(x, y) || addBtn.contains(x, y)) {
                    touch = T_BTN;
                } else if (y >= gridArea.top - 12 * dp && y <= gridArea.bottom + 14 * dp) {
                    touch = T_GRID;
                    Slot h = null;
                    for (Slot sl : slots) if (sl.page == curPage && onHandle(sl, x, y)) h = sl;
                    if (h != null) {
                        touch = T_RESIZE;
                        resizing = h.item;
                        resizeLeft = h.rect.left;
                        resizeTop = h.rect.top;
                        return true;
                    }
                    Slot s = slotAt(x, y);
                    if (s != null) {
                        final Item it = s.item;
                        longPress = () -> startDrag(it);
                        postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                    }
                } else {
                    touch = T_NONE;
                }
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = x - downX, dy = y - downY;
                if (touch == T_RESIZE) {
                    resizeTo(x, y);
                    return true;
                }
                if (touch == T_DRAG) {
                    dragX = x;
                    dragY = y;
                    reorderTo(x, y);
                    edgeHold(y);
                    invalidate();
                } else if (touch == T_GRID && Math.hypot(dx, dy) > slop) {
                    cancelLong();
                    touch = Math.abs(dy) > Math.abs(dx) ? T_PAGE : T_NONE; // 세로 스크롤
                } else if (touch == T_ADD && Math.abs(dy) > slop) {
                    touch = T_ADDSCROLL;
                }
                if (touch == T_PAGE) {
                    gridScroll = Math.max(0, Math.min(maxGridScroll(), gridScroll - (y - lastY)));
                    invalidate();
                } else if (touch == T_ADDSCROLL) {
                    addScroll -= y - lastY;
                    invalidate();
                }
                lastY = y;
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                cancelLong();
                cancelEdge();
                boolean up = ev.getActionMasked() == MotionEvent.ACTION_UP;
                float dx = x - downX;
                boolean tap = up && Math.hypot(dx, y - downY) < slop;
                switch (touch) {
                    case T_BTN:
                        if (!tap) break;
                        if (doneBtn.contains(x, y)) {
                            if (addMode) {
                                addMode = false;
                                invalidate();
                            } else {
                                close(null, true);
                            }
                        } else if (!addMode && resetBtn.contains(x, y)) {
                            reset();
                        } else if (!addMode && addBtn.contains(x, y)) {
                            addMode = true;
                            addScroll = 0;
                            invalidate();
                        }
                        break;
                    case T_GRID:
                        if (tap) {
                            Slot s = slotAt(x, y);
                            if (s != null) remove(s.item);
                        }
                        break;
                    case T_ADD:
                        if (tap) {
                            Item a = addItemAt(x, y);
                            if (a != null) add(a);
                        }
                        break;
                    case T_PAGE:
                        break;
                    case T_RESIZE:
                        resizing = null;
                        invalidate();
                        break;
                    case T_DRAG:
                        drag = null;
                        goPage(curPage);
                        invalidate();
                        break;
                    default:
                        break;
                }
                touch = T_NONE;
                return true;
            }
            default:
                return true;
        }
    }

    /**
     * 손잡이를 끈 위치까지 크기 (줄×칸). 내부 화면처럼:
     * 일반 1×1~1×4, 2×2~2×4 / 미디어 1×2~1×4, 2×2~2×4 / 밝기 가로 1×2~1×4, 세로 2×1~4×1.
     */
    private void resizeTo(float x, float y) {
        Item it = resizing;
        if (it == null) return;
        int c = Math.max(1, Math.min(COLS, Math.round((x - resizeLeft) / cellW + 0.25f)));
        int r = Math.max(1, Math.min(4, Math.round((y - resizeTop) / cellH + 0.2f)));
        if (CoverQs.BRIGHTNESS.equals(it.spec)) {
            // 아래로 끌면 세로 막대, 아니면 가로
            if (r >= 2) c = 1;
            else c = Math.max(2, c);
        } else {
            r = CoverQs.MEDIA.equals(it.spec) ? 1 : Math.min(2, r); // 미디어는 순정 플레이어라 1줄
            if (CoverQs.MEDIA.equals(it.spec) || r > 1) c = Math.max(2, c);
        }
        if (c != span(it) || r != rows(it)) {
            spanOf.put(it.spec, c);
            rowsOf.put(it.spec, r);
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            layoutItems();
            invalidate();
        }
    }

    private Slot slotAt(float x, float y) {
        for (Slot s : slots) {
            if (s.page == curPage && s.rect.contains(x, y)) return s;
        }
        return null;
    }

    private Item addItemAt(float x, float y) {
        int col = (int) ((x - addArea.left) / addCellW);
        int row = (int) ((y - addArea.top + addScroll) / addCellH);
        int i = row * COLS + col;
        return col >= 0 && col < COLS && i >= 0 && i < avail.size() ? avail.get(i) : null;
    }

    private void startDrag(Item it) {
        if (touch != T_GRID) return;
        touch = T_DRAG;
        drag = it;
        dragX = downX;
        dragY = downY;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        invalidate();
    }

    /** 손가락 아래 칸의 버튼 자리로 옮김. 빈 칸이면 그 페이지 마지막 뒤로. */
    private void reorderTo(float x, float y) {
        int from = items.indexOf(drag);
        if (from < 0) return;
        int target = -1;
        Slot last = null;
        for (Slot s : slots) {
            if (s.page != curPage) continue;
            if (s.item != drag) last = s;
            if (s.item != drag && s.rect.contains(x, y)) {
                target = s.index;
                break;
            }
        }
        if (target < 0) {
            if (last == null || y < gridArea.top || y > gridArea.bottom) return;
            boolean after = y > last.rect.bottom || (y > last.rect.top && x > last.rect.right);
            if (!after) return;
            target = last.index + (last.index < from ? 1 : 0);
        }
        if (target == from || target < 0 || target > items.size() - 1) return;
        items.remove(from);
        items.add(target, drag);
        layoutItems();
    }

    /** 끄는 중 그리드 위/아래 끝에 가까우면 그쪽으로 스크롤 */
    private void edgeHold(float y) {
        float edge = 28 * dp;
        int side = y < gridArea.top + edge ? -1 : y > gridArea.bottom - edge ? 1 : 0;
        if (side == edgeSide) return;
        cancelEdge();
        edgeSide = side;
        if (side == 0) return;
        edgeFlip = new Runnable() {
            @Override
            public void run() {
                if (drag == null || edgeSide == 0) return;
                float before = gridScroll;
                gridScroll = Math.max(0, Math.min(maxGridScroll(), gridScroll + edgeSide * 6 * dp));
                if (gridScroll != before) {
                    reorderTo(dragX, dragY);
                    invalidate();
                }
                postOnAnimation(this);
            }
        };
        postOnAnimation(edgeFlip);
    }

    private void cancelEdge() {
        if (edgeFlip != null) removeCallbacks(edgeFlip);
        edgeFlip = null;
        edgeSide = 0;
    }

    private void cancelLong() {
        if (longPress != null) removeCallbacks(longPress);
        longPress = null;
    }

    private ValueAnimator pageAnim;

    private void goPage(int target) {
        target = Math.max(0, Math.min(pageCount - 1, target));
        curPage = target;
        if (pageAnim != null) pageAnim.cancel();
        pageAnim = ValueAnimator.ofFloat(pageOffset, target);
        pageAnim.setDuration(240);
        pageAnim.setInterpolator(new DecelerateInterpolator(1.6f));
        pageAnim.addUpdateListener(a -> {
            pageOffset = (float) a.getAnimatedValue();
            invalidate();
        });
        pageAnim.start();
    }

    private void remove(Item it) {
        items.remove(it);
        rebuildAvail();
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        layoutItems();
        goPage(curPage);
    }

    /** 끝에 추가하고 편집 화면으로 돌아가 그 페이지를 보여줌 (칸이 넘치면 다음 페이지) */
    private void add(Item it) {
        items.add(it);
        if (!spanOf.containsKey(it.spec)) spanOf.put(it.spec, it.span);
        if (!rowsOf.containsKey(it.spec)) rowsOf.put(it.spec, 1);
        rebuildAvail();
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        addMode = false;
        layoutItems();
        for (Slot s : slots) {
            if (s.item != it) continue;
            float bottom = (s.y + 1) * cellH;
            if (bottom - gridScroll > gridArea.height()) gridScroll = bottom - gridArea.height();
        }
        invalidate();
    }

    private void reset() {
        try {
            items.clear();
            for (Object s : (List<?>) Refl.callMethod(host, "getDefaultTileList")) items.add(itemFor(String.valueOf(s)));
            rebuildAvail();
            gridScroll = 0;
            invalidate();
        } catch (Throwable t) {
            CoverQs.log("cover editor reset: " + t);
        }
    }
}
