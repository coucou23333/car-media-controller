package com.carmedia.overlay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.os.IBinder;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.util.DisplayMetrics;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 悬浮控制面板：前台服务持有 TYPE_APPLICATION_OVERLAY 窗口，
 * 订阅 MediaBridge 状态，按钮走 MediaController 的 transportControls。
 */
public class MediaOverlayService extends Service implements MediaBridge.Listener {

    private static final String TAG = "MediaOverlayService";
    public static final String ACTION_STOP = "com.carmedia.overlay.action.STOP";

    private static final int NOTIF_ID = 1101;
    private static final String CHANNEL_ID = "car_media_overlay";
    private static final int PANEL_CORNER_DP = 18;
    private static final int COVER_CORNER_DP = 14;

    public static volatile boolean running = false;

    private WindowManager windowManager;
    private View panel;
    private View panelContent;
    private WindowManager.LayoutParams panelParams;
    private OverlaySettings settings;
    private int baseWidth;
    private int baseHeight;

    private ImageView coverView;
    private TextView titleView;
    private TextView artistView;
    private ImageButton playButton;

    private MediaBridge bridge;
    private boolean attached;
    private int lastArtHash;

    public static void start(Context context) {
        Intent intent = new Intent(context, MediaOverlayService.class);
        try {
            context.startForegroundService(intent);
        } catch (Throwable t) {
            Log.w(TAG, "start service failed", t);
        }
    }

