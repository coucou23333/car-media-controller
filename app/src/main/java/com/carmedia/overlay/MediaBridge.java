package com.carmedia.overlay;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;

import java.io.InputStream;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 媒体状态中枢：
 * 1) 通过 MediaSessionManager.getActiveSessions（依赖通知使用权）拿到车机上正在播放的会话；
 * 2) 会话不可用时用通知解析出来的信息兜底（封面 / 歌名 / 歌手 / 会话 token）；
 * 3) 把状态变更推给悬浮窗和主界面，并通过 MediaController 执行上一首 / 播放暂停 / 下一首。
 */
public class MediaBridge {

    private static final String TAG = "MediaBridge";
    private static final long POLL_INTERVAL_MS = 1200L;

    private static MediaBridge sInstance;

    public interface Listener {
        void onMediaStateChanged(MediaState state);
    }

    /** 对外暴露的一份状态快照 */
    public static class MediaState {
        public String title = "";
        public String artist = "";
        public String album = "";
        public Bitmap art;
        public boolean playing;
        public boolean hasTrack;
        public String hint = "";

        public MediaState copy() {
            MediaState s = new MediaState();
            s.title = title;
            s.artist = artist;
            s.album = album;
            s.art = art;
            s.playing = playing;
            s.hasTrack = hasTrack;
            s.hint = hint;
            return s;
        }

        public boolean sameContent(MediaState o) {
            return o != null
                    && eq(title, o.title)
                    && eq(artist, o.artist)
                    && eq(album, o.album)
                    && art == o.art
                    && playing == o.playing
                    && hasTrack == o.hasTrack
                    && eq(hint, o.hint);
        }

        private static boolean eq(String a, String b) {
            return a == null ? b == null : a.equals(b);
        }
    }

    public static synchronized MediaBridge get(Context context) {
        if (sInstance == null) {
            sInstance = new MediaBridge(context.getApplicationContext());
        }
        return sInstance;
    }

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final ExecutorService artExecutor = Executors.newSingleThreadExecutor();
    private final ComponentName listenerComponent;

    private final MediaSessionManager sessionManager;

    private MediaController controller;
    private MediaController.Callback controllerCallback;

    private boolean tracking;
    private boolean sessionListenerRegistered;
    private int refCount;

    // 来自 MediaSession 的数据
    private String ctrlTitle = "";
    private String ctrlArtist = "";
    private String ctrlAlbum = "";
    private Bitmap ctrlArt;
    private boolean ctrlPlaying;

    // 来自通知的数据（兜底）
    private String fbTitle = "";
    private String fbArtist = "";
    private Bitmap fbArt;
    private MediaSession.Token fbToken;
    private String requestedArtUri;
    private String uriArtKey;
    private Bitmap uriArt;

    private MediaState last = new MediaState();

    private MediaBridge(Context ctx) {
        this.context = ctx;
        this.listenerComponent = new ComponentName(ctx, MediaNotificationListener.class);
        this.sessionManager = (MediaSessionManager) ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
    }

    // ---------------- 生命周期 / 订阅 ----------------

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    /** 引用计数，主界面与悬浮窗服务可同时订阅 */
    public synchronized void acquire() {
        refCount++;
        if (!tracking) {
            startTracking();
        }
    }

    public synchronized void release() {
        refCount = Math.max(0, refCount - 1);
        if (refCount == 0) {
            stopTracking();
        }
    }

    public MediaState getState() {
        return last.copy();
    }

    public boolean isTracking() {
        return tracking;
    }

