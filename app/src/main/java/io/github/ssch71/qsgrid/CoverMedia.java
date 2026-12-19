/*
 * QS Grid - One UI tablet quick panel grid tweak
 * Copyright (C) 2026 ssch71
 */
package io.github.ssch71.qsgrid;

import android.app.PendingIntent;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 커버 화면 음악 플레이어 (내부 화면 알림창 플레이어 모양).
 *
 * - 커버 알림 목록 맨 위에 플레이어 카드 (스위치). 커버 알림은 SubscreenNotificationController.shouldFilterOut
 *   에서 미디어 알림을 빼서 플레이어가 안 나옴 -> 목록(notification_list_recyclerview) 위에 카드를 얹고
 *   목록 위쪽 여백을 카드만큼 늘려, 맨 위 항목을 따라 같이 스크롤되게 함.
 * - 커버 퀵패널 미디어를 2줄로 키우면 순정 커버 미디어(알약용) 대신 이 플레이어를 보여줌.
 * 재생 정보는 MediaSessionManager 의 활성 세션에서 직접 읽음 (SecMediaHost 는 건드리지 않음).
 */
final class CoverMedia {
    private static final String SYSUI = "com.android.systemui";
    private static final String TAG_HEADER = "qsgrid_cover_noti_media";
    static final String TAG_TILE = "qsgrid_cover_tile_media";

    static volatile boolean notiPlayer = true;

    private CoverMedia() {}