    public static void stop(Context context) {
        if (!running) {
            return;
        }
        Intent intent = new Intent(context, MediaOverlayService.class);
        intent.setAction(ACTION_STOP);
        try {
            context.startService(intent);
        } catch (Throwable t) {
            Log.w(TAG, "stop service failed", t);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        bridge = MediaBridge.get(this);
        settings = OverlaySettings.read(this);
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        createChannel();
        startForeground(NOTIF_ID, buildNotification(bridge.getState()));

        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "overlay permission missing, stop self");
            stopSelf();
            return;
        }
        if (!showPanel()) {
            stopSelf();
            return;
        }
        running = true;
        getSharedPreferences(OverlaySettings.PREFS, MODE_PRIVATE)
                .registerOnSharedPreferenceChangeListener(settingsListener);
        bridge.addListener(this);
        bridge.acquire();
        bridge.onPermissionMaybeChanged();
        onMediaStateChanged(bridge.getState());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        // 被系统杀掉后自动恢复悬浮面板
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        getSharedPreferences(OverlaySettings.PREFS, MODE_PRIVATE)
                .unregisterOnSharedPreferenceChangeListener(settingsListener);
        if (bridge != null) {
            bridge.removeListener(this);
            bridge.release();
        }
        removePanel();
        super.onDestroy();
    }

    // ---------------- 悬浮窗 ----------------

    private boolean showPanel() {
        try {
            LayoutInflater inflater = LayoutInflater.from(this);
            panel = inflater.inflate(R.layout.overlay_panel, null, false);

            coverView = panel.findViewById(R.id.cover);
            // clipToOutline 的 XML 属性从 API 31 才有，这里用代码设置，保证 10 上也是圆角封面
            coverView.setClipToOutline(true);
            titleView = panel.findViewById(R.id.track_title);
            artistView = panel.findViewById(R.id.track_artist);
            playButton = panel.findViewById(R.id.btn_play);

            bindControl(panel.findViewById(R.id.btn_prev), new Runnable() {
                @Override
                public void run() {
                    bridge.previous();
                }
            });
            bindControl(playButton, new Runnable() {
                @Override
                public void run() {
                    bridge.togglePlayPause();
                }
            });
            bindControl(panel.findViewById(R.id.btn_next), new Runnable() {
                @Override
                public void run() {
                    bridge.next();
                }
            });
            panelContent = panel.findViewById(R.id.panel_content);
            panelContent.setPivotX(0f);
            panelContent.setPivotY(0f);
            // 面板宽度固定（12+88+12+160+12），高度随系统字号变化，量一次作为基准
            panelContent.measure(
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            baseWidth = panelContent.getMeasuredWidth();
            baseHeight = panelContent.getMeasuredHeight();

            panelParams = buildLayoutParams();
            windowManager.addView(panel, panelParams);
            attached = true;
            applyAppearance();
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "show panel failed", t);
            toast("悬浮面板显示失败，请检查悬浮窗权限");
            return false;
        }
    }

    private WindowManager.LayoutParams buildLayoutParams() {
        float scale = settings.scalePercent / 100f;
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                Math.max(1, Math.round(baseWidth * scale)),
                Math.max(1, Math.round(baseHeight * scale)),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        return params;
    }

    private final SharedPreferences.OnSharedPreferenceChangeListener settingsListener =
            new SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override
                public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
                    applyAppearance();
                }
            };

    /** 按设置应用：整体缩放、背景透明度、圆角、固定位置 + 水平/垂直微调 */
    private void applyAppearance() {
        if (!attached || panel == null || panelParams == null) {
            return;
        }
        settings = OverlaySettings.read(this);
        float scale = settings.scalePercent / 100f;
        int width = Math.max(1, Math.round(baseWidth * scale));
        int height = Math.max(1, Math.round(baseHeight * scale));

        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.argb(Math.round(255f * settings.opacityPercent / 100f), 18, 20, 23));
        background.setCornerRadius(dp(PANEL_CORNER_DP));
        background.setStroke(Math.max(1, dp(1)), Color.argb(31, 255, 255, 255));
        panel.setBackground(background);

        GradientDrawable coverBackground = new GradientDrawable();
        coverBackground.setColor(Color.rgb(39, 43, 49));
        coverBackground.setCornerRadius(dp(COVER_CORNER_DP));
        coverView.setBackground(coverBackground);

        panelContent.setScaleX(scale);
        panelContent.setScaleY(scale);

        if (!settings.fixed) {
            // 自由拖动模式：保留当前位置，只更新尺寸/外观
            panelParams.width = width;
            panelParams.height = height;
            panel.setOnTouchListener(dragListener);
            try {
                windowManager.updateViewLayout(panel, panelParams);
            } catch (Throwable t) {
                Log.w(TAG, "updateViewLayout failed", t);
            }
            return;
        }
        panel.setOnTouchListener(null);

        DisplayMetrics metrics = new DisplayMetrics();
        windowManager.getDefaultDisplay().getRealMetrics(metrics);
        int margin = dp(32);
        int column = settings.anchor % 3;
        int row = settings.anchor / 3;

        int x;
        if (column == 0) {
            x = margin + dp(settings.offsetX);
        } else if (column == 1) {
            x = (metrics.widthPixels - width) / 2 + dp(settings.offsetX);
        } else {
            x = metrics.widthPixels - width - margin - dp(settings.offsetX);
        }
        int y;
        if (row == 0) {
            y = margin + dp(settings.offsetY);
        } else if (row == 1) {
            y = (metrics.heightPixels - height) / 2 + dp(settings.offsetY);
        } else {
            y = metrics.heightPixels - height - margin - dp(settings.offsetY);
        }

        panelParams.gravity = Gravity.TOP | Gravity.START;
        panelParams.width = width;
        panelParams.height = height;
        panelParams.x = x;
        panelParams.y = y;
        try {
            windowManager.updateViewLayout(panel, panelParams);
        } catch (Throwable t) {
            Log.w(TAG, "updateViewLayout failed", t);
        }
    }


    private void removePanel() {
        if (panel != null && attached) {
            try {
                windowManager.removeView(panel);
            } catch (Throwable t) {
                Log.w(TAG, "removeView failed", t);
            }
        }
        attached = false;
        panel = null;
    }

    private void bindControl(View view, final Runnable action) {
        if (view == null) {
            return;
        }
        view.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                action.run();
            }
        });
    }

    /** 关闭“固定位置”后，面板可用手指拖动 */
    private final View.OnTouchListener dragListener = new View.OnTouchListener() {
        private float downRawX;
        private float downRawY;
        private int startX;
        private int startY;
        private boolean dragging;

        @Override
        public boolean onTouch(View v, MotionEvent event) {
            if (panelParams == null) {
                return false;
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = event.getRawX();
                    downRawY = event.getRawY();
                    startX = panelParams.x;
                    startY = panelParams.y;
                    dragging = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    int dx = (int) (event.getRawX() - downRawX);
                    int dy = (int) (event.getRawY() - downRawY);
                    if (!dragging && Math.hypot(dx, dy) > dp(8)) {
                        dragging = true;
                    }
                    if (dragging) {
                        int maxX = Math.max(0, getResources().getDisplayMetrics().widthPixels - v.getWidth());
                        int maxY = Math.max(0, getResources().getDisplayMetrics().heightPixels - v.getHeight());
                        panelParams.x = Math.max(0, Math.min(startX + dx, maxX));
                        panelParams.y = Math.max(0, Math.min(startY + dy, maxY));
                        try {
                            windowManager.updateViewLayout(panel, panelParams);
                        } catch (Throwable t) {
                            Log.w(TAG, "updateViewLayout failed", t);
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    return true;
                default:
                    return false;
            }
        }
    };

    // ---------------- 状态刷新 ----------------

    @Override
    public void onMediaStateChanged(final MediaBridge.MediaState state) {
        if (panel == null || state == null) {
            return;
        }
        panel.post(new Runnable() {
            @Override
            public void run() {
                render(state);
            }
        });
    }

    private void render(MediaBridge.MediaState state) {
        if (panel == null) {
            return;
        }
        if (state.hasTrack) {
            titleView.setText(state.title);
            artistView.setText(state.artist.isEmpty() ? state.album : state.artist);
        } else {
            titleView.setText(getString(R.string.hint_no_player));
            artistView.setText(state.hint);
        }

        playButton.setImageResource(state.playing ? R.drawable.ic_pause : R.drawable.ic_play);

        if (state.art != null) {
            int hash = state.art.hashCode();
            if (hash != lastArtHash) {
                lastArtHash = hash;
                coverView.setPadding(0, 0, 0, 0);
                coverView.setImageBitmap(state.art);
            }
        } else if (lastArtHash != 0) {
            lastArtHash = 0;
            coverView.setPadding(dp(10), dp(10), dp(10), dp(10));
            coverView.setImageResource(R.drawable.ic_cover_placeholder);
        }

        updateNotification(state);
    }

    // ---------------- 前台通知 ----------------

    private void createChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.overlay_notification_channel),
                NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        channel.setSound(null, null);
        nm.createNotificationChannel(channel);
    }

    private Notification buildNotification(MediaBridge.MediaState state) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent contentIntent = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent hideIntent = new Intent(this, MediaOverlayService.class);
        hideIntent.setAction(ACTION_STOP);
        PendingIntent hidePending = PendingIntent.getService(
                this, 1, hideIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String text = state != null && state.hasTrack
                ? (state.title + (state.artist.isEmpty() ? "" : " - " + state.artist))
                : getString(R.string.overlay_notification_text);

        Notification.Builder builder = new Notification.Builder(this, CHANNEL_ID);
        return builder
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.overlay_notification_title))
                .setContentText(text)
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_close),
                        getString(R.string.overlay_action_hide),
                        hidePending).build())
                .build();
    }

    private void updateNotification(MediaBridge.MediaState state) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIF_ID, buildNotification(state));
            }
        } catch (Throwable t) {
            Log.w(TAG, "update notification failed", t);
        }
    }

    // ---------------- 工具 ----------------

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String message) {
        try {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
    }
}
