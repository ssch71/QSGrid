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
                (int) (150 * dp), Gravity.TOP);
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

    /* ---------- 플레이어 화면 (내부 화면 알림창 플레이어 모양, 직접 그림) ---------- */

    static final class PlayerView extends View {
        private static final int T_NONE = 0, T_CARD = 1, T_PREV = 2, T_PLAY = 3, T_NEXT = 4, T_LEFT = 5, T_RIGHT = 6, T_SEEK = 7;

        private final boolean tile;
        private final float dp, sp;
        private MediaController ctrl;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.text.TextPaint text = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final android.graphics.Matrix matrix = new android.graphics.Matrix();

        // 곡 정보
        private Bitmap art;
        private android.graphics.BitmapShader artShader;
        private int accent = 0xFFE8E8E8;
        private String title = "";
        private android.graphics.drawable.Drawable appIcon;
        private String device = "";
        private PlaybackState.CustomAction leftAction, rightAction;
        private android.graphics.drawable.Drawable leftIcon, rightIcon;

        // 배치
        private boolean full;
        private float padH, padV, topY, titleY, waveY, timeY, btnY, bs, x0, x1;
        private final android.graphics.RectF[] hit = new android.graphics.RectF[8];

        // 터치·애니메이션
        private int pressed = T_NONE;
        private float downX, downY, seekFrac = -1;
        private float phase, amp = 0.35f;
        private long lastFrame;
        private final int slop;

        PlayerView(Context ctx, boolean tile) {
            super(ctx);
            this.tile = tile;
            dp = ctx.getResources().getDisplayMetrics().density;
            sp = ctx.getResources().getDisplayMetrics().scaledDensity;
            slop = android.view.ViewConfiguration.get(ctx).getScaledTouchSlop();
            for (int i = 0; i < hit.length; i++) hit[i] = new android.graphics.RectF();
            text.setTypeface(android.graphics.Typeface.create("sec", android.graphics.Typeface.NORMAL));
            setClipToOutline(true);
            setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius());
                }
            });
        }

        private float radius() {
            return Math.min(getHeight() / 2f, (tile ? 26 : 30) * dp);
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
        }

        /* 높이에 맞춰 줄 배치: 넉넉하면 출력 기기·시간까지, 작으면 제목·막대·버튼만 */
        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            invalidateOutline();
            full = h >= 132 * dp;
            padH = (full ? 20 : 14) * dp;
            padV = (full ? 14 : 9) * dp;
            float topH = full ? 20 * dp : 0, titleH = (full ? 22 : 18) * dp, waveH = (full ? 26 : 20) * dp,
                    timeH = full ? 12 * dp : 0;
            float fixed = topH + titleH + waveH + timeH;
            float left = h - 2 * padV - fixed;
            bs = Math.max(24 * dp, Math.min(44 * dp, left * (full ? 0.82f : 0.9f)));
            int gaps = full ? 4 : 2;
            float gap = Math.max(0, (left - bs) / gaps);
            float y = padV;
            topY = y + topH / 2;
            y += topH + (full ? gap : 0);
            titleY = y + titleH / 2;
            y += titleH + gap;
            waveY = y + waveH * 0.62f;
            y += waveH;
            timeY = y + timeH / 2;
            y += timeH + (full ? gap : 0);
            btnY = Math.min(h - padV - bs / 2, y + gap + bs / 2);
            // 버튼 3개(+양옆 여유)가 가로에 들어가게
            bs = Math.min(bs, (w - 2 * padH) / 3.9f);
            x0 = padH + 4 * dp;
            x1 = w - padH - 4 * dp;
            updateShader();
        }

        void bind(MediaController c) {
            ctrl = c;
            if (getParent() instanceof ViewGroup) {
                ViewGroup parent = (ViewGroup) getParent();
                if (TAG_TILE.equals(getTag())) parent.post(() -> styleTile(parent, true));
                else parent.invalidate();
            }
            if (c == null) return;
            MediaMetadata md = c.getMetadata();
            CharSequence t = md != null ? md.getText(MediaMetadata.METADATA_KEY_TITLE) : null;
            CharSequence a = md != null ? md.getText(MediaMetadata.METADATA_KEY_ARTIST) : null;
            if (TextUtils.isEmpty(a) && md != null) a = md.getText(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
            title = (t != null ? t.toString() : "") + (!TextUtils.isEmpty(a) ? " • " + a : "");
            Bitmap bmp = null;
            if (md != null) {
                bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                if (bmp == null) bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
                if (bmp == null) bmp = md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            }
            if (bmp != art) {
                art = bmp;
                accent = bmp != null ? accentOf(bmp) : 0xFFE8E8E8;
                updateShader();
            }
            appIcon = icon(c.getPackageName());
            device = deviceName(c);
            // 내부 화면처럼 좋아요·셔플 같은 앱 버튼을 양옆에
            leftAction = rightAction = null;
            PlaybackState s = c.getPlaybackState();
            if (s != null && s.getCustomActions() != null) {
                List<PlaybackState.CustomAction> ca = s.getCustomActions();
                if (ca.size() > 0) leftAction = ca.get(0);
                if (ca.size() > 1) rightAction = ca.get(1);
            }
            leftIcon = actionIcon(c.getPackageName(), leftAction);
            rightIcon = actionIcon(c.getPackageName(), rightAction);
            invalidate();
        }

        private void updateShader() {
            if (art == null || getWidth() == 0 || getHeight() == 0) {
                artShader = null;
                return;
            }
            artShader = new android.graphics.BitmapShader(art, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
            float sc = Math.max(getWidth() / (float) art.getWidth(), getHeight() / (float) art.getHeight());
            matrix.reset();
            matrix.setScale(sc, sc);
            matrix.postTranslate((getWidth() - art.getWidth() * sc) / 2f, (getHeight() - art.getHeight() * sc) / 2f);
            artShader.setLocalMatrix(matrix);
        }

        /** 앨범 아트에서 가장 선명한 색 (진행 막대 색) */
        private static int accentOf(Bitmap b) {
            try {
                Bitmap s = Bitmap.createScaledBitmap(b.getConfig() == Bitmap.Config.HARDWARE ? b.copy(Bitmap.Config.ARGB_8888, false) : b, 24, 24, true);
                float[] score = new float[24];
                float[] hsv = new float[3];
                for (int y = 0; y < 24; y++) {
                    for (int x = 0; x < 24; x++) {
                        android.graphics.Color.colorToHSV(s.getPixel(x, y), hsv);
                        if (hsv[1] < 0.25f || hsv[2] < 0.3f) continue;
                        score[(int) (hsv[0] / 15f) % 24] += hsv[1] * hsv[2] * hsv[1];
                    }
                }
                int best = -1;
                for (int i = 0; i < 24; i++) if (score[i] > 0.6f && (best < 0 || score[i] > score[best])) best = i;
                if (best >= 0) return android.graphics.Color.HSVToColor(new float[]{best * 15f + 7.5f, 0.72f, 1f});
                // 선명한 색이 없으면 전체 평균 색을 밝게 (흑백이면 밝은 회색)
                long r = 0, g = 0, bl = 0;
                for (int y = 0; y < 24; y++) for (int x = 0; x < 24; x++) {
                    int px = s.getPixel(x, y);
                    r += (px >> 16) & 0xFF;
                    g += (px >> 8) & 0xFF;
                    bl += px & 0xFF;
                }
                android.graphics.Color.colorToHSV(android.graphics.Color.rgb((int) (r / 576), (int) (g / 576), (int) (bl / 576)), hsv);
                if (hsv[1] < 0.08f) return 0xFFE8E8E8;
                return android.graphics.Color.HSVToColor(new float[]{hsv[0], Math.max(0.45f, hsv[1]), 0.9f});
            } catch (Throwable t) {
                return 0xFFE8E8E8;
            }
        }

        private final Map<String, Object> cache = new java.util.HashMap<>();

        private android.graphics.drawable.Drawable icon(String pkg) {
            Object v = cache.get("app:" + pkg);
            if (v == null) {
                try {
                    v = getContext().getPackageManager().getApplicationIcon(pkg);
                } catch (Throwable t) {
                    v = Boolean.FALSE;
                }
                cache.put("app:" + pkg, v);
            }
            return v instanceof android.graphics.drawable.Drawable ? (android.graphics.drawable.Drawable) v : null;
        }

        private android.graphics.drawable.Drawable actionIcon(String pkg, PlaybackState.CustomAction a) {
            if (a == null || a.getIcon() == 0) return null;
            String key = pkg + "#" + a.getIcon();
            Object v = cache.get(key);
            if (v == null) {
                try {
                    v = getContext().createPackageContext(pkg, 0).getDrawable(a.getIcon());
                } catch (Throwable t) {
                    v = Boolean.FALSE;
                }
                cache.put(key, v);
            }
            return v instanceof android.graphics.drawable.Drawable ? ((android.graphics.drawable.Drawable) v).mutate() : null;
        }

        /** 출력 기기 이름: 블루투스 기기가 연결돼 있으면 그 이름, 아니면 "이 휴대전화" */
        private String deviceName(MediaController c) {
            try {
                MediaController.PlaybackInfo pi = c.getPlaybackInfo();
                if (pi != null && pi.getPlaybackType() == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) {
                    return appLabel(c.getPackageName());
                }
                android.media.AudioManager am = getContext().getSystemService(android.media.AudioManager.class);
                for (android.media.AudioDeviceInfo d : am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)) {
                    int t = d.getType();
                    if (t == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET
                            || t == android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER) {
                        if (!TextUtils.isEmpty(d.getProductName())) return d.getProductName().toString();
                    }
                }
            } catch (Throwable ignored) {
            }
            int id = getResources().getIdentifier("media_transfer_this_device_name", "string", SYSUI);
            return id != 0 ? getResources().getString(id) : "";
        }

        private String appLabel(String pkg) {
            try {
                PackageManager pm = getContext().getPackageManager();
                return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
            } catch (Throwable t) {
                return pkg;
            }
        }

        private boolean isPlaying() {
            PlaybackState s = ctrl != null ? ctrl.getPlaybackState() : null;
            return s != null && (s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_BUFFERING);
        }

        private long actions() {
            PlaybackState s = ctrl != null ? ctrl.getPlaybackState() : null;
            return s != null ? s.getActions() : 0;
        }

        private long duration() {
            MediaMetadata md = ctrl != null ? ctrl.getMetadata() : null;
            return md != null ? Math.max(0, md.getLong(MediaMetadata.METADATA_KEY_DURATION)) : 0;
        }

        private long position() {
            PlaybackState s = ctrl != null ? ctrl.getPlaybackState() : null;
            if (s == null) return 0;
            long pos = s.getPosition();
            if (s.getState() == PlaybackState.STATE_PLAYING) {
                pos += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
            }
            long d = duration();
            return d > 0 ? Math.max(0, Math.min(d, pos)) : Math.max(0, pos);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w == 0 || h == 0) return;
            // 배경: 앨범 아트 + 어둡게
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
            if (artShader != null) {
                paint.setShader(artShader);
                c.drawRect(0, 0, w, h, paint);
                paint.setShader(null);
            } else {
                paint.setColor(0xFF2A2A2E);
                c.drawRect(0, 0, w, h, paint);
            }
            paint.setShader(new android.graphics.LinearGradient(0, 0, 0, h, new int[]{0x59000000, 0x73000000, 0xA6000000},
                    null, android.graphics.Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, paint);
            paint.setShader(null);
            if (ctrl == null) return;

            // 위 줄: 출력 기기 + 출력 전환 아이콘
            if (full) {
                text.setTextSize(11 * sp);
                text.setFakeBoldText(true);
                text.setColor(0xF2FFFFFF);
                String dv = TextUtils.ellipsize(device, text, w - 2 * padH - 30 * dp, TextUtils.TruncateAt.END).toString();
                c.drawText(dv, padH, topY - (text.ascent() + text.descent()) / 2, text);
                drawOutputIcon(c, w - padH - 9 * dp, topY, 9 * dp);
            }

            // 제목: 앱 아이콘 + "곡 • 아티스트" (넘치면 왼쪽 정렬·말줄임)
            text.setTextSize((full ? 14 : 12) * sp);
            text.setFakeBoldText(true);
            text.setColor(0xFFFFFFFF);
            float is = (full ? 15 : 12) * dp;
            float avail = w - 2 * padH - (appIcon != null ? is + 6 * dp : 0);
            String tt = TextUtils.ellipsize(title, text, avail, TextUtils.TruncateAt.END).toString();
            float tw = text.measureText(tt) + (appIcon != null ? is + 6 * dp : 0);
            float tx = full ? Math.max(padH, (w - tw) / 2) : padH;
            if (appIcon != null) {
                appIcon.setBounds((int) tx, (int) (titleY - is / 2), (int) (tx + is), (int) (titleY + is / 2));
                appIcon.draw(c);
                tx += is + 6 * dp;
            }
            c.drawText(tt, tx, titleY - (text.ascent() + text.descent()) / 2, text);

            // 진행 막대 (내부처럼: 굵은 막대 + 재생한 부분 위에 넓게 출렁이는 물결 여러 겹)
            long dur = duration();
            boolean seekable = (actions() & PlaybackState.ACTION_SEEK_TO) != 0 && dur > 0;
            float frac = seekFrac >= 0 ? seekFrac : dur > 0 ? position() / (float) dur : 0;
            float xp = x0 + (x1 - x0) * frac;
            long now = SystemClock.uptimeMillis();
            float dt = lastFrame == 0 ? 0 : Math.min(100, now - lastFrame) / 1000f;
            lastFrame = now;
            boolean playing = isPlaying();
            amp += ((playing ? 1f : 0.25f) - amp) * Math.min(1f, dt * 3f);
            if (playing) phase += dt * 1.7f;
            float line = (full ? 6 : 4.5f) * dp;
            float r = (full ? 9.5f : 7.5f) * dp;
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(line);
            paint.setColor(0x59FFFFFF);
            float restStart = Math.min(xp + r + 4 * dp + line / 2, x1);
            if (restStart < x1) c.drawLine(restStart, waveY, x1, waveY, paint);
            if (dur > 0 && xp > x0) {
                float waveH = (full ? 17 : 11) * dp * amp;
                int light = blend(accent, 0xFFFFFFFF, 0.55f), lighter = blend(accent, 0xFFFFFFFF, 0.8f);
                drawWave(c, x0, xp, waveY - line / 2, waveH, (accent & 0x00FFFFFF) | 0xCC000000, 0f, 1.15f, 0.62f);
                drawWave(c, x0, xp, waveY - line / 2, waveH * 0.82f, (light & 0x00FFFFFF) | 0xB3000000, 2.3f, 1.6f, 0.5f);
                drawWave(c, x0, xp, waveY - line / 2, waveH * 0.6f, (lighter & 0x00FFFFFF) | 0x99000000, 4.1f, 0.9f, 0.4f);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(line);
                paint.setColor(accent);
                c.drawLine(x0, waveY, Math.max(x0, xp - r), waveY, paint);
            }
            if (dur > 0) {
                paint.setStyle(Paint.Style.FILL);
                paint.setShadowLayer(6 * dp, 0, 0, (accent & 0x00FFFFFF) | 0x99000000);
                paint.setColor(0xFFFFFFFF);
                c.drawCircle(xp, waveY, r, paint);
                paint.clearShadowLayer();
                paint.setColor(accent);
                c.drawCircle(xp, waveY, r - 3 * dp, paint);
            }
            hit[T_SEEK].set(x0 - 12 * dp, waveY - 16 * dp, x1 + 12 * dp, waveY + 14 * dp);
            if (!seekable) hit[T_SEEK].setEmpty();

            if (full && dur > 0) {
                text.setTextSize(10 * sp);
                text.setFakeBoldText(false);
                text.setColor(0xCCFFFFFF);
                long shown = seekFrac >= 0 ? (long) (seekFrac * dur) : position();
                float ty = timeY - (text.ascent() + text.descent()) / 2;
                c.drawText(fmt(shown), x0 - 2 * dp, ty, text);
                String tot = fmt(dur);
                c.drawText(tot, x1 + 2 * dp - text.measureText(tot), ty, text);
            }

            // 버튼: [앱 버튼] 이전 재생 다음 [앱 버튼]
            float cx = w / 2f, step = bs * 1.32f;
            long act = actions();
            drawButton(c, T_PREV, cx - step, Glyph.PREV, (act & PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0);
            drawButton(c, T_PLAY, cx, playing ? Glyph.PAUSE : Glyph.PLAY, true);
            drawButton(c, T_NEXT, cx + step, Glyph.NEXT, (act & PlaybackState.ACTION_SKIP_TO_NEXT) != 0);
            boolean roomForSide = cx - 2 * step - bs / 2 >= padH * 0.5f;
            drawSide(c, T_LEFT, cx - 2 * step, roomForSide ? leftIcon : null);
            drawSide(c, T_RIGHT, cx + 2 * step, roomForSide ? rightIcon : null);

            if ((playing || Math.abs(amp - 0.3f) > 0.01f) && isShown()) postInvalidateDelayed(33);
        }

        /**
         * 넓은 봉우리 물결: 길이에 맞춘 파장(cycles 개), 양 끝은 0, 오른쪽(현재 위치 쪽) 가운데가 높게.
         * 겹마다 위상·속도가 달라 천천히 출렁임.
         */
        private void drawWave(Canvas c, float a, float b, float base, float height, int color, float off, float cycles, float speed) {
            float len = b - a;
            if (len < 4 * dp) return;
            path.reset();
            path.moveTo(a, base);
            float k = (float) (2 * Math.PI * cycles / Math.max(len, 120 * dp));
            for (float x = a; x <= b + 0.5f; x += 2 * dp) {
                float t = (x - a) / len;
                float env = (float) Math.pow(Math.sin(Math.PI * Math.min(1f, t)), 1.4) * (0.35f + 0.65f * t);
                float v = (float) (0.55 + 0.45 * Math.sin((x - a) * k - phase * speed * 2.2 + off));
                path.lineTo(Math.min(x, b), base - height * v * env);
            }
            path.lineTo(b, base);
            path.close();
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new android.graphics.LinearGradient(0, base - height, 0, base,
                    (color & 0x00FFFFFF) | (((color >>> 24) * 3 / 4) << 24), color, android.graphics.Shader.TileMode.CLAMP));
            c.drawPath(path, paint);
            paint.setShader(null);
        }

        private static int blend(int a, int b, float f) {
            int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
            int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
            return 0xFF000000 | ((int) (ar + (br - ar) * f) << 16) | ((int) (ag + (bg - ag) * f) << 8) | (int) (ab + (bb - ab) * f);
        }

        private final Glyph glyph = new Glyph();

        private void drawButton(Canvas c, int id, float cx, int shape, boolean enabled) {
            float r = bs / 2;
            hit[id].set(cx - r, btnY - r, cx + r, btnY + r);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(pressed == id ? 0x59FFFFFF : 0x33FFFFFF);
            c.drawCircle(cx, btnY, r, paint);
            paint.setColor(enabled ? 0xFFFFFFFF : 0x66FFFFFF);
            glyph.draw(c, paint, path, shape, cx, btnY, bs * 0.36f);
        }

        private void drawSide(Canvas c, int id, float cx, android.graphics.drawable.Drawable d) {
            if (d == null) {
                hit[id].setEmpty();
                return;
            }
            float s = bs * 0.5f;
            hit[id].set(cx - bs / 2, btnY - bs / 2, cx + bs / 2, btnY + bs / 2);
            d.setTint(pressed == id ? 0xB3FFFFFF : 0xFFFFFFFF);
            d.setBounds((int) (cx - s / 2), (int) (btnY - s / 2), (int) (cx + s / 2), (int) (btnY + s / 2));
            d.draw(c);
        }

        private void drawOutputIcon(Canvas c, float cx, float cy, float r) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.8f * dp);
            paint.setColor(0xF2FFFFFF);
            c.drawArc(cx - r, cy - r, cx + r, cy + r, -70, 320, false, paint);
            paint.setStyle(Paint.Style.FILL);
            path.reset();
            path.moveTo(cx - r * 0.75f, cy - r * 0.45f);
            path.lineTo(cx + r * 0.05f, cy);
            path.lineTo(cx - r * 0.75f, cy + r * 0.45f);
            path.close();
            c.drawPath(path, paint);
        }

        private int target(float x, float y) {
            for (int id : new int[]{T_PREV, T_PLAY, T_NEXT, T_LEFT, T_RIGHT}) {
                android.graphics.RectF r = hit[id];
                if (!r.isEmpty() && x >= r.left - 6 * dp && x <= r.right + 6 * dp && y >= r.top - 6 * dp && y <= r.bottom + 6 * dp) return id;
            }
            if (hit[T_SEEK].contains(x, y)) return T_SEEK;
            return T_CARD;
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent e) {
            if (ctrl == null) return false;
            float x = e.getX(), y = e.getY();
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    downX = x;
                    downY = y;
                    pressed = target(x, y);
                    if (pressed == T_SEEK) {
                        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                        seekFrac = Math.max(0, Math.min(1, (x - x0) / (x1 - x0)));
                    }
                    invalidate();
                    return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    if (pressed == T_SEEK) {
                        seekFrac = Math.max(0, Math.min(1, (x - x0) / (x1 - x0)));
                        invalidate();
                    } else if (pressed != T_NONE && Math.hypot(x - downX, y - downY) > slop) {
                        pressed = T_NONE;
                        invalidate();
                    }
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                    int p = pressed;
                    pressed = T_NONE;
                    if (p == T_SEEK) {
                        long d = duration();
                        if (d > 0) ctrl.getTransportControls().seekTo((long) (seekFrac * d));
                        seekFrac = -1;
                    } else {
                        perform(p);
                    }
                    invalidate();
                    return true;
                case android.view.MotionEvent.ACTION_CANCEL:
                    pressed = T_NONE;
                    seekFrac = -1;
                    invalidate();
                    return true;
            }
            return true;
        }

        private void perform(int p) {
            MediaController.TransportControls tc = ctrl.getTransportControls();
            try {
                switch (p) {
                    case T_PREV:
                        tc.skipToPrevious();
                        break;
                    case T_NEXT:
                        tc.skipToNext();
                        break;
                    case T_PLAY:
                        if (isPlaying()) tc.pause();
                        else tc.play();
                        break;
                    case T_LEFT:
                        if (leftAction != null) tc.sendCustomAction(leftAction, leftAction.getExtras());
                        break;
                    case T_RIGHT:
                        if (rightAction != null) tc.sendCustomAction(rightAction, rightAction.getExtras());
                        break;
                    case T_CARD:
                        openApp(ctrl.getSessionActivity());
                        break;
                }
            } catch (Throwable ignored) {
            }
        }

        private static String fmt(long ms) {
            long s = ms / 1000;
            return s >= 3600 ? String.format(java.util.Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                    : String.format(java.util.Locale.ROOT, "%02d:%02d", s / 60, s % 60);
        }

        /**
         * 순정 커버 알림 누르기와 같게: 커버 패널을 닫고(SubscreenUtil.closeSubscreenPanel),
         * 잠금 해제·펼침 뒤 앱이 열리게 맡김 (KeyguardManager.semSetPendingIntentAfterUnlock + showCoverToast).
         */
        private void openApp(PendingIntent pi) {
            if (pi == null) return;
            ClassLoader cl = getContext().getClassLoader();
            try {
                Class<?> dep = Class.forName("com.android.systemui.Dependency", false, cl);
                Object d = Refl.getStaticObjectField(dep, "sDependency");
                Object util = Refl.callMethod(d, "getDependencyInner", Class.forName("com.android.systemui.qp.util.SubscreenUtil", false, cl));
                if (util != null) Refl.callMethod(util, "closeSubscreenPanel");
            } catch (Throwable t) {
                Hooks.log("cover close panel: " + t);
            }
            try {
                android.app.KeyguardManager km = getContext().getSystemService(android.app.KeyguardManager.class);
                android.content.Intent extra = new android.content.Intent();
                extra.putExtra("showCoverToast", true);
                extra.putExtra("ignoreKeyguardState", true);
                java.lang.reflect.Method m = android.app.KeyguardManager.class.getMethod("semSetPendingIntentAfterUnlock",
                        PendingIntent.class, android.content.Intent.class);
                m.invoke(km, pi, extra);
            } catch (Throwable t) {
                Hooks.log("cover open app: " + t);
                try {
                    pi.send();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 이전·재생·일시정지·다음 모양 */
    static final class Glyph {
        static final int PREV = 0, PLAY = 1, PAUSE = 2, NEXT = 3;

        void draw(Canvas c, Paint paint, Path path, int shape, float cx, float cy, float s) {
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
                default:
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
