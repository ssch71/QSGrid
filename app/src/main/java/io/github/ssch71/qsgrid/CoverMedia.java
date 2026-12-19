/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.content.Context;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * 커버 알림 목록 맨 위에 순정 커버 음악 플레이어.
 *
 * 커버 알림은 SubscreenNotificationController.shouldFilterOut 에서 미디어 알림을 빼서 플레이어가 없음.
 * 새로 그리지 않고 순정 커버 퀵패널 미디어(SecMediaHost 의 MediaType.COVER_QS 프레임)를 빌려 씀:
 * 알림 목록이 보일 때(퀵패널 미디어 칸은 안 보일 때) 프레임을 알림 쪽 칸으로 옮기고,
 * 퀵패널 미디어 칸이 다시 보이면 돌려줌. 순정 SubscreenMediaTileView.onAttachedToWindow 와 같은
 * removeMediaFrame -> removeAllViews -> addMediaFrame 순서.
 */
final class CoverMedia {
    private static final String SYSUI = "com.android.systemui";
    private static final String TAG_HEADER = "qsgrid_cover_noti_media";
    private static final int TAG_WATCH = 0x7f0f0003;

    static volatile boolean notiPlayer = true;
    private static String lastWhy;

    private static WeakReference<ViewGroup> tileRef = new WeakReference<>(null);
    private static WeakReference<ViewGroup> borrowedBy = new WeakReference<>(null);
    private static ClassLoader sysCl;

    private CoverMedia() {}

