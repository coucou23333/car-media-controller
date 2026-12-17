package com.carmedia.overlay;

import android.app.Notification;
import android.graphics.Bitmap;
import android.media.session.MediaSession;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

/**
 * 通知使用权监听：
 * 1) 权限连上/断开都会通知 MediaBridge 重新绑定 MediaSession；
 * 2) 兜底解析 MediaStyle 通知里的歌名 / 歌手 / 封面 / MediaSession token。
 */
public class MediaNotificationListener extends NotificationListenerService {

    private static final String TAG = "MediaNotifyListener";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable scanTask = new Runnable() {
        @Override
        public void run() {
            scan();
        }
    };

    @Override
    public void onListenerConnected() {
        Log.i(TAG, "listener connected");
        MediaBridge.get(this).onPermissionMaybeChanged();
        scheduleScan();
    }

    @Override
    public void onListenerDisconnected() {
        Log.i(TAG, "listener disconnected");
        MediaBridge.get(this).onPermissionMaybeChanged();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (isMediaLike(sbn)) {
            scheduleScan();
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (isMediaLike(sbn)) {
            scheduleScan();
        }
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(scanTask);
        super.onDestroy();
    }

    /** 通知更新可能非常频繁，合并成 120ms 一次扫描 */
    private void scheduleScan() {
        handler.removeCallbacks(scanTask);
        handler.postDelayed(scanTask, 120L);
    }

    private void scan() {
        StatusBarNotification[] notifications;
        try {
            notifications = getActiveNotifications();
        } catch (Throwable t) {
            Log.w(TAG, "getActiveNotifications failed", t);
            return;
        }
        if (notifications == null || notifications.length == 0) {
            MediaBridge.get(this).applyNotificationSnapshot(null, "", "", null);
            return;
        }

        StatusBarNotification best = null;
        for (StatusBarNotification sbn : notifications) {
            if (!isMediaLike(sbn)) {
                continue;
            }
            if (best == null || sbn.getPostTime() > best.getPostTime()) {
                best = sbn;
            }
        }
        if (best == null) {
            MediaBridge.get(this).applyNotificationSnapshot(null, "", "", null);
            return;
        }

        Bundle extras = best.getNotification().extras;
        if (extras == null) {
            return;
        }
        String title = str(extras.getCharSequence(Notification.EXTRA_TITLE));
        if (title.isEmpty()) {
            title = str(extras.getCharSequence(Notification.EXTRA_TITLE_BIG));
        }
        String text = str(extras.getCharSequence(Notification.EXTRA_TEXT));
        if (text.isEmpty()) {
            text = str(extras.getCharSequence(Notification.EXTRA_SUB_TEXT));
        }

        Bitmap art = null;
        Object big = extras.getParcelable(Notification.EXTRA_LARGE_ICON_BIG);
        if (big instanceof Bitmap) {
            art = (Bitmap) big;
        }
        if (art == null) {
            Object large = extras.getParcelable(Notification.EXTRA_LARGE_ICON);
            if (large instanceof Bitmap) {
                art = (Bitmap) large;
            }
        }

        MediaSession.Token token = null;
        Object rawToken = extras.getParcelable(Notification.EXTRA_MEDIA_SESSION);
        if (rawToken instanceof MediaSession.Token) {
            token = (MediaSession.Token) rawToken;
        }

        MediaBridge.get(this).applyNotificationSnapshot(token, title, text, art);
    }

    private boolean isMediaLike(StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null) {
            return false;
        }
        Notification n = sbn.getNotification();
        if (Notification.CATEGORY_TRANSPORT.equals(n.category)) {
            return true;
        }
        Bundle extras = n.extras;
        if (extras == null) {
            return false;
        }
        if (extras.getParcelable(Notification.EXTRA_MEDIA_SESSION) != null) {
            return true;
        }
        // MediaStyle 通知的典型特征：标题 + 副标题 + 大图标
        String title = str(extras.getCharSequence(Notification.EXTRA_TITLE));
        String text = str(extras.getCharSequence(Notification.EXTRA_TEXT));
        boolean hasIcon = extras.getParcelable(Notification.EXTRA_LARGE_ICON_BIG) != null
                || extras.getParcelable(Notification.EXTRA_LARGE_ICON) != null;
        return !title.isEmpty() && !text.isEmpty() && hasIcon;
    }

    private static String str(CharSequence cs) {
        return cs == null ? "" : cs.toString().trim();
    }
}