    /** 通知使用权是否已授予 */
    public boolean hasNotificationAccess() {
        try {
            NotificationManager nm =
                    (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            return nm != null && nm.isNotificationListenerAccessGranted(listenerComponent);
        } catch (Throwable t) {
            Log.w(TAG, "check notification access failed", t);
            return false;
        }
    }

    private void startTracking() {
        tracking = true;
        attachSessionListener();
        refreshSessions();
        mainHandler.removeCallbacks(pollRunnable);
        mainHandler.postDelayed(pollRunnable, POLL_INTERVAL_MS);
        publish();
    }

    private void stopTracking() {
        tracking = false;
        mainHandler.removeCallbacks(pollRunnable);
        detachSessionListener();
        setController(null);
        publish();
    }

    /** 用户从系统设置返回、通知使用权状态可能变化时调用 */
    public void onPermissionMaybeChanged() {
        if (!tracking) {
            publish();
            return;
        }
        if (hasNotificationAccess()) {
            attachSessionListener();
            refreshSessions();
        } else {
            detachSessionListener();
            setController(null);
        }
        publish();
    }

    // ---------------- MediaSession ----------------

    private void attachSessionListener() {
        if (sessionListenerRegistered || !hasNotificationAccess() || sessionManager == null) {
            return;
        }
        try {
            sessionManager.addOnActiveSessionsChangedListener(
                    sessionsChangedListener, listenerComponent, mainHandler);
            sessionListenerRegistered = true;
        } catch (Throwable t) {
            Log.w(TAG, "addOnActiveSessionsChangedListener failed", t);
        }
    }

    private void detachSessionListener() {
        if (!sessionListenerRegistered || sessionManager == null) {
            return;
        }
        try {
            sessionManager.removeOnActiveSessionsChangedListener(sessionsChangedListener);
        } catch (Throwable t) {
            Log.w(TAG, "removeOnActiveSessionsChangedListener failed", t);
        }
        sessionListenerRegistered = false;
    }

    private void refreshSessions() {
        if (sessionManager == null || !hasNotificationAccess()) {
            return;
        }
        try {
            List<MediaController> sessions = sessionManager.getActiveSessions(listenerComponent);
            onActiveSessionsChanged(sessions);
        } catch (SecurityException e) {
            Log.w(TAG, "getActiveSessions denied", e);
            setController(null);
        } catch (Throwable t) {
            Log.w(TAG, "getActiveSessions failed", t);
        }
    }

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsChangedListener =
            new MediaSessionManager.OnActiveSessionsChangedListener() {
                @Override
                public void onActiveSessionsChanged(List<MediaController> controllers) {
                    MediaBridge.this.onActiveSessionsChanged(controllers);
                }
            };

    private void onActiveSessionsChanged(List<MediaController> controllers) {
        if (controllers == null || controllers.isEmpty()) {
            // 列表为空时不要立刻丢掉从通知 token 建起来的控制器，除非它确实已经失效
            if (controller != null && !isControllerUsable(controller)) {
                setController(null);
            }
            return;
        }
        // 优先保留当前会话，其次选正在播放的，最后取第一个
        MediaController keep = null;
        MediaController playing = null;
        for (MediaController c : controllers) {
            if (keep == null && controller != null && sameSession(c, controller)) {
                keep = c;
            }
            if (playing == null && isPlaying(c)) {
                playing = c;
            }
        }
        if (keep != null) {
            setController(keep);
        } else if (playing != null) {
            setController(playing);
        } else {
            setController(controllers.get(0));
        }
    }

    private boolean sameSession(MediaController a, MediaController b) {
        try {
            MediaSession.Token ta = a.getSessionToken();
            MediaSession.Token tb = b.getSessionToken();
            return ta != null && ta.equals(tb);
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean isPlaying(MediaController c) {
        try {
            PlaybackState ps = c.getPlaybackState();
            return ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean isControllerUsable(MediaController c) {
        try {
            return c.getPlaybackState() != null;
        } catch (Throwable t) {
            return false;
        }
    }

    private void setController(MediaController next) {
        if (controller != null && controllerCallback != null) {
            try {
                controller.unregisterCallback(controllerCallback);
            } catch (Throwable ignored) {
            }
        }
        controller = next;
        controllerCallback = null;
        if (controller != null) {
            controllerCallback = new MediaController.Callback() {
                @Override
                public void onMetadataChanged(MediaMetadata metadata) {
                    readControllerState();
                }

                @Override
                public void onPlaybackStateChanged(PlaybackState playbackState) {
                    readControllerState();
                }

                @Override
                public void onSessionDestroyed() {
                    // 播放器退出 / 断开，交给会话列表或通知兜底重新选择
                    setController(null);
                    mainHandler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            refreshSessions();
                        }
                    }, 300L);
                }
            };
            try {
                controller.registerCallback(controllerCallback, mainHandler);
            } catch (Throwable t) {
                Log.w(TAG, "registerCallback failed", t);
            }
        }
        readControllerState();
    }

    private void readControllerState() {
        MediaController c = controller;
        if (c == null) {
            ctrlTitle = "";
            ctrlArtist = "";
            ctrlAlbum = "";
            ctrlArt = null;
            ctrlPlaying = false;
            publish();
            return;
        }
        MediaMetadata md = null;
        PlaybackState ps = null;
        try {
            md = c.getMetadata();
        } catch (Throwable t) {
            Log.w(TAG, "getMetadata failed", t);
        }
        try {
            ps = c.getPlaybackState();
        } catch (Throwable t) {
            Log.w(TAG, "getPlaybackState failed", t);
        }

        ctrlTitle = md == null ? "" : safe(md.getString(MediaMetadata.METADATA_KEY_TITLE));
        ctrlArtist = md == null ? "" : firstNonEmpty(
                md.getString(MediaMetadata.METADATA_KEY_ARTIST),
                md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
                md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE));
        ctrlAlbum = md == null ? "" : safe(md.getString(MediaMetadata.METADATA_KEY_ALBUM));
        ctrlArt = extractArt(md);
        ctrlPlaying = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;

        publish();
    }

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!tracking) {
                return;
            }
            // 兜底轮询：部分车机播放器不派发 onPlaybackStateChanged / onMetadataChanged
            if (controller != null) {
                readControllerState();
            } else {
                publish();
            }
            mainHandler.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    // ---------------- 通知兜底 ----------------

