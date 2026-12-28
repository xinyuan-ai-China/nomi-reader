package com.nomi.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * v0.9.3：轻量崩溃记录器（纯本地，不上传）。
 * 未捕获异常 / 被 try-catch 吞掉的关键错误会写到应用私有目录，下次打开 App 时弹窗展示完整堆栈，
 * 用户可一键复制后发给开发者定位问题。
 */
public final class CrashLog {

    private static final String LAST_CRASH = "last_crash.txt";
    private static final String LAST_SOFT = "last_soft_error.txt";
    private static final int MAX_SAVED = 16 * 1024;

    private static boolean installed = false;
    private static String softDup = "";

    private CrashLog() {
    }

    /** Install the process-wide uncaught exception handler (idempotent). */
    public static synchronized void install(Context c) {
        if (installed || c == null) {
            return;
        }
        installed = true;
        final Context app = c.getApplicationContext();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    save(app, LAST_CRASH, describe(t, e));
                } catch (Throwable ignored) {
                }
                try {
                    if (prev != null) {
                        prev.uncaughtException(t, e);
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /** Record a non-fatal error that was swallowed by try/catch so it still shows up in the report. */
    public static synchronized void note(Context c, String where, Throwable e) {
        if (c == null || e == null) {
            return;
        }
        String key = where + "|" + e.getClass().getName() + "|" + e.getMessage();
        if (key.equals(softDup)) {
            return;
        }
        softDup = key;
        try {
            save(c.getApplicationContext(), LAST_SOFT,
                    "where: " + where + "\n" + describe(Thread.currentThread(), e));
        } catch (Throwable ignored) {
        }
    }

    private static String describe(Thread t, Throwable e) {
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        try {
            pw.println("time: " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()));
        } catch (Throwable ignored) {
        }
        try {
            pw.println("version: " + BuildInfo.VERSION + " (" + BuildInfo.VERSION_CODE + ")");
        } catch (Throwable ignored) {
        }
        try {
            pw.println("device: " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL
                    + " / Android " + android.os.Build.VERSION.RELEASE
                    + " (API " + android.os.Build.VERSION.SDK_INT + ")");
        } catch (Throwable ignored) {
        }
        pw.println("thread: " + (t == null ? "?" : t.getName()));
        if (e != null) {
            pw.println("exception: " + e.getClass().getName()
                    + (e.getMessage() == null ? "" : ": " + e.getMessage()));
            pw.println();
            try {
                e.printStackTrace(pw);
            } catch (Throwable ignored) {
            }
        }
        pw.flush();
        return sw.toString();
    }

    private static synchronized void save(Context c, String name, String text) {
        if (c == null || text == null) {
            return;
        }
        String out = text;
        if (out.length() > MAX_SAVED) {
            out = out.substring(0, MAX_SAVED) + "\n…(truncated)";
        }
        FileOutputStream fo = null;
        try {
            fo = new FileOutputStream(new File(c.getFilesDir(), name), false);
            fo.write(out.getBytes("UTF-8"));
            fo.flush();
        } catch (Throwable ignored) {
        } finally {
            if (fo != null) {
                try {
                    fo.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static synchronized String read(Context c, String name) {
        if (c == null || name == null) {
            return "";
        }
        FileInputStream in = null;
        try {
            File f = new File(c.getFilesDir(), name);
            if (!f.isFile() || f.length() <= 0) {
                return "";
            }
            in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static synchronized void clear(Context c, String name) {
        if (c == null || name == null) {
            return;
        }
        try {
            //noinspection ResultOfMethodCallIgnored
            new File(c.getFilesDir(), name).delete();
        } catch (Throwable ignored) {
        }
    }

    /**
     * If a crash or swallowed error was recorded during the last run, show it once with a copy button.
     * Safe to call from {@code Activity.onResume}; does nothing when there is no pending report.
     */
    public static void showPendingDialog(final Activity a) {
        if (a == null || a.isFinishing()) {
            return;
        }
        final String crash = read(a, LAST_CRASH);
        final String soft = read(a, LAST_SOFT);
        if (crash.length() == 0 && soft.length() == 0) {
            return;
        }
        clear(a, LAST_CRASH);
        clear(a, LAST_SOFT);
        StringBuilder sb = new StringBuilder();
        if (crash.length() > 0) {
            sb.append("【致命错误】\n").append(crash);
        }
        if (soft.length() > 0) {
            if (sb.length() > 0) {
                sb.append("\n\n");
            }
            sb.append("【被捕获的错误】\n").append(soft);
        }
        final String full = sb.toString();
        String shown = full.length() > 5000
                ? full.substring(0, 5000) + "\n…（仅显示前 5000 字，点「复制错误信息」会复制完整内容）"
                : full;
        try {
            new AlertDialog.Builder(a)
                    .setTitle("上次运行发生错误")
                    .setMessage(shown)
                    .setPositiveButton("复制错误信息", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            try {
                                ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                                if (cm != null) {
                                    cm.setPrimaryClip(ClipData.newPlainText("nomi-error", full));
                                    Ui.toast(a, "已复制，请把内容发给开发者");
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    })
                    .setNegativeButton("关闭", null)
                    .show();
        } catch (Throwable ignored) {
        }
    }
}
