package com.github.tvbox.osc.util;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import com.orhanobut.hawk.Hawk;

/**
 * 按主页键退到后台后，若长时间无人使用则彻底退出进程。
 * 只统计本应用所有页面的前后台切换：只要还有一个页面在前台（包括播放页），就不会计时退出。
 */
public class AutoExitManager implements Application.ActivityLifecycleCallbacks {

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static final Runnable EXIT_TASK = new Runnable() {
        @Override
        public void run() {
            try {
                Process.killProcess(Process.myPid());
            } catch (Throwable ignored) {
            }
        }
    };

    private static int startedCount = 0;

    public static void install(Application application) {
        application.registerActivityLifecycleCallbacks(new AutoExitManager());
    }

    /** 当前设置的空闲时长（分钟），0 表示不自动退出 */
    public static int getMinutes() {
        return Hawk.get(HawkConfig.AUTO_EXIT_MINUTES, 30);
    }

    public static String getMinutesName(int minutes) {
        if (minutes <= 0) return "关闭";
        return minutes + "分钟";
    }

    @Override
    public void onActivityStarted(Activity activity) {
        startedCount++;
        HANDLER.removeCallbacks(EXIT_TASK);
    }

    @Override
    public void onActivityStopped(Activity activity) {
        startedCount--;
        if (startedCount <= 0) {
            startedCount = 0;
            schedule();
        }
    }

    private void schedule() {
        HANDLER.removeCallbacks(EXIT_TASK);
        int minutes = getMinutes();
        if (minutes <= 0) return;
        HANDLER.postDelayed(EXIT_TASK, minutes * 60L * 1000L);
    }

    @Override
    public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
    }

    @Override
    public void onActivityResumed(Activity activity) {
    }

    @Override
    public void onActivityPaused(Activity activity) {
    }

    @Override
    public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
    }

    @Override
    public void onActivityDestroyed(Activity activity) {
    }
}