    static void install(ClassLoader cl) {
        sysCl = cl;
        int n = 0;
        try {
            Class<?> rv = Refl.findClass("androidx.recyclerview.widget.RecyclerView", cl);
            Hooks.hookAllMethods(rv, "onAttachedToWindow", new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        View v = (View) param.thisObject;
                        if (!v.getClass().getName().endsWith("SubscreenRecyclerView")) return;
                        int id = v.getResources().getIdentifier("notification_list_recyclerview", "id", SYSUI);
                        if (id != 0 && v.getId() == id) attachHeader((ViewGroup) v);
                    } catch (Throwable t) {
                        Hooks.log("cover noti media attach: " + t);
                    }
                }
            });
            n++;
        } catch (Throwable t) {
            Hooks.log("cover media hook failed: " + t);
        }
        try {
            Class<?> tile = Refl.findClass("com.android.systemui.qp.SubscreenMediaTileView", cl);
            Hooks.hookAllMethods(tile, "onAttachedToWindow", new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    ViewGroup t = (ViewGroup) param.thisObject;
                    Hooks.log("cover media tile attached (borrowed=" + (borrowedBy.get() != null) + ")");
                    ViewGroup h = borrowedBy.get();
                    if (h != null && h != t) h.removeAllViews();
                    tileRef = new WeakReference<>(t);
                    borrowedBy = new WeakReference<>(null); // 칸이 다시 등록함 = 프레임 돌아옴
                    watchTile(t);
                }
            });
            Hooks.hookAllMethods(tile, "onDetachedFromWindow", new MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    // 순정이 프레임을 지웠으니 알림 쪽도 비우고 다음 그리기에서 다시 빌림
                    Hooks.log("cover media tile detached");
                    ViewGroup h = borrowedBy.get();
                    if (h != null) h.removeAllViews();
                    borrowedBy = new WeakReference<>(null);
                    if (tileRef.get() == param.thisObject) tileRef = new WeakReference<>(null);
                }
            });
            n++;
        } catch (Throwable t) {
            Hooks.log("cover media tile hook failed: " + t);
        }
        Hooks.log("cover media hooks: " + n);
    }

    /* ---------- 순정 프레임 옮기기 ---------- */

    private static Object host() throws Exception {
        Class<?> dep = Class.forName("com.android.systemui.Dependency", false, sysCl);
        Object d = Refl.getStaticObjectField(dep, "sDependency");
        return Refl.callMethod(d, "getDependencyInner", Class.forName("com.android.systemui.media.SecMediaHost", false, sysCl));
    }

    private static Object coverQsType() throws Exception {
        return Refl.getStaticObjectField(Class.forName("com.android.systemui.media.MediaType", false, sysCl), "COVER_QS");
    }

    /** 프레임을 target 으로 옮김 (순정 등록 순서 그대로) */
    private static boolean moveFrame(ViewGroup target) {
        try {
            Object host = host();
            if (host == null) return false;
            Object type = coverQsType();
            Refl.callMethod(host, "removeMediaFrame", type);
            ViewGroup prev = borrowedBy.get();
            if (prev != null && prev != target) prev.removeAllViews();
            ViewGroup tile = tileRef.get();
            if (tile != null && tile != target) tile.removeAllViews();
            target.removeAllViews();
            Refl.callMethod(host, "addMediaFrame", type, target);
            return true;
        } catch (Throwable t) {
            Hooks.log("cover media move: " + t);
            return false;
        }
    }

    /** 알림 쪽이 빌려 갔으면 퀵패널 칸에 돌려줌 */
    private static void giveBack() {
        ViewGroup h = borrowedBy.get();
        if (h == null) return;
        Hooks.log("cover media -> quick panel");
        borrowedBy = new WeakReference<>(null);
        ViewGroup tile = tileRef.get();
        try {
            if (tile != null && tile.isAttachedToWindow()) {
                moveFrame(tile);
            } else {
                Object host = host();
                if (host != null) Refl.callMethod(host, "removeMediaFrame", coverQsType());
            }
        } catch (Throwable t) {
            Hooks.log("cover media give back: " + t);
        }
        h.removeAllViews();
    }

    private static void borrow(ViewGroup header) {
        if (borrowedBy.get() == header) return;
        Hooks.log("cover media -> notifications");
        if (moveFrame(header)) borrowedBy = new WeakReference<>(header);
    }

    /** 퀵패널 미디어 칸이 보이면 바로 돌려받음 */
    private static void watchTile(ViewGroup tile) {
        if (tile.getTag(TAG_WATCH) != null) return;
        ViewTreeObserver.OnPreDrawListener l = () -> {
            if (borrowedBy.get() != null && tile.isShown()) {
                try {
                    giveBack();
                } catch (Throwable ignored) {
                }
            }
            if (borrowedBy.get() == null) enforce(tile, tileCompact);
            return true;
        };
        tile.setTag(TAG_WATCH, l);
        tile.getViewTreeObserver().addOnPreDrawListener(l);
        tile.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {}

            @Override
            public void onViewDetachedFromWindow(View v) {
                v.getViewTreeObserver().removeOnPreDrawListener(l);
                v.setTag(TAG_WATCH, null);
                v.removeOnAttachStateChangeListener(this);
            }
        });
    }

    /* ---------- 커버 알림 목록 위 칸 ---------- */

    private static final class HeaderState {
        FrameLayout box;
        int basePad = -1;
        int appliedPad = -1;
        View anchor;
    }

    private static void attachHeader(ViewGroup list) {
        if (!(list.getParent() instanceof FrameLayout)) return;
        FrameLayout parent = (FrameLayout) list.getParent();
        if (parent.findViewWithTag(TAG_HEADER) != null) return;
        FrameLayout box = new FrameLayout(list.getContext());
        box.setTag(TAG_HEADER);
        box.setVisibility(View.GONE);
        parent.addView(box, parent.indexOfChild(list) + 1,
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, headerHeight(list), Gravity.TOP));
        HeaderState st = new HeaderState();
        st.box = box;
        Watcher.get(list.getContext()).listeners.add(new WeakReference<>(list));
        ViewTreeObserver.OnPreDrawListener l = () -> {
            try {
                follow(list, parent, st);
            } catch (Throwable t) {
                Hooks.log("cover noti media: " + t);
            }
            return true;
        };
        list.getViewTreeObserver().addOnPreDrawListener(l);
        list.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {}

            @Override
            public void onViewDetachedFromWindow(View v) {
                v.getViewTreeObserver().removeOnPreDrawListener(l);
                v.removeOnAttachStateChangeListener(this);
                if (borrowedBy.get() == box) giveBack();
                parent.removeView(box);
                restorePad(list, st);
            }
        });
    }

    /** 퀵패널 미디어 칸과 같은 높이 (1줄 알약, 2줄이면 내부 플레이어 높이) */
    private static int headerHeight(View v) {
        int h = CoverQs.lastCellHeight;
        if (h <= 0) h = (int) (64 * v.getResources().getDisplayMetrics().density);
        return big ? 2 * h + CoverQs.lastVGap : h;
    }

    /* ---------- 2줄: 내부 화면 플레이어 레이아웃 ---------- */

    static volatile boolean big;
    private static java.util.Map<String, Object> orig;

    /** 커버용으로 그대로 둘 설정: 커버 화면 처리, 넘기기 없음, 마지막 곡 재생, 위젯 타이머, 길게 누르기·설정·상세·끌기 없음 */
    private static final java.util.Set<String> KEEP = new java.util.HashSet<>(java.util.Arrays.asList(
            "supportCoverQuickPanelMedia", "supportCarousel", "supportPlayLastSong", "supportWidgetTimer",
            "supportGuts", "supportSettings", "supportDetailView", "supportDragAndDropForMultiWindow"));

    /**
     * 2줄: 커버 퀵패널 미디어(MediaType.COVER_QS)를 내부 알림 플레이어(MediaType.ENR) 설정으로 바꿈.
     * 레이아웃(oneui_90_sec_media_view)뿐 아니라 배경 효과·물결·출력 기기 줄·둥근 모서리 등 ENR 설정을 통째로 복사하고,
     * 커버 화면 처리(supportCoverQuickPanelMedia) 같은 KEEP 은 그대로. 프레임을 다시 등록해 플레이어를 새로 만듦.
     */
    static void setBig(boolean on) {
        if (big == on || sysCl == null) return;
        try {
            Class<?> mt = Class.forName("com.android.systemui.media.MediaType", false, sysCl);
            Object type = coverQsType();
            Object enr = Refl.getStaticObjectField(mt, "ENR");
            java.util.List<java.lang.reflect.Field> fields = new java.util.ArrayList<>();
            for (java.lang.reflect.Field f : mt.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                Class<?> t = f.getType();
                if (t != boolean.class && t != int.class) continue;
                if (KEEP.contains(f.getName())) continue;
                f.setAccessible(true);
                fields.add(f);
            }
            if (orig == null) {
                orig = new java.util.HashMap<>();
                for (java.lang.reflect.Field f : fields) orig.put(f.getName(), f.get(type));
            }
            StringBuilder changed = new StringBuilder();
            for (java.lang.reflect.Field f : fields) {
                Object v = on ? f.get(enr) : orig.get(f.getName());
                if (!v.equals(f.get(type))) changed.append(f.getName()).append('=').append(v).append(' ');
                f.set(type, v);
            }
            big = on;
            ViewGroup tile = tileRef.get();
            ViewGroup owner = borrowedBy.get() != null ? borrowedBy.get() : tile;
            if (owner != null && owner.isAttachedToWindow()) moveFrame(owner);
            Hooks.log("cover media big=" + on + " " + changed);
        } catch (Throwable t) {
            Hooks.log("cover media big: " + t);
        }
    }

    private static final int TAG_COMPACT = 0x7f0f0004;

    static volatile boolean tileCompact;
    private static final int TAG_COMPACT = 0x7f0f0004;

    private static void show(View v, boolean on) {
        if (v == null) return;
        int want = on ? View.VISIBLE : View.GONE;
        if (v.getVisibility() != want) v.setVisibility(want);
    }

    /**
     * 2줄(내부 알림 플레이어)일 때 순정이 커버용이라 숨기는 것들을 보이게: 물결 진행 막대, 출력 기기 줄.
     * compact(2×2)면 내부 2×2처럼 시간 줄과 기기 이름은 빼고(아이콘만) 제목 왼쪽 정렬.
     * 순정이 다시 묶을 때 되돌리니 그릴 때마다 맞춤.
     */
    static void enforce(ViewGroup root, boolean compact) {
        if (!big) {
            if (root.getTag(TAG_COMPACT) != null) {
                root.setTag(TAG_COMPACT, null);
                android.content.res.Resources r = root.getResources();
                View title = find(root, r, "sec_header_title");
                if (title instanceof android.widget.TextView) ((android.widget.TextView) title).setGravity(Gravity.CENTER);
            }
            return;
        }
        try {
            android.content.res.Resources r = root.getResources();
            show(find(root, r, "sec_media_progress_bar"), true);
            show(find(root, r, "sec_media_header_front_area"), true);
            show(find(root, r, "sec_device_name_wrapper"), true);
            show(find(root, r, "sec_device_name"), !compact);
            show(find(root, r, "sec_notification_media_progress_time"), !compact);
            View title = find(root, r, "sec_header_title");
            if (title instanceof android.widget.TextView) {
                android.widget.TextView t = (android.widget.TextView) title;
                int g = compact ? Gravity.START | Gravity.CENTER_VERTICAL : Gravity.CENTER;
                if (t.getGravity() != g) t.setGravity(g);
                if (compact && t.getEllipsize() != android.text.TextUtils.TruncateAt.END) {
                    t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                }
            }
            View wrap = find(root, r, "sec_header_text_wrapper");
            if (wrap instanceof android.widget.LinearLayout) {
                int g = compact ? Gravity.START | Gravity.CENTER_VERTICAL : Gravity.CENTER;
                if (((android.widget.LinearLayout) wrap).getGravity() != g) ((android.widget.LinearLayout) wrap).setGravity(g);
            }
            root.setTag(TAG_COMPACT, compact ? Boolean.TRUE : null);
        } catch (Throwable t) {
            Hooks.log("cover media enforce: " + t);
        }
    }

    private static View find(View root, android.content.res.Resources r, String name) {
        int id = r.getIdentifier(name, "id", SYSUI);
        return id != 0 ? root.findViewById(id) : null;
    }

    private static void restorePad(ViewGroup list, HeaderState st) {
        if (st.basePad >= 0 && list.getPaddingTop() == st.appliedPad) {
            list.setPadding(list.getPaddingLeft(), st.basePad, list.getPaddingRight(), list.getPaddingBottom());
        }
        st.basePad = st.appliedPad = -1;
    }

    /** 칸을 맨 위 알림 바로 위에 두고, 목록 위 여백을 칸 높이만큼 늘림 */
    private static void follow(ViewGroup list, FrameLayout parent, HeaderState st) {
        FrameLayout box = st.box;
        ViewGroup tile = tileRef.get();
        boolean show = notiPlayer && Watcher.get(list.getContext()).current != null
                && list.isShown() && (tile == null || !tile.isShown());
        for (int i = parent.indexOfChild(box) + 1; show && i < parent.getChildCount(); i++) {
            if (parent.getChildAt(i).getVisibility() == View.VISIBLE) show = false; // 상세 화면
        }
        if (!show) {
            String why = "on=" + notiPlayer + " media=" + (Watcher.get(list.getContext()).current != null)
                    + " list=" + list.isShown() + " tile=" + (tile != null && tile.isShown());
            if (!why.equals(lastWhy)) {
                lastWhy = why;
                Hooks.log("cover noti media hidden: " + why);
            }
            if (box.getVisibility() != View.GONE) box.setVisibility(View.GONE);
            if (borrowedBy.get() == box) giveBack();
            restorePad(list, st);
            st.anchor = null;
            return;
        }
        lastWhy = null;
        borrow(box);
        enforce(box, false);
        float dp = list.getResources().getDisplayMetrics().density;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) box.getLayoutParams();
        int want = headerHeight(list);
        if (lp.height != want) {
            lp.height = want;
            box.setLayoutParams(lp);
        }
        int h = lp.height;
        int gap = (int) (8 * dp);
        int cur = list.getPaddingTop();
        if (st.basePad < 0 || cur != st.appliedPad) {
            st.basePad = cur;
            st.appliedPad = cur + h + gap;
            list.setPadding(list.getPaddingLeft(), st.appliedPad, list.getPaddingRight(), list.getPaddingBottom());
        }
        if (!list.canScrollVertically(-1) || st.anchor == null) {
            View top = null;
            for (int i = 0; i < list.getChildCount(); i++) {
                View c = list.getChildAt(i);
                if (top == null || c.getTop() < top.getTop()) top = c;
            }
            if (!list.canScrollVertically(-1)) st.anchor = top;
        }
        float y;
        if (st.anchor != null && st.anchor.getParent() == list) {
            y = list.getTop() + st.anchor.getTop() + st.anchor.getTranslationY() - gap - h;
        } else if (st.anchor == null && list.getChildCount() == 0) {
            y = list.getTop() + st.basePad;
        } else {
            y = -h - 100;
        }
        // 좌우는 알림 카드에 맞춤
        if (st.anchor != null && st.anchor.getParent() == list && st.anchor.getWidth() > 0) {
            View a = st.anchor;
            View inner = a instanceof ViewGroup && ((ViewGroup) a).getChildCount() == 1 ? ((ViewGroup) a).getChildAt(0) : a;
            int left = list.getLeft() + a.getLeft() + (inner != a ? inner.getLeft() : 0);
            int right = parent.getWidth() - (list.getLeft() + a.getLeft() + (inner != a ? inner.getRight() : a.getWidth()));
            if (left >= 0 && right >= 0 && (lp.leftMargin != left || lp.rightMargin != right)) {
                lp.leftMargin = left;
                lp.rightMargin = right;
                box.setLayoutParams(lp);
            }
        }
        if (box.getVisibility() != View.VISIBLE) box.setVisibility(View.VISIBLE);
        if (box.getTranslationY() != y) box.setTranslationY(y);
    }

    /* ---------- 재생 중인지 (칸을 보일지만 정함) ---------- */

    private static final class Watcher {
        static Watcher sInstance;
        final Handler main = new Handler(Looper.getMainLooper());
        final MediaSessionManager msm;
        MediaController current;
        final List<WeakReference<View>> listeners = new ArrayList<>();
        final MediaController.Callback cb = new MediaController.Callback() {
            @Override
            public void onPlaybackStateChanged(PlaybackState state) {
                pick();
            }

            @Override
            public void onMetadataChanged(android.media.MediaMetadata metadata) {
                pick();
            }

            @Override
            public void onSessionDestroyed() {
                pick();
            }
        };

        static Watcher get(Context ctx) {
            if (sInstance == null) sInstance = new Watcher(ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx);
            return sInstance;
        }

        Watcher(Context ctx) {
            msm = ctx.getSystemService(MediaSessionManager.class);
            try {
                msm.addOnActiveSessionsChangedListener(c -> pick(), null, main);
            } catch (Throwable t) {
                Hooks.log("cover media sessions: " + t);
            }
            pick();
        }

        /** 세션마다 콜백을 걸어 둠: 멈춤 -> 재생처럼 상태만 바뀌어도 다시 고름 */
        final java.util.Map<android.media.session.MediaSession.Token, MediaController> watched = new java.util.HashMap<>();

        void pick() {
            MediaController best = null;
            java.util.Set<android.media.session.MediaSession.Token> alive = new java.util.HashSet<>();
            try {
                for (MediaController c : msm.getActiveSessions(null)) {
                    alive.add(c.getSessionToken());
                    if (!watched.containsKey(c.getSessionToken())) {
                        watched.put(c.getSessionToken(), c);
                        c.registerCallback(cb, main);
                    }
                    PlaybackState s = c.getPlaybackState();
                    if (c.getMetadata() == null || s == null) continue;
                    int st = s.getState();
                    if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING) {
                        best = c;
                        break;
                    }
                    if (best == null && st != PlaybackState.STATE_NONE && st != PlaybackState.STATE_STOPPED
                            && st != PlaybackState.STATE_ERROR) best = c;
                }
            } catch (Throwable t) {
                Hooks.log("cover media sessions: " + t);
            }
            for (java.util.Iterator<java.util.Map.Entry<android.media.session.MediaSession.Token, MediaController>> it =
                         watched.entrySet().iterator(); it.hasNext(); ) {
                java.util.Map.Entry<android.media.session.MediaSession.Token, MediaController> e = it.next();
                if (!alive.contains(e.getKey())) {
                    e.getValue().unregisterCallback(cb);
                    it.remove();
                }
            }
            current = best;
            for (int i = listeners.size() - 1; i >= 0; i--) {
                View v = listeners.get(i).get();
                if (v == null) listeners.remove(i);
                else v.invalidate();
            }
        }
    }
}
