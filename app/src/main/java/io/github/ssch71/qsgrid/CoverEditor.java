/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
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
 * 커버 화면 퀵패널 편집 화면. 순정 편집처럼 위에 지금 버튼(페이지), 아래에 추가할 수 있는 버튼.
 * - 위 버튼 탭: 빼기 / 길게 눌러 끌기: 순서 바꾸기 (좌우 끝에 대면 페이지 넘김) / 좌우 스와이프: 페이지
 * - 아래 버튼 탭: 끝에 추가 (칸이 넘치면 다음 페이지로)
 * - 완료: 커버 호스트의 changeTilesByUser 로 저장 / 초기화: getDefaultTileList
 * 페이지 나누기는 CoverQs.distribute 와 같은 규칙 (미디어·밝기는 첫 페이지, 4x4 칸).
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
            // 창 전체를 덮도록 가장 바깥 FrameLayout 에 붙임
            ViewGroup root = null;
            for (android.view.ViewParent p = panel.getParent(); p instanceof ViewGroup; p = p.getParent()) {
                if (p instanceof android.widget.FrameLayout) root = (ViewGroup) p;
            }
            if (root == null && panel.getRootView() instanceof ViewGroup) root = (ViewGroup) panel.getRootView();
            if (root == null) return;
            CoverEditor e = new CoverEditor(panel.getContext(), panel, host);
            root.addView(e, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            e.setAlpha(0f);
            e.animate().alpha(1f).setDuration(150).start();
            current = new WeakReference<>(e);
            CoverQs.log("cover editor opened: " + e.items.size() + " tiles, " + e.avail.size()
                    + " available, root=" + root.getClass().getSimpleName());
        } catch (Throwable t) {
            CoverQs.log("cover editor open failed: " + t);
        }
    }

    static void close(View panel, boolean save) {
        CoverEditor e = current.get();
        if (e == null || (panel != null && e.panel.get() != panel)) return;
        current = new WeakReference<>(null);
        if (save) e.save();
        e.animate().alpha(0f).setDuration(120).withEndAction(() -> {
            if (e.getParent() instanceof ViewGroup) ((ViewGroup) e.getParent()).removeView(e);
        }).start();
    }

    /* ---------- 모델 ---------- */
    static final class Item {
        final String spec;
        final CharSequence label;
        final Drawable icon;
        final int span;

        Item(String spec, CharSequence label, Drawable icon, int span) {
            this.spec = spec;
            this.label = label;
            this.icon = icon;
            this.span = span;
        }
    }

    private final WeakReference<View> panel;
    private final Object host;
    private final List<String> original;
    private final List<Item> items = new ArrayList<>();
    private final List<Item> avail = new ArrayList<>();
    private final Map<String, Item> known = new HashMap<>();
    private final int brightnessSpan;

    private static final int COLS = 4, ROWS = 4;

    private CoverEditor(Context ctx, View panel, Object host) {
        super(ctx);
        this.panel = new WeakReference<>(panel);
        this.host = host;
        setClickable(true);
        setFocusable(true);
        setBackgroundColor(0xF2111111);

        int bs = 3;
        try {
            Class<?> rune = Class.forName("com.android.systemui.QpRune", false, host.getClass().getClassLoader());
            if (!Refl.getStaticBooleanField(rune, "QUICK_SUBSCREEN_PANEL_QUICKSHARE")) bs = 4;
        } catch (Throwable ignored) {
        }
        brightnessSpan = bs;

        // 지금 커버 버튼 (상태가 있는 타일)
        Collection<?> tiles = (Collection<?>) Refl.callMethod(host, "getTiles");
        for (Object t : tiles) learn(t);
        original = new ArrayList<>();
        for (Object s : (List<?>) Refl.callMethod(host, "getSpecs")) original.add(String.valueOf(s));
        for (String s : original) items.add(itemFor(s));

        // 추가할 수 있는 버튼: 메인 퀵패널 타일 중 커버에서 쓸 수 있는 것 + 미디어/밝기
        Object main = CoverQs.mainHost.get();
        if (main != null) {
            try {
                for (Object t : (Collection<?>) Refl.callMethod(main, "getTiles")) learn(t);
            } catch (Throwable t) {
                CoverQs.log("cover editor main tiles: " + t);
            }
        }
        for (Object s : (List<?>) Refl.callMethod(host, "getDefaultTileList")) itemFor(String.valueOf(s));
        itemFor(CoverQs.MEDIA);
        itemFor(CoverQs.BRIGHTNESS);
        rebuildAvail();
    }

    private void learn(Object tile) {
        try {
            String spec = (String) Refl.callMethod(tile, "getTileSpec");
            if (spec == null || known.containsKey(spec) && known.get(spec).icon != null) return;
            CharSequence label = null;
            Drawable icon = null;
            Object state = Refl.callMethod(tile, "getState");
            if (state != null) {
                try {
                    label = (CharSequence) Refl.getObjectField(state, "label");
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
            known.put(spec, new Item(spec, TextUtils.isEmpty(label) ? spec : label, icon, 1));
        } catch (Throwable t) {
            CoverQs.log("cover editor tile: " + t);
        }
    }

    private Item itemFor(String spec) {
        Item k = known.get(spec);
        if (k != null && (k.span > 1 || !CoverQs.isSpecial(spec))) return k;
        Item it;
        if (CoverQs.MEDIA.equals(spec)) it = new Item(spec, CoverQs.Labels.media(), null, 3);
        else if (CoverQs.BRIGHTNESS.equals(spec)) it = new Item(spec, CoverQs.Labels.brightness(), null, brightnessSpan);
        else it = k != null ? k : new Item(spec, spec, null, 1);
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
                if (i.icon == null) continue; // 그릴 수 없는 건 빼기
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

    private void save() {
        List<String> now = new ArrayList<>();
        for (Item i : items) now.add(i.spec);
        if (now.equals(original)) return;
        try {
            Refl.callMethod(host, "changeTilesByUser", new ArrayList<>(original), now);
            CoverQs.log("cover tiles saved: " + now);
        } catch (Throwable t) {
            CoverQs.log("cover tiles save failed: " + t);
        }
    }

    /* ---------- 배치 (CoverQs.distribute 와 같은 규칙) ---------- */
    static final class Slot {
        Item item;
        int index, page, x, y;
        final RectF rect = new RectF();
    }

    private final List<Slot> slots = new ArrayList<>();
    private int pageCount = 1;

    private void layoutItems() {
        slots.clear();
        int cells = COLS * ROWS, specialSpan = 0;
        for (Item i : items) if (CoverQs.isSpecial(i.spec)) specialSpan += i.span;
        int cap = Math.max(0, cells - specialSpan);
        int page = 0, used = 0;
        int[] cx = new int[64], cy = new int[64];
        for (int idx = 0; idx < items.size(); idx++) {
            Item it = items.get(idx);
            int p;
            if (CoverQs.isSpecial(it.spec)) {
                p = 0;
            } else {
                if (used >= cap) {
                    page++;
                    used = 0;
                    cap = cells;
                }
                p = page;
                used++;
            }
            if (p >= cx.length) break;
            if (cx[p] + it.span > COLS) {
                cx[p] = 0;
                cy[p]++;
            }
            Slot s = new Slot();
            s.item = it;
            s.index = idx;
            s.page = p;
            s.x = cx[p];
            s.y = cy[p];
            slots.add(s);
            cx[p] += it.span;
            if (cx[p] >= COLS) {
                cx[p] = 0;
                cy[p]++;
            }
        }
        pageCount = Math.max(1, page + 1);
        if (curPage > pageCount - 1) curPage = pageCount - 1;
    }

    /* ---------- 치수 ---------- */
    private float dp;
    private final RectF gridArea = new RectF(), stripArea = new RectF(), doneBtn = new RectF(), resetBtn = new RectF();
    private float cellW, cellH, tileD, stripItemW;

    private float usableBottom = -1;

    /** 가로 전체가 보이는 가장 아래 y (플립5/6 커버는 오른쪽 아래가 카메라로 잘림) */
    private float usableBottom() {
        if (usableBottom >= 0) return usableBottom;
        float w = getWidth(), h = getHeight();
        CoverQs.Visible vis = new CoverQs.Visible(this);
        float result = h;
        if (vis.known()) {
            float step = 4 * dp;
            for (float y = h - 1; y > h * 0.5f; y -= step) {
                boolean all = true;
                for (float x = 12 * dp; x <= w - 12 * dp; x += step) {
                    if (!vis.ok(x, y)) { all = false; break; }
                }
                if (all) { result = y; break; }
            }
        } else {
            result = h * 0.8f; // 모양을 못 읽으면 아래 20% 비움
        }
        usableBottom = result;
        CoverQs.log("cover editor usable bottom " + (int) result + "/" + (int) h);
        return result;
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        usableBottom = -1;
    }

    private void measureAreas() {
        dp = getResources().getDisplayMetrics().density;
        float w = getWidth(), h = usableBottom();
        float pad = 14 * dp;
        float header = 44 * dp;
        float strip = 84 * dp;
        float dots = 16 * dp;
        gridArea.set(pad, header, w - pad, h - strip - dots - 6 * dp);
        stripArea.set(0, h - strip, w, h - 6 * dp);
        cellW = gridArea.width() / COLS;
        cellH = gridArea.height() / ROWS;
        tileD = Math.min(cellW, cellH) * 0.74f;
        stripItemW = 64 * dp;
        float bh = 28 * dp;
        float cyH = header / 2f + 2 * dp;
        float dw = textPaint(13, true).measureText(CoverQs.Labels.done()) + 28 * dp;
        doneBtn.set(w - pad - dw, cyH - bh / 2, w - pad, cyH + bh / 2);
        float rw = textPaint(13, false).measureText(CoverQs.Labels.reset()) + 20 * dp;
        resetBtn.set(doneBtn.left - 6 * dp - rw, cyH - bh / 2, doneBtn.left - 6 * dp, cyH + bh / 2);
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Paint textPaint(float sp, boolean bold) {
        text.setTextSize(sp * getResources().getDisplayMetrics().scaledDensity);
        text.setTypeface(Typeface.create("sec", bold ? Typeface.BOLD : Typeface.NORMAL));
        text.setColor(0xFFFFFFFF);
        return text;
    }

    /* ---------- 그리기 ---------- */
    private float pageOffset; // 보이는 페이지 (애니메이션 중엔 소수)
    private int curPage;
    private float stripScroll;

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        if (getWidth() == 0) return;
        measureAreas();
        layoutItems();

        // 머리
        Paint t = textPaint(17, true);
        c.drawText(CoverQs.Labels.edit(), 16 * dp, doneBtn.centerY() - (t.ascent() + t.descent()) / 2, t);
        paint.setColor(0xFF3E91FF);
        c.drawRoundRect(doneBtn, doneBtn.height() / 2, doneBtn.height() / 2, paint);
        t = textPaint(13, true);
        c.drawText(CoverQs.Labels.done(), doneBtn.centerX() - t.measureText(CoverQs.Labels.done()) / 2,
                doneBtn.centerY() - (t.ascent() + t.descent()) / 2, t);
        t = textPaint(13, false);
        t.setColor(0xCCFFFFFF);
        c.drawText(CoverQs.Labels.reset(), resetBtn.centerX() - t.measureText(CoverQs.Labels.reset()) / 2,
                resetBtn.centerY() - (t.ascent() + t.descent()) / 2, t);

        // 위: 지금 버튼 (페이지)
        float w = getWidth();
        c.save();
        c.clipRect(0, gridArea.top - 4 * dp, w, gridArea.bottom + 4 * dp);
        for (Slot s : slots) {
            float dx = (s.page - pageOffset) * w;
            float left = gridArea.left + s.x * cellW + dx, top = gridArea.top + s.y * cellH;
            s.rect.set(left, top, left + s.item.span * cellW, top + cellH);
            if (s.rect.right < 0 || s.rect.left > w) continue;
            if (drag != null && s.item == drag) continue;
            drawTile(c, s.item, s.rect, true, 1f);
        }
        c.restore();
        if (slots.isEmpty()) {
            t = textPaint(13, false);
            t.setColor(0x99FFFFFF);
            String h = CoverQs.Labels.hint();
            c.drawText(h, (w - t.measureText(h)) / 2, gridArea.centerY(), t);
        }

        // 페이지 점
        if (pageCount > 1) {
            float r = 3.5f * dp, gap = 8 * dp, total = pageCount * 2 * r + (pageCount - 1) * gap;
            float x = (w - total) / 2 + r, y = gridArea.bottom + 11 * dp;
            for (int i = 0; i < pageCount; i++) {
                paint.setColor(Math.round(pageOffset) == i ? 0xF0FFFFFF : 0x55FFFFFF);
                c.drawCircle(x, y, r, paint);
                x += 2 * r + gap;
            }
        }

        // 아래: 추가할 수 있는 버튼
        paint.setColor(0x22FFFFFF);
        c.drawRect(0, stripArea.top, w, stripArea.top + 1, paint);
        t = textPaint(11, false);
        t.setColor(0x99FFFFFF);
        c.drawText(CoverQs.Labels.available(), 16 * dp, stripArea.top + 15 * dp, t);
        c.save();
        c.clipRect(stripArea);
        float maxScroll = Math.max(0, avail.size() * stripItemW + 24 * dp - w);
        stripScroll = Math.max(0, Math.min(maxScroll, stripScroll));
        for (int i = 0; i < avail.size(); i++) {
            float left = 12 * dp + i * stripItemW - stripScroll;
            if (left + stripItemW < 0 || left > w) continue;
            RectF r = new RectF(left, stripArea.top + 20 * dp, left + stripItemW, stripArea.bottom);
            drawTile(c, avail.get(i), r, false, 0.86f);
        }
        c.restore();

        // 끌고 있는 버튼
        if (drag != null) {
            RectF r = new RectF(dragX - drag.span * cellW / 2, dragY - cellH / 2,
                    dragX + drag.span * cellW / 2, dragY + cellH / 2);
            drawTile(c, drag, r, true, 1.08f);
        }
    }

    private void drawTile(Canvas c, Item it, RectF cell, boolean removable, float scale) {
        float d = tileD * scale;
        float cx = cell.centerX(), cy = cell.top + d / 2 + (cell.height() - d) * 0.25f;
        boolean wide = it.span > 1 && removable;
        RectF body = wide
                ? new RectF(cell.left + cellW * 0.12f, cy - d / 2, cell.right - cellW * 0.12f, cy + d / 2)
                : new RectF(cx - d / 2, cy - d / 2, cx + d / 2, cy + d / 2);
        paint.setColor(0x40FFFFFF);
        c.drawRoundRect(body, d / 2, d / 2, paint);
        if (it.icon != null) {
            int s = (int) (d * 0.46f);
            int il = (int) (body.centerX() - s / 2f), itop = (int) (body.centerY() - s / 2f);
            if (wide) il = (int) (body.left + d * 0.3f);
            it.icon.setBounds(il, itop, il + s, itop + s);
            it.icon.setTint(0xFFFFFFFF);
            it.icon.draw(c);
        }
        Paint t = textPaint(wide ? 13 : 10, wide);
        String label = TextUtils.ellipsize(it.label, new android.text.TextPaint(t),
                wide ? body.width() - d * 0.6f : cell.width() - 4 * dp, TextUtils.TruncateAt.END).toString();
        if (wide) {
            float tx = it.icon != null ? body.left + d * 0.85f : body.centerX() - t.measureText(label) / 2;
            c.drawText(label, tx, body.centerY() - (t.ascent() + t.descent()) / 2, t);
        } else {
            t.setColor(0xDDFFFFFF);
            c.drawText(label, cx - t.measureText(label) / 2, body.bottom + 12 * dp, t);
        }
        // 빼기 / 더하기 표시
        float br = 8 * dp, bx = body.right - br * 0.6f, by = body.top + br * 0.6f;
        paint.setColor(removable ? 0xFF6E6E6E : 0xFF3E91FF);
        c.drawCircle(bx, by, br, paint);
        paint.setColor(0xFFFFFFFF);
        paint.setStrokeWidth(2 * dp);
        c.drawLine(bx - br * 0.5f, by, bx + br * 0.5f, by, paint);
        if (!removable) c.drawLine(bx, by - br * 0.5f, bx, by + br * 0.5f, paint);
    }

    /* ---------- 터치 ---------- */
    private static final int T_NONE = 0, T_GRID = 1, T_STRIP = 2, T_PAGE = 3, T_SCROLL = 4, T_DRAG = 5, T_BTN = 6;
    private int touch = T_NONE;
    private float downX, downY, lastX, dragX, dragY;
    private long downT;
    private Item drag;
    private Runnable longPress, edgeFlip;
    private int edgeSide;

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        float x = ev.getX(), y = ev.getY();
        int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                downX = lastX = x;
                downY = y;
                downT = SystemClock.uptimeMillis();
                if (doneBtn.contains(x, y) || resetBtn.contains(x, y)) {
                    touch = T_BTN;
                } else if (stripArea.contains(x, y)) {
                    touch = T_STRIP;
                } else if (y >= gridArea.top && y <= gridArea.bottom + 16 * dp) {
                    touch = T_GRID;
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
                if (touch == T_DRAG) {
                    dragX = x;
                    dragY = y;
                    reorderTo(x, y);
                    edgeHold(x);
                    invalidate();
                } else if (touch == T_GRID && Math.hypot(dx, dy) > slop) {
                    cancelLongPress2();
                    touch = Math.abs(dx) > Math.abs(dy) ? T_PAGE : T_NONE;
                } else if (touch == T_STRIP && Math.abs(dx) > slop) {
                    touch = T_SCROLL;
                }
                if (touch == T_PAGE) {
                    pageOffset = curPage - dx / getWidth();
                    pageOffset = Math.max(-0.15f, Math.min(pageCount - 0.85f, pageOffset));
                    invalidate();
                } else if (touch == T_SCROLL) {
                    stripScroll -= x - lastX;
                    invalidate();
                }
                lastX = x;
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                cancelLongPress2();
                cancelEdge();
                boolean up = ev.getActionMasked() == MotionEvent.ACTION_UP;
                float dx = x - downX;
                boolean tap = up && Math.hypot(dx, y - downY) < slop;
                switch (touch) {
                    case T_BTN:
                        if (tap && doneBtn.contains(x, y)) close(null, true);
                        else if (tap && resetBtn.contains(x, y)) reset();
                        break;
                    case T_GRID:
                        if (tap) {
                            Slot s = slotAt(x, y);
                            if (s != null) remove(s.item);
                        }
                        break;
                    case T_STRIP:
                        if (tap) {
                            Item a = availAt(x);
                            if (a != null) add(a);
                        }
                        break;
                    case T_PAGE: {
                        int target = curPage;
                        if (up && dx < -getWidth() * 0.18f) target++;
                        else if (up && dx > getWidth() * 0.18f) target--;
                        goPage(target);
                        break;
                    }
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

    private Slot slotAt(float x, float y) {
        for (Slot s : slots) {
            if (s.page == curPage && s.rect.contains(x, y)) return s;
        }
        return null;
    }

    private Item availAt(float x) {
        int i = (int) ((x - 12 * dp + stripScroll) / stripItemW);
        return i >= 0 && i < avail.size() ? avail.get(i) : null;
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
            float lastBottom = last.rect.bottom, lastRight = last.rect.right;
            boolean after = y > lastBottom || (y > last.rect.top && x > lastRight);
            if (!after) return;
            target = last.index + (last.index < from ? 1 : 0);
        }
        if (target == from || target < 0 || target > items.size() - 1) return;
        items.remove(from);
        items.add(target, drag);
    }

    private void edgeHold(float x) {
        float edge = 24 * dp;
        int side = x < edge ? -1 : x > getWidth() - edge ? 1 : 0;
        if (side == edgeSide) return;
        cancelEdge();
        edgeSide = side;
        if (side == 0) return;
        edgeFlip = () -> {
            int target = curPage + side;
            // 마지막 페이지 오른쪽: 새 페이지(끝)로 보냄
            if (target >= pageCount && drag != null && !CoverQs.isSpecial(drag.spec)) {
                items.remove(drag);
                items.add(drag);
                layoutItems();
                target = pageCount - 1;
            }
            if (target >= 0 && target < pageCount && target != curPage) goPage(target);
            edgeSide = 0;
        };
        postDelayed(edgeFlip, 550);
    }

    private void cancelEdge() {
        if (edgeFlip != null) removeCallbacks(edgeFlip);
        edgeFlip = null;
        edgeSide = 0;
    }

    private void cancelLongPress2() {
        if (longPress != null) removeCallbacks(longPress);
        longPress = null;
    }

    private ValueAnimator pageAnim;

    private void goPage(int target) {
        target = Math.max(0, Math.min(pageCount - 1, target));
        curPage = target;
        if (pageAnim != null) pageAnim.cancel();
        pageAnim = ValueAnimator.ofFloat(pageOffset, target);
        pageAnim.setDuration(220);
        pageAnim.setInterpolator(new DecelerateInterpolator(1.5f));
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

    /** 끝에 추가. 칸이 넘치면 다음 페이지로 가서 보여줌 */
    private void add(Item it) {
        items.add(it);
        rebuildAvail();
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        layoutItems();
        for (Slot s : slots) if (s.item == it) goPage(s.page);
        invalidate();
    }

    private void reset() {
        try {
            items.clear();
            for (Object s : (List<?>) Refl.callMethod(host, "getDefaultTileList")) items.add(itemFor(String.valueOf(s)));
            rebuildAvail();
            curPage = 0;
            goPage(0);
        } catch (Throwable t) {
            CoverQs.log("cover editor reset: " + t);
        }
    }
}
