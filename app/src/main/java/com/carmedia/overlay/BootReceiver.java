package com.carmedia.overlay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.util.Log;

/**
 * 开机自启：车机点火开机后拉起主界面，并在权限齐备时直接恢复悬浮控制面板。
 */
public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "BootReceiver";
    private static final String ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON";
    private static final String ACTION_HTC_QUICKBOOT_POWERON = "com.htc.intent.action.QUICKBOOT_POWERON";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        boolean boot = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || ACTION_QUICKBOOT_POWERON.equals(action)
                || ACTION_HTC_QUICKBOOT_POWERON.equals(action);
        if (!boot) {
            return;
        }
        Log.i(TAG, "boot completed: " + action);

        // 1) 拉起主界面（已授予悬浮窗权限时，系统允许从开机广播启动 Activity）
        try {
            Intent launch = new Intent(context, MainActivity.class);
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(launch);
        } catch (Throwable t) {
            Log.w(TAG, "start MainActivity failed", t);
        }

        // 2) 两项权限都具备时，直接把悬浮控制面板恢复出来
        try {
            boolean overlayReady = Settings.canDrawOverlays(context);
            boolean notificationReady = MediaBridge.get(context).hasNotificationAccess();
            if (overlayReady && notificationReady) {
                MediaOverlayService.start(context);
            }
        } catch (Throwable t) {
            Log.w(TAG, "restore overlay failed", t);
        }
    }
}
