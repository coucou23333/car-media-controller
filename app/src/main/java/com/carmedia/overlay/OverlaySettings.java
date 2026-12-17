package com.carmedia.overlay;

import android.content.Context;
import android.content.SharedPreferences;

/** 悬浮面板外观设置：大小、背景透明度、固定位置、水平/垂直微调 */
public class OverlaySettings {

    public static final String PREFS = "overlay_settings";

    public static final int SCALE_MIN = 80;
    public static final int SCALE_MAX = 140;
    public static final int OPACITY_MIN = 30;
    public static final int OPACITY_MAX = 100;
    public static final int OFFSET_LIMIT = 120;

    public int scalePercent = 100;
    public int opacityPercent = 85;
    /** 0..8：左上、上中、右上、左中、居中、右中、左下、下中、右下 */
    public int anchor = 6;
    public int offsetX = 0;
    public int offsetY = 0;
    /** 固定位置：true 用锚点+微调，false 可手指拖动 */
    public boolean fixed = true;

    public static OverlaySettings read(Context context) {
        SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        OverlaySettings s = new OverlaySettings();
        s.scalePercent = clamp(sp.getInt("scale", s.scalePercent), SCALE_MIN, SCALE_MAX);
        s.opacityPercent = clamp(sp.getInt("opacity", s.opacityPercent), OPACITY_MIN, OPACITY_MAX);
        s.anchor = clamp(sp.getInt("anchor", s.anchor), 0, 8);
        s.offsetX = clamp(sp.getInt("offset_x", s.offsetX), -OFFSET_LIMIT, OFFSET_LIMIT);
        s.offsetY = clamp(sp.getInt("offset_y", s.offsetY), -OFFSET_LIMIT, OFFSET_LIMIT);
        s.fixed = sp.getBoolean("fixed", s.fixed);
        return s;
    }

    public void save(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("scale", scalePercent)
                .putInt("opacity", opacityPercent)
                .putInt("anchor", anchor)
                .putInt("offset_x", offsetX)
                .putInt("offset_y", offsetY)
                .putBoolean("fixed", fixed)
                .apply();
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
