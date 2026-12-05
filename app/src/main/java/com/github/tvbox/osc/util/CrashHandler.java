package com.github.tvbox.osc.util;

import android.os.Build;
import android.os.Environment;

import com.github.tvbox.osc.BuildConfig;
import com.github.tvbox.osc.base.App;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;

/**
 * 崩溃日志落地。崩溃时把堆栈写到可访问的目录，最多保留 10 份。
 * 手机浏览器访问 http://电视IP:端口/log 可以直接看最近一次崩溃原因。
 */
public class CrashHandler implements Thread.UncaughtExceptionHandler {

    private static final int MAX_FILES = 10;
    private static final String PREFIX = "crash_";

    private final Thread.UncaughtExceptionHandler defaultHandler;

    private CrashHandler(Thread.UncaughtExceptionHandler defaultHandler) {
        this.defaultHandler = defaultHandler;
    }

    public static void install() {
        Thread.UncaughtExceptionHandler current = Thread.getDefaultUncaughtExceptionHandler();
        if (current instanceof CrashHandler) return;
        Thread.setDefaultUncaughtExceptionHandler(new CrashHandler(current));
    }

    /** 日志目录：优先外部存储的 TVBox/crash，写不了就退回应用专属目录 */
    public static File logDir() {
        try {
            File external = new File(Environment.getExternalStorageDirectory(), "TVBox/crash");
            if (!external.exists()) external.mkdirs();
            if (external.isDirectory() && external.canWrite()) return external;
        } catch (Throwable ignored) {
        }
        try {
            File fallback = App.getInstance().getExternalFilesDir("crash");
            if (fallback != null) {
                if (!fallback.exists()) fallback.mkdirs();
                if (fallback.canWrite()) return fallback;
            }
        } catch (Throwable ignored) {
        }
        File internal = new File(App.getInstance().getFilesDir(), "crash");
        if (!internal.exists()) internal.mkdirs();
        return internal;
    }

    /** 最近一次崩溃日志文件，没有则返回 null */
    public static File latestLog() {
        try {
            File[] files = logDir().listFiles();
            if (files == null || files.length == 0) return null;
            Arrays.sort(files, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Long.compare(b.lastModified(), a.lastModified());
                }
            });
            return files[0];
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Override
    public void uncaughtException(Thread thread, Throwable ex) {
        try {
            writeLog(thread, ex);
        } catch (Throwable ignored) {
        }
        if (defaultHandler != null) {
            defaultHandler.uncaughtException(thread, ex);
        } else {
            android.os.Process.killProcess(android.os.Process.myPid());
            System.exit(1);
        }
    }

    private void writeLog(Thread thread, Throwable ex) {
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        ex.printStackTrace(pw);
        pw.flush();

        StringBuilder sb = new StringBuilder();
        sb.append("时间: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date())).append('\n');
        sb.append("版本: ").append(BuildConfig.VERSION_NAME).append(" (code ").append(BuildConfig.VERSION_CODE).append(")\n");
        sb.append("机型: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        sb.append("系统: Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("线程: ").append(thread != null ? thread.getName() : "unknown").append('\n');
        sb.append("---------- 堆栈 ----------\n");
        sb.append(sw.toString());

        String name = PREFIX + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA).format(new Date()) + ".txt";
        File file = new File(logDir(), name);
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(file);
            fos.write(sb.toString().getBytes("UTF-8"));
            fos.flush();
        } catch (Throwable ignored) {
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (Throwable ignored) {
                }
            }
        }
        trimOldFiles();
    }

    private void trimOldFiles() {
        try {
            File[] files = logDir().listFiles();
            if (files == null || files.length <= MAX_FILES) return;
            Arrays.sort(files, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Long.compare(a.lastModified(), b.lastModified());
                }
            });
            for (int i = 0; i < files.length - MAX_FILES; i++) {
                files[i].delete();
            }
        } catch (Throwable ignored) {
        }
    }
}