    /**
     * 由 MediaNotificationListener 推送过来的通知快照。
     *
     * @param token  通知里携带的 MediaSession token（可能为 null）
     * @param title  通知标题（一般是歌名）
     * @param artist 通知副标题（一般是歌手）
     * @param art    通知大图标（一般是专辑封面）
     */
    public void applyNotificationSnapshot(MediaSession.Token token, String title, String artist, Bitmap art) {
        String t = safe(title);
        String a = safe(artist);
        boolean changed = !t.equals(fbTitle) || !a.equals(fbArtist) || art != fbArt;
        fbTitle = t;
        fbArtist = a;
        fbArt = art;

        if (token != null && (fbToken == null || !token.equals(fbToken))) {
            fbToken = token;
            adoptNotificationSession(token);
        } else if (token == null) {
            fbToken = null;
        }
        if (changed) {
            publish();
        }
    }

    /**
     * 有些播放器不把会话标记为 active，getActiveSessions 拿不到；
     * 此时用通知里带过来的 token 直接建 MediaController。
     */
    @SuppressWarnings("deprecation")
    private void adoptNotificationSession(MediaSession.Token token) {
        if (controller != null || !hasNotificationAccess()) {
            return;
        }
        try {
            MediaController c = new MediaController(context, token);
            setController(c);
        } catch (Throwable t) {
            Log.w(TAG, "adopt notification session failed", t);
        }
    }

    // ---------------- 状态拼装 ----------------

    private void publish() {
        MediaState next = buildState();
        if (next.sameContent(last)) {
            return;
        }
        last = next;
        for (Listener l : listeners) {
            try {
                l.onMediaStateChanged(next.copy());
            } catch (Throwable t) {
                Log.w(TAG, "listener error", t);
            }
        }
    }

    private MediaState buildState() {
        MediaState s = new MediaState();
        if (!ctrlTitle.isEmpty()) {
            s.title = ctrlTitle;
            s.artist = ctrlArtist;
            s.album = ctrlAlbum;
            s.art = ctrlArt != null ? ctrlArt : fbArt;
            s.playing = ctrlPlaying;
            s.hasTrack = true;
        } else if (!fbTitle.isEmpty()) {
            s.title = fbTitle;
            s.artist = fbArtist;
            s.art = fbArt;
            s.playing = isMusicActive();
            s.hasTrack = true;
        } else {
            s.hasTrack = false;
            s.playing = isMusicActive();
        }

        if (!hasNotificationAccess()) {
            s.hint = "需要开启通知使用权（设置 > 通知使用权 > 车机媒体控制）";
        } else if (!tracking) {
            s.hint = "控制器未启动，请点击「启动悬浮控制器」";
        } else if (!s.hasTrack) {
            s.hint = "未检测到正在播放的媒体，请先在车机上打开音乐 / 电台";
        }
        return s;
    }

