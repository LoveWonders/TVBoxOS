package com.github.tvbox.osc.util;

import android.graphics.Color;

import com.github.tvbox.osc.base.App;
import com.orhanobut.hawk.Hawk;

public class DanmuHelper {
    private static final String[] PALETTE = new String[]{
            "#ffffff", "#70f3ff", "#44cef6", "#3eede7", "#00e079", "#2edfa3",
            "#bce672", "#fff143", "#ffa631", "#ff7500", "#ff4e20", "#ff2d51",
            "#ef7a82", "#ff0097", "#b0a4e3", "#4b5cc4"
    };

    public static boolean isOpen() {
        return Hawk.get(HawkConfig.DANMU_OPEN, true);
    }

    public static void setOpen(boolean open) {
        Hawk.put(HawkConfig.DANMU_OPEN, open);
    }

    public static int getMaxLine() {
        return Hawk.get(HawkConfig.DANMU_MAX_LINE, 3);
    }

    public static void setMaxLine(int line) {
        Hawk.put(HawkConfig.DANMU_MAX_LINE, clamp(line, 1, 15));
    }

    public static float getSpeed() {
        return Hawk.get(HawkConfig.DANMU_SPEED, 1.5f);
    }

    public static void setSpeed(float speed) {
        Hawk.put(HawkConfig.DANMU_SPEED, speed);
    }

    public static float getAlpha() {
        return Hawk.get(HawkConfig.DANMU_ALPHA, 0.9f);
    }

    public static void setAlpha(float alpha) {
        Hawk.put(HawkConfig.DANMU_ALPHA, Math.max(0.1f, Math.min(alpha, 1.0f)));
    }

    /**
     * 大屏默认给更大的缩放，避免 4K/大尺寸电视上弹幕小到看不清。
     * 用户手动调整过则以用户设置为准。
     */
    public static float getDefaultSizeScale() {
        try {
            int width = App.getInstance().getResources().getDisplayMetrics().widthPixels;
            if (width >= 2560) return 1.6f;
            if (width >= 1920) return 1.2f;
        } catch (Throwable ignored) {
        }
        return 0.8f;
    }

    public static float getSizeScale() {
        return Hawk.get(HawkConfig.DANMU_SIZE_SCALE, getDefaultSizeScale());
    }

    public static void setSizeScale(float scale) {
        Hawk.put(HawkConfig.DANMU_SIZE_SCALE, Math.max(0.6f, Math.min(scale, 4.0f)));
    }

    public static boolean useRandomColor() {
        return Hawk.get(HawkConfig.DANMU_RANDOM_COLOR, false);
    }

    public static void setRandomColor(boolean randomColor) {
        Hawk.put(HawkConfig.DANMU_RANDOM_COLOR, randomColor);
    }

    public static int randomColor() {
        int index = (int) (Math.random() * PALETTE.length);
        return Color.parseColor(PALETTE[index]);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(value, max));
    }
}
