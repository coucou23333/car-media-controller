package com.carmedia.overlay;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 主界面：权限检查 / 引导入口 + 当前播放状态预览。
 * onResume 里检查悬浮窗与通知使用权，两项都具备就自动绑定并拉起悬浮控制器。
 */
public class MainActivity extends Activity implements MediaBridge.Listener {

    private static final int REQ_OVERLAY = 1101;
    private static final int REQ_POST_NOTIFICATIONS = 1102;
    private static final String PREFS = "app_state";
    private static final String KEY_GUIDED_NOTIFICATION = "guided_notification";

    private TextView statusNotification;
    private TextView statusOverlay;
    private TextView previewTrack;
    private TextView previewHint;
    private Button btnStart;

    private MediaBridge bridge;
    private boolean suppressAutoStart;

    private OverlaySettings overlaySettings;
    private SeekBar seekScale;
    private SeekBar seekOpacity;
    private SeekBar seekOffsetX;
    private SeekBar seekOffsetY;
    private TextView valueScale;
    private TextView valueOpacity;
    private TextView valueOffsetX;
    private TextView valueOffsetY;
    private Switch fixedSwitch;
    private final int[] anchorIds = {
            R.id.anchor_0, R.id.anchor_1, R.id.anchor_2,
            R.id.anchor_3, R.id.anchor_4, R.id.anchor_5,
            R.id.anchor_6, R.id.anchor_7, R.id.anchor_8
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        bridge = MediaBridge.get(this);

        statusNotification = findViewById(R.id.status_notification);
        statusOverlay = findViewById(R.id.status_overlay);
        previewTrack = findViewById(R.id.preview_track);
        previewHint = findViewById(R.id.preview_hint);
        btnStart = findViewById(R.id.btn_start);

        findViewById(R.id.btn_notification).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                guideNotificationAccess();
            }
        });
        findViewById(R.id.btn_overlay).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                guideOverlayPermission();
            }
        });
        btnStart.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startController();
            }
        });
        findViewById(R.id.btn_stop).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                suppressAutoStart = true;
                MediaOverlayService.stop(MainActivity.this);
                toast(getString(R.string.toast_stopped));
                updatePermissionUi();
            }
        });

        initAppearanceControls();
        requestPostNotificationPermission();
    }

    @Override
    protected void onResume() {
        super.onResume();
        bridge.addListener(this);
        bridge.acquire();
        // 从权限设置页返回后，重新检查并绑定
        bridge.onPermissionMaybeChanged();
        updatePermissionUi();
        onMediaStateChanged(bridge.getState());

        if (checkOverlayPermission() && hasNotificationAccess()
                && !suppressAutoStart && !MediaOverlayService.running) {
            MediaOverlayService.start(this);
        }

        // 首次进入且没有通知使用权时，直接引导一次（只跳一次，避免死循环）
        if (!hasNotificationAccess() && !isNotificationGuided()) {
            markNotificationGuided();
            guideNotificationAccess();
        }
    }

    @Override
    protected void onPause() {
        bridge.removeListener(this);
        bridge.release();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (isFinishing()) {
            suppressAutoStart = false;
        }
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_OVERLAY) {
            updatePermissionUi();
            if (!checkOverlayPermission()) {
                toast(getString(R.string.toast_overlay_first));
            }
        }
    }

    // ---------------- 权限 ----------------

    /** 悬浮窗权限是否已授予 */
    public boolean checkOverlayPermission() {
        return Settings.canDrawOverlays(this);
    }

    /** 跳转系统「显示在其他应用上层」页面 */
    public void guideOverlayPermission() {
        try {
            Intent intent = new Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivityForResult(intent, REQ_OVERLAY);
        } catch (ActivityNotFoundException e) {
            try {
                startActivityForResult(
                        new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION), REQ_OVERLAY);
            } catch (Throwable t) {
                toast("请手动到「设置 > 应用 > 特殊权限 > 显示在其他应用上层」中开启");
            }
        } catch (Throwable t) {
            toast("无法打开悬浮窗权限页面：" + t.getClass().getSimpleName());
        }
    }

    /** 通知使用权是否已授予 */
    public boolean hasNotificationAccess() {
        return bridge.hasNotificationAccess();
    }

    /** 跳转系统「通知使用权」页面 */
    public void guideNotificationAccess() {
        try {
            startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"));
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
                toast("请到「设置 > 应用 > 特殊权限 > 通知使用权」中勾选本应用");
            } catch (Throwable ignored) {
                toast("无法打开通知使用权设置，请手动前往系统设置");
            }
        }
    }

    private void requestPostNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return;
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQ_POST_NOTIFICATIONS);
        }
    }

    private boolean isNotificationGuided() {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_GUIDED_NOTIFICATION, false);
    }

    private void markNotificationGuided() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean(KEY_GUIDED_NOTIFICATION, true).apply();
    }

    // ---------------- 悬浮面板外观设置 ----------------

    private void initAppearanceControls() {
        overlaySettings = OverlaySettings.read(this);

        seekScale = findViewById(R.id.seek_scale);
        seekOpacity = findViewById(R.id.seek_opacity);
        seekOffsetX = findViewById(R.id.seek_offset_x);
        seekOffsetY = findViewById(R.id.seek_offset_y);
        valueScale = findViewById(R.id.value_scale);
        valueOpacity = findViewById(R.id.value_opacity);
        valueOffsetX = findViewById(R.id.value_offset_x);
        valueOffsetY = findViewById(R.id.value_offset_y);
        fixedSwitch = findViewById(R.id.switch_fixed);

        seekScale.setMax(OverlaySettings.SCALE_MAX - OverlaySettings.SCALE_MIN);
        seekOpacity.setMax(OverlaySettings.OPACITY_MAX - OverlaySettings.OPACITY_MIN);
        seekOffsetX.setMax(OverlaySettings.OFFSET_LIMIT * 2);
        seekOffsetY.setMax(OverlaySettings.OFFSET_LIMIT * 2);

        SeekBar.OnSeekBarChangeListener listener = new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    applyAppearanceFromUi();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                applyAppearanceFromUi();
            }
        };
        fixedSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                overlaySettings.fixed = isChecked;
                overlaySettings.save(MainActivity.this);
            }
        });

        seekScale.setOnSeekBarChangeListener(listener);
        seekOpacity.setOnSeekBarChangeListener(listener);
        seekOffsetX.setOnSeekBarChangeListener(listener);
        seekOffsetY.setOnSeekBarChangeListener(listener);

        for (int i = 0; i < anchorIds.length; i++) {
            final int anchor = i;
            findViewById(anchorIds[i]).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    overlaySettings.anchor = anchor;
                    overlaySettings.save(MainActivity.this);
                    syncAppearanceUi();
                }
            });
        }

        findViewById(R.id.btn_reset_appearance).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                overlaySettings = new OverlaySettings();
                overlaySettings.save(MainActivity.this);
                syncAppearanceUi();
            }
        });

        syncAppearanceUi();
    }

    private void applyAppearanceFromUi() {
        overlaySettings.scalePercent = seekScale.getProgress() + OverlaySettings.SCALE_MIN;
        overlaySettings.opacityPercent = seekOpacity.getProgress() + OverlaySettings.OPACITY_MIN;
        overlaySettings.offsetX = seekOffsetX.getProgress() - OverlaySettings.OFFSET_LIMIT;
        overlaySettings.offsetY = seekOffsetY.getProgress() - OverlaySettings.OFFSET_LIMIT;
        overlaySettings.save(this);
        updateAppearanceLabels();
    }

    private void syncAppearanceUi() {
        fixedSwitch.setChecked(overlaySettings.fixed);
        seekScale.setProgress(overlaySettings.scalePercent - OverlaySettings.SCALE_MIN);
        seekOpacity.setProgress(overlaySettings.opacityPercent - OverlaySettings.OPACITY_MIN);
        seekOffsetX.setProgress(overlaySettings.offsetX + OverlaySettings.OFFSET_LIMIT);
        seekOffsetY.setProgress(overlaySettings.offsetY + OverlaySettings.OFFSET_LIMIT);
        updateAppearanceLabels();

        for (int i = 0; i < anchorIds.length; i++) {
            Button button = findViewById(anchorIds[i]);
            boolean selected = i == overlaySettings.anchor;
            button.setBackgroundResource(
                    selected ? R.drawable.bg_anchor_selected : R.drawable.bg_anchor);
            button.setTextColor(selected ? Color.WHITE : 0xB3FFFFFF);
        }
    }

    private void updateAppearanceLabels() {
        valueScale.setText(overlaySettings.scalePercent + "%");
        valueOpacity.setText(overlaySettings.opacityPercent + "%");
        valueOffsetX.setText(formatOffset(overlaySettings.offsetX));
        valueOffsetY.setText(formatOffset(overlaySettings.offsetY));
    }

    private String formatOffset(int value) {
        return (value > 0 ? "+" : "") + value + " dp";
    }

    // ---------------- 控制 ----------------

    private void startController() {
        if (!checkOverlayPermission()) {
            toast(getString(R.string.toast_overlay_first));
            guideOverlayPermission();
            return;
        }
        if (!hasNotificationAccess()) {
            toast("建议先开启通知使用权，否则可能读不到播放器信息");
            guideNotificationAccess();
        }
        MediaOverlayService.start(this);
        toast(getString(R.string.toast_started));
        updatePermissionUi();
    }

    private void updatePermissionUi() {
        boolean notificationReady = bridge.hasNotificationAccess();
        boolean overlayReady = checkOverlayPermission();
        applyStatus(statusNotification, notificationReady);
        applyStatus(statusOverlay, overlayReady);

        if (!notificationReady) {
            previewHint.setText("请先开启通知使用权，本应用依赖它读取播放器会话");
        } else if (!overlayReady) {
            previewHint.setText(getString(R.string.hint_need_overlay));
        } else if (!MediaOverlayService.running) {
            previewHint.setText(getString(R.string.hint_stopped));
        } else {
            previewHint.setText("");
        }
    }

    private void applyStatus(TextView view, boolean ready) {
        view.setText(ready ? R.string.status_on : R.string.status_off);
        view.setBackgroundResource(ready ? R.drawable.bg_status_ok : R.drawable.bg_status_bad);
        view.setTextColor(getColor(ready ? R.color.ok : R.color.bad));
    }

    @Override
    public void onMediaStateChanged(MediaBridge.MediaState state) {
        if (state == null) {
            return;
        }
        if (state.hasTrack) {
            String track = state.title;
            if (!state.artist.isEmpty()) {
                track = track + " · " + state.artist;
            }
            previewTrack.setText(track);
            if (previewHint.getText().length() == 0) {
                previewHint.setText(state.playing ? "正在播放" : "已暂停");
            }
        } else {
            previewTrack.setText(R.string.preview_none);
            if (state.hint != null && !state.hint.isEmpty()) {
                previewHint.setText(state.hint);
            }
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