    public boolean isMusicActive() {
        try {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            return am != null && am.isMusicActive();
        } catch (Throwable t) {
            return false;
        }
    }

    // ---------------- 控制 ----------------

    public void previous() {
        MediaController c = controller;
        if (c != null) {
            try {
                c.getTransportControls().skipToPrevious();
                refreshSoon();
                return;
            } catch (Throwable t) {
                Log.w(TAG, "skipToPrevious failed", t);
            }
        }
        sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS);
    }

    public void next() {
        MediaController c = controller;
        if (c != null) {
            try {
                c.getTransportControls().skipToNext();
                refreshSoon();
                return;
            } catch (Throwable t) {
                Log.w(TAG, "skipToNext failed", t);
            }
        }
        sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT);
    }

    public void togglePlayPause() {
        MediaController c = controller;
        boolean playing = false;
        PlaybackState ps = null;
        if (c != null) {
            try {
                ps = c.getPlaybackState();
            } catch (Throwable ignored) {
            }
            playing = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
            try {
                if (playing) {
                    c.getTransportControls().pause();
                } else {
                    c.getTransportControls().play();
                }
                refreshSoon();
                return;
            } catch (Throwable t) {
                Log.w(TAG, "play/pause failed", t);
            }
        }
        sendMediaKey(playing ? KeyEvent.KEYCODE_MEDIA_PAUSE : KeyEvent.KEYCODE_MEDIA_PLAY);
    }

    /** 没有可用 MediaController 时，用媒体按键兜底，系统会转给当前播放器 */
    private void sendMediaKey(int keyCode) {
        try {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
            am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
            refreshSoon();
        } catch (Throwable t) {
            Log.w(TAG, "dispatchMediaKeyEvent failed", t);
        }
    }

    private void refreshSoon() {
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                readControllerState();
            }
        }, 180L);
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                readControllerState();
            }
        }, 650L);
    }

    // ---------------- 封面处理 ----------------

    private Bitmap extractArt(MediaMetadata md) {
        if (md == null) {
            return null;
        }
        Bitmap bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (bmp == null) {
            bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
        }
        if (bmp == null) {
            bmp = md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        }
        if (bmp == null) {
            String uri = md.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
            if (uri == null) {
                uri = md.getString(MediaMetadata.METADATA_KEY_ART_URI);
            }
            if (uri != null && !uri.isEmpty()) {
                // 已经下载过同一个 uri 的封面就直接复用，避免每轮轮询都回退成占位图
                if (uri.equals(uriArtKey) && uriArt != null) {
                    return uriArt;
                }
                requestArt(uri);
            }
        }
        return bmp;
    }

    private void requestArt(final String uriString) {
        if (uriString == null || uriString.isEmpty() || uriString.equals(requestedArtUri)) {
            return;
        }
        requestedArtUri = uriString;
        artExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final Bitmap bmp = decodeArt(uriString);
                if (bmp != null) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            uriArtKey = uriString;
                            uriArt = bmp;
                            ctrlArt = bmp;
                            publish();
                        }
                    });
                }
            }
        });
    }

    private Bitmap decodeArt(String uriString) {
        try {
            Uri uri = Uri.parse(uriString);
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    return null;
                }
                BitmapFactory.decodeStream(in, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return null;
            }
            int sample = 1;
            int max = Math.max(bounds.outWidth, bounds.outHeight);
            while (max / sample > 720) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                return in == null ? null : BitmapFactory.decodeStream(in, null, opts);
            }
        } catch (Throwable t) {
            Log.w(TAG, "decode art failed: " + uriString, t);
            return null;
        }
    }

    // ---------------- 工具 ----------------

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return "";
    }
}