    static void install(ClassLoader cl) {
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
            Hooks.log("cover media hooks: 1");
        } catch (Throwable t) {
            Hooks.log("cover media hook failed: " + t);
        }
    }

    /* ---------- 커버 알림 목록 위 카드 ---------- */

    private static final class HeaderState {
        PlayerView player;
        int basePad = -1;
        int appliedPad = -1;
        View anchor;
    }

    private static final Map<View, HeaderState> headers = new WeakHashMap<>();

    private static void attachHeader(ViewGroup list) {
        if (!(list.getParent() instanceof FrameLayout)) return;
        FrameLayout parent = (FrameLayout) list.getParent();
        if (parent.findViewWithTag(TAG_HEADER) != null) return;
        float dp = list.getResources().getDisplayMetrics().density;
        PlayerView p = new PlayerView(list.getContext(), false);
        p.setTag(TAG_HEADER);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                (int) (148 * dp), Gravity.TOP);
        lp.leftMargin = lp.rightMargin = (int) (12 * dp);
        parent.addView(p, parent.indexOfChild(list) + 1, lp);
        HeaderState st = new HeaderState();
        st.player = p;
        headers.put(list, st);
        ViewTreeObserver.OnPreDrawListener l = () -> {
            try {
                follow(list, parent, st);
            } catch (Throwable ignored) {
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
                parent.removeView(p);
                restorePad(list, st);
                headers.remove(list);
            }
        });
    }

    private static void restorePad(ViewGroup list, HeaderState st) {
        if (st.basePad >= 0 && list.getPaddingTop() == st.appliedPad) {
            list.setPadding(list.getPaddingLeft(), st.basePad, list.getPaddingRight(), list.getPaddingBottom());
        }
        st.basePad = st.appliedPad = -1;
    }

    /** 카드를 맨 위 항목 바로 위에 두고, 목록 여백을 카드 높이만큼 늘림 */
    private static void follow(ViewGroup list, FrameLayout parent, HeaderState st) {
        PlayerView p = st.player;
        boolean show = notiPlayer && p.hasMedia() && list.getVisibility() == View.VISIBLE;
        // 상세 화면(뒤에 있는 다른 목록)이 보이면 숨김
        for (int i = parent.indexOfChild(p) + 1; show && i < parent.getChildCount(); i++) {
            if (parent.getChildAt(i).getVisibility() == View.VISIBLE) show = false;
        }
        if (!show) {
            if (p.getVisibility() != View.GONE) p.setVisibility(View.GONE);
            restorePad(list, st);
            st.anchor = null;
            return;
        }
        float dp = list.getResources().getDisplayMetrics().density;
        int h = p.getLayoutParams().height;
        int gap = (int) (8 * dp);
        int cur = list.getPaddingTop();
        if (st.basePad < 0 || cur != st.appliedPad) {
            st.basePad = cur;
            st.appliedPad = cur + h + gap;
            list.setPadding(list.getPaddingLeft(), st.appliedPad, list.getPaddingRight(), list.getPaddingBottom());
        }
        // 맨 위에 있을 때 가장 위 항목을 기준으로 삼아 같이 움직임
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
            y = -h - 100; // 멀리 스크롤됨
        }
        // 카드 좌우를 알림 카드에 맞춤
        if (st.anchor != null && st.anchor.getParent() == list && st.anchor.getWidth() > 0) {
            View a = st.anchor;
            View inner = a instanceof ViewGroup && ((ViewGroup) a).getChildCount() == 1 ? ((ViewGroup) a).getChildAt(0) : a;
            int left = list.getLeft() + a.getLeft() + (inner != a ? inner.getLeft() : 0);
            int right = parent.getWidth() - (list.getLeft() + a.getLeft() + (inner != a ? inner.getRight() : a.getWidth()));
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) p.getLayoutParams();
            if (left >= 0 && right >= 0 && (lp.leftMargin != left || lp.rightMargin != right)) {
                lp.leftMargin = left;
                lp.rightMargin = right;
                p.setLayoutParams(lp);
            }
        }
        if (p.getVisibility() != View.VISIBLE) p.setVisibility(View.VISIBLE);
        if (p.getTranslationY() != y) p.setTranslationY(y);
    }

    /* ---------- 커버 퀵패널 미디어 (2줄) ---------- */

    /** rows>1 이면 순정 내용 대신 플레이어, 아니면 순정 그대로. 재생 중인 게 없으면 순정(마지막 곡 재생) */
    static void styleTile(ViewGroup tile, boolean big) {
        View mine = tile.findViewWithTag(TAG_TILE);
        PlayerView p = mine instanceof PlayerView ? (PlayerView) mine : null;
        if (big && p == null) {
            p = new PlayerView(tile.getContext(), true);
            p.setTag(TAG_TILE);
            tile.addView(p, 0, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else if (!big && p != null) {
            tile.removeView(p);
            p = null;
        }
        boolean useMine = p != null && p.hasMedia();
        for (int i = 0; i < tile.getChildCount(); i++) {
            View c = tile.getChildAt(i);
            if (c == p) {
                int vis = useMine ? View.VISIBLE : View.GONE;
                if (c.getVisibility() != vis) c.setVisibility(vis);
            } else {
                if (useMine && c.getVisibility() != View.GONE) c.setVisibility(View.GONE);
                else if (!useMine && c.getVisibility() == View.GONE && c.getTag(TAG_HIDDEN) != null) c.setVisibility(View.VISIBLE);
                if (useMine) c.setTag(TAG_HIDDEN, Boolean.TRUE);
                else c.setTag(TAG_HIDDEN, null);
            }
        }
    }

    private static final int TAG_HIDDEN = 0x7f0f0002;

    /* ---------- 활성 미디어 세션 ---------- */

    private static final class Watcher {
        static Watcher sInstance;
        final Handler main = new Handler(Looper.getMainLooper());
        final MediaSessionManager msm;
        MediaController current;
        final Map<PlayerView, Boolean> views = new WeakHashMap<>();
        final MediaController.Callback cb = new MediaController.Callback() {
            @Override
            public void onPlaybackStateChanged(PlaybackState state) {
                pick();
            }

            @Override
            public void onMetadataChanged(MediaMetadata metadata) {
                notifyViews();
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

        List<MediaController> sessions() {
            try {
                return msm.getActiveSessions(null);
            } catch (Throwable t) {
                return new ArrayList<>();
            }
        }

        /** 재생 중인 세션 우선, 없으면 곡 정보가 있는 첫 세션 */
        void pick() {
            MediaController best = null;
            for (MediaController c : sessions()) {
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
            if (!same(best, current)) {
                if (current != null) current.unregisterCallback(cb);
                current = best;
                if (current != null) current.registerCallback(cb, main);
            }
            notifyViews();
        }

        static boolean same(MediaController a, MediaController b) {
            if (a == null || b == null) return a == b;
            return a.getSessionToken().equals(b.getSessionToken());
        }

        void notifyViews() {
            for (PlayerView v : new ArrayList<>(views.keySet())) v.bind(current);
        }
    }

    /* ---------- 플레이어 화면 ---------- */

    static final class PlayerView extends FrameLayout {
        private final boolean compactAllowed;
        private final float dp;
        private final ImageView art;
        private final TextView app, title, elapsed, total;
        private final SeekBar seek;
        private final LinearLayout times;
        private final Glyph prev, play, next;
        private MediaController ctrl;
        private boolean tracking;
        private final Runnable tick = new Runnable() {
            @Override
            public void run() {
                updateProgress();
                if (isPlaying() && isAttachedToWindow()) postDelayed(this, 1000);
            }
        };

        PlayerView(Context ctx, boolean compactAllowed) {
            super(ctx);
            this.compactAllowed = compactAllowed;
            dp = ctx.getResources().getDisplayMetrics().density;
            setClipToOutline(true);
            setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(),
                            Math.min(view.getHeight() / 2f, 30 * dp));
                }
            });
            setBackgroundColor(0xFF2A2A2E);

            art = new ImageView(ctx);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            addView(art, new LayoutParams(-1, -1));
            View scrim = new View(ctx);
            scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0x66000000, 0x80000000, 0xB3000000}));
            addView(scrim, new LayoutParams(-1, -1));

            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            int padH = (int) (18 * dp), padV = (int) (12 * dp);
            col.setPadding(padH, padV, padH, padV);
            addView(col, new LayoutParams(-1, -1));

            app = text(ctx, 11, false, 0xE6FFFFFF);
            col.addView(app, new LinearLayout.LayoutParams(-1, -2));

            title = text(ctx, 14, true, 0xFFFFFFFF);
            title.setGravity(Gravity.CENTER_HORIZONTAL);
            title.setEllipsize(TextUtils.TruncateAt.MARQUEE);
            title.setMarqueeRepeatLimit(-1);
            title.setSelected(true);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, 0, 1f);
            col.addView(title, tl);
            title.setGravity(Gravity.CENTER);

            seek = new SeekBar(ctx);
            seek.setMax(1000);
            seek.setSplitTrack(false);
            seek.setPadding((int) (6 * dp), 0, (int) (6 * dp), 0);
            GradientDrawable track = round(0x4DFFFFFF, 2 * dp);
            GradientDrawable fill = round(0xFFFFFFFF, 2 * dp);
            LayerDrawable prog = new LayerDrawable(new android.graphics.drawable.Drawable[]{
                    track, new ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL)});
            prog.setId(0, android.R.id.background);
            prog.setId(1, android.R.id.progress);
            seek.setProgressDrawable(prog);
            seek.setMinHeight((int) (4 * dp));
            seek.setMaxHeight((int) (4 * dp));
            GradientDrawable thumb = new GradientDrawable();
            thumb.setShape(GradientDrawable.OVAL);
            thumb.setColor(0xFFFFFFFF);
            thumb.setSize((int) (12 * dp), (int) (12 * dp));
            seek.setThumb(thumb);
            seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar s, int v, boolean user) {
                    if (user) elapsed.setText(fmt(v * duration() / 1000));
                }

                @Override
                public void onStartTrackingTouch(SeekBar s) {
                    tracking = true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                }

                @Override
                public void onStopTrackingTouch(SeekBar s) {
                    tracking = false;
                    if (ctrl != null && duration() > 0) ctrl.getTransportControls().seekTo(s.getProgress() * duration() / 1000);
                }
            });
            col.addView(seek, new LinearLayout.LayoutParams(-1, (int) (20 * dp)));

            times = new LinearLayout(ctx);
            elapsed = text(ctx, 10, false, 0xCCFFFFFF);
            total = text(ctx, 10, false, 0xCCFFFFFF);
            total.setGravity(Gravity.END);
            times.addView(elapsed, new LinearLayout.LayoutParams(0, -2, 1f));
            times.addView(total, new LinearLayout.LayoutParams(0, -2, 1f));
            times.setPadding((int) (4 * dp), 0, (int) (4 * dp), 0);
            col.addView(times, new LinearLayout.LayoutParams(-1, -2));

            LinearLayout btns = new LinearLayout(ctx);
            btns.setGravity(Gravity.CENTER);
            prev = new Glyph(ctx, Glyph.PREV);
            play = new Glyph(ctx, Glyph.PLAY);
            next = new Glyph(ctx, Glyph.NEXT);
            int bs = (int) (40 * dp), gapB = (int) (14 * dp);
            for (Glyph g : new Glyph[]{prev, play, next}) {
                LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(bs, bs);
                bl.leftMargin = bl.rightMargin = gapB / 2;
                btns.addView(g, bl);
            }
            col.addView(btns, new LinearLayout.LayoutParams(-1, -2));

            prev.setOnClickListener(v -> {
                if (ctrl != null) ctrl.getTransportControls().skipToPrevious();
            });
            next.setOnClickListener(v -> {
                if (ctrl != null) ctrl.getTransportControls().skipToNext();
            });
            play.setOnClickListener(v -> {
                if (ctrl == null) return;
                if (isPlaying()) ctrl.getTransportControls().pause();
                else ctrl.getTransportControls().play();
            });
            setOnClickListener(v -> {
                try {
                    PendingIntent pi = ctrl != null ? ctrl.getSessionActivity() : null;
                    if (pi != null) pi.send();
                } catch (Throwable ignored) {
                }
            });
        }

        private TextView text(Context ctx, int sp, boolean bold, int color) {
            TextView t = new TextView(ctx);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setTextColor(color);
            t.setTypeface(android.graphics.Typeface.create("sec", bold ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL));
            return t;
        }

        private static GradientDrawable round(int color, float r) {
            GradientDrawable g = new GradientDrawable();
            g.setColor(color);
            g.setCornerRadius(r);
            return g;
        }

        boolean hasMedia() {
            return ctrl != null || Watcher.get(getContext()).current != null;
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            Watcher w = Watcher.get(getContext());
            w.views.put(this, Boolean.TRUE);
            w.pick();
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            Watcher.get(getContext()).views.remove(this);
            removeCallbacks(tick);
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            invalidateOutline();
            // 작은 칸(퀵패널 2줄): 앱 이름·시간은 빼고 버튼만 조금 작게
            if (compactAllowed) {
                boolean small = h < 150 * dp;
                int appVis = small ? GONE : VISIBLE;
                if (app.getVisibility() != appVis || times.getVisibility() != appVis) {
                    post(() -> {
                        app.setVisibility(appVis);
                        times.setVisibility(appVis);
                        int bs = (int) ((small ? 34 : 40) * dp);
                        for (Glyph g : new Glyph[]{prev, play, next}) {
                            ViewGroup.LayoutParams l = g.getLayoutParams();
                            l.width = l.height = bs;
                            g.setLayoutParams(l);
                        }
                    });
                }
            }
        }

        void bind(MediaController c) {
            ctrl = c;
            if (getParent() instanceof ViewGroup) {
                ViewGroup parent = (ViewGroup) getParent();
                // 퀵패널 칸: 순정/플레이어 전환, 알림 목록: 다음 그리기에서 카드 보이기·숨기기
                if (TAG_TILE.equals(getTag())) parent.post(() -> styleTile(parent, true));
                else parent.invalidate();
            }
            if (c == null) {
                removeCallbacks(tick);
                return;
            }
            MediaMetadata md = c.getMetadata();
            CharSequence t = md != null ? md.getText(MediaMetadata.METADATA_KEY_TITLE) : null;
            CharSequence a = md != null ? md.getText(MediaMetadata.METADATA_KEY_ARTIST) : null;
            if (TextUtils.isEmpty(a) && md != null) a = md.getText(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
            String line = (t != null ? t.toString() : "") + (!TextUtils.isEmpty(a) ? "  •  " + a : "");
            if (!line.contentEquals(title.getText())) title.setText(line);
            app.setText(appLabel(c.getPackageName()));
            Bitmap bmp = null;
            if (md != null) {
                bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                if (bmp == null) bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
                if (bmp == null) bmp = md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            }
            if (bmp != null) art.setImageBitmap(bmp);
            else art.setImageDrawable(new ColorDrawable(0xFF2A2A2E));
            play.setShape(isPlaying() ? Glyph.PAUSE : Glyph.PLAY);
            PlaybackState s = c.getPlaybackState();
            long actions = s != null ? s.getActions() : 0;
            prev.setAlpha((actions & PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0 ? 1f : 0.4f);
            next.setAlpha((actions & PlaybackState.ACTION_SKIP_TO_NEXT) != 0 ? 1f : 0.4f);
            seek.setEnabled((actions & PlaybackState.ACTION_SEEK_TO) != 0);
            updateProgress();
            removeCallbacks(tick);
            if (isPlaying()) postDelayed(tick, 1000);
        }

        private final Map<String, CharSequence> labels = new java.util.HashMap<>();

        private CharSequence appLabel(String pkg) {
            CharSequence l = labels.get(pkg);
            if (l != null) return l;
            try {
                PackageManager pm = getContext().getPackageManager();
                l = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
            } catch (Throwable t) {
                l = pkg;
            }
            labels.put(pkg, l);
            return l;
        }

        private boolean isPlaying() {
            PlaybackState s = ctrl != null ? ctrl.getPlaybackState() : null;
            return s != null && (s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_BUFFERING);
        }

        private long duration() {
            MediaMetadata md = ctrl != null ? ctrl.getMetadata() : null;
            return md != null ? Math.max(0, md.getLong(MediaMetadata.METADATA_KEY_DURATION)) : 0;
        }

        private void updateProgress() {
            if (ctrl == null || tracking) return;
            PlaybackState s = ctrl.getPlaybackState();
            long dur = duration();
            long pos = 0;
            if (s != null) {
                pos = s.getPosition();
                if (s.getState() == PlaybackState.STATE_PLAYING) {
                    pos += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
                }
            }
            if (dur > 0) pos = Math.max(0, Math.min(dur, pos));
            seek.setVisibility(dur > 0 ? VISIBLE : INVISIBLE);
            seek.setProgress(dur > 0 ? (int) (pos * 1000 / dur) : 0);
            elapsed.setText(dur > 0 ? fmt(pos) : "");
            total.setText(dur > 0 ? fmt(dur) : "");
        }

        private static String fmt(long ms) {
            long s = ms / 1000;
            return s >= 3600 ? String.format(java.util.Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                    : String.format(java.util.Locale.ROOT, "%02d:%02d", s / 60, s % 60);
        }
    }

    /** 이전·재생·일시정지·다음 (동그란 반투명 버튼) */
    static final class Glyph extends View {
        static final int PREV = 0, PLAY = 1, PAUSE = 2, NEXT = 3;
        private int shape;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        Glyph(Context c, int shape) {
            super(c);
            this.shape = shape;
            setClickable(true);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(0x33FFFFFF);
            setBackground(new android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(0x40FFFFFF), bg, null));
        }

        void setShape(int s) {
            if (s != shape) {
                shape = s;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), s = Math.min(w, h) * 0.36f;
            float cx = w / 2, cy = h / 2;
            paint.setColor(0xFFFFFFFF);
            paint.setStyle(Paint.Style.FILL);
            path.reset();
            float bar = s * 0.22f;
            switch (shape) {
                case PLAY:
                    path.moveTo(cx - s * 0.38f, cy - s * 0.5f);
                    path.lineTo(cx + s * 0.55f, cy);
                    path.lineTo(cx - s * 0.38f, cy + s * 0.5f);
                    path.close();
                    c.drawPath(path, paint);
                    break;
                case PAUSE:
                    c.drawRoundRect(cx - s * 0.4f, cy - s * 0.5f, cx - s * 0.4f + bar * 1.3f, cy + s * 0.5f, bar / 2, bar / 2, paint);
                    c.drawRoundRect(cx + s * 0.4f - bar * 1.3f, cy - s * 0.5f, cx + s * 0.4f, cy + s * 0.5f, bar / 2, bar / 2, paint);
                    break;
                case PREV:
                case NEXT:
                    int dir = shape == NEXT ? 1 : -1;
                    float tip = cx + dir * s * 0.32f, back = cx - dir * s * 0.42f;
                    path.moveTo(back, cy - s * 0.45f);
                    path.lineTo(tip, cy);
                    path.lineTo(back, cy + s * 0.45f);
                    path.close();
                    c.drawPath(path, paint);
                    float bx = shape == NEXT ? tip : tip - bar;
                    c.drawRect(bx, cy - s * 0.45f, bx + bar, cy + s * 0.45f, paint);
                    break;
            }
        }
    }
}
