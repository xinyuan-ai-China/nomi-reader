package com.nomi.app;

import android.content.Context;

import java.io.File;
import java.io.FileFilter;

/**
 * v1.2 缓存管理：AI 实时改编缓存（cache/ai）、云端 TTS 语音缓存（cacheDir/tts）等。
 * 整理后的朗读文本只保存在缓存中（不写回原书、不进入同步），可按保留天数定期清理。
 */
public final class CacheManager {

    private CacheManager() {
    }

    public static File aiDir(Context c, String bookId) {
        File d = new File(Library.cacheDir(c, bookId), "ai");
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    public static File ttsCacheDir(Context c) {
        return new File(c.getApplicationContext().getCacheDir(), "tts");
    }

    public static long dirBytes(File f) {
        if (f == null || !f.exists()) {
            return 0L;
        }
        if (f.isFile()) {
            return f.length();
        }
        long sum = 0L;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                sum += dirBytes(k);
            }
        }
        return sum;
    }

    /** Total cache footprint (AI text cache for all books + cloud TTS audio cache). */
    public static long totalBytes(Context c) {
        if (c == null) {
            return 0L;
        }
        long sum = dirBytes(ttsCacheDir(c));
        try {
            File books = Library.booksDir(c);
            File[] list = books == null ? null : books.listFiles();
            if (list != null) {
                for (File b : list) {
                    if (b != null && b.isDirectory()) {
                        sum += dirBytes(new File(b, "cache"));
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return sum;
    }

    public static long aiBytes(Context c) {
        if (c == null) {
            return 0L;
        }
        long sum = 0L;
        try {
            File[] list = Library.booksDir(c).listFiles();
            if (list != null) {
                for (File b : list) {
                    if (b != null && b.isDirectory()) {
                        sum += dirBytes(new File(b, "cache/ai"));
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return sum;
    }

    public static long ttsBytes(Context c) {
        return dirBytes(ttsCacheDir(c));
    }

    public static String sizeLabel(long bytes) {
        if (bytes < 1024L) {
            return bytes + " B";
        }
        if (bytes < 1024L * 1024L) {
            return String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0);
        }
        return String.format(java.util.Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    /** Delete every cached AI manuscript / TTS audio file; returns freed bytes. */
    public static long clearAll(Context c) {
        long before = totalBytes(c);
        deleteChildren(ttsCacheDir(c));
        try {
            File[] list = Library.booksDir(c).listFiles();
            if (list != null) {
                for (File b : list) {
                    if (b != null && b.isDirectory()) {
                        deleteChildren(new File(b, "cache/ai"));
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        Prefs.setCacheLastClean(c, System.currentTimeMillis());
        return Math.max(0L, before - totalBytes(c));
    }

    /** Delete cached files last modified more than {@code days} days ago; returns freed bytes. */
    public static long cleanOlderThan(Context c, int days) {
        if (days <= 0) {
            return 0L;
        }
        long before = totalBytes(c);
        long cutoff = System.currentTimeMillis() - days * 24L * 3600L * 1000L;
        cleanDir(ttsCacheDir(c), cutoff);
        try {
            File[] list = Library.booksDir(c).listFiles();
            if (list != null) {
                for (File b : list) {
                    if (b != null && b.isDirectory()) {
                        cleanDir(new File(b, "cache/ai"), cutoff);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        Prefs.setCacheLastClean(c, System.currentTimeMillis());
        return Math.max(0L, before - totalBytes(c));
    }

    /** Enforce the per-book soft size cap by deleting the oldest cache files. */
    public static void enforceCap(Context c, String bookId, int maxMb) {
        if (maxMb <= 0) {
            return;
        }
        long cap = maxMb * 1024L * 1024L;
        File dir = aiDir(c, bookId);
        if (dirBytes(dir) <= cap) {
            return;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        java.util.Arrays.sort(files, new java.util.Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(a.lastModified(), b.lastModified());
            }
        });
        long size = dirBytes(dir);
        for (File f : files) {
            if (size <= cap) {
                break;
            }
            if (f == null) {
                continue;
            }
            long len = f.isFile() ? f.length() : dirBytes(f);
            if (f.isDirectory()) {
                deleteRecursive(f);
            } else {
                f.delete();
            }
            size -= len;
        }
    }

    /** Called on playback start / app resume: run scheduled cleanup at most once per 6 hours. */
    public static void maybeAutoClean(Context c) {
        if (c == null) {
            return;
        }
        try {
            int days = Prefs.cacheAutoCleanDays(c);
            if (days <= 0) {
                return;
            }
            long last = Prefs.cacheLastClean(c);
            if (System.currentTimeMillis() - last < 6L * 3600L * 1000L) {
                return;
            }
            cleanOlderThan(c, days);
        } catch (Throwable ignored) {
        }
    }

    public static String summary(Context c) {
        return "AI 改编缓存 " + sizeLabel(aiBytes(c)) + " · 云端语音缓存 " + sizeLabel(ttsBytes(c))
                + " · 合计 " + sizeLabel(totalBytes(c));
    }

    private static void deleteChildren(File dir) {
        if (dir == null || !dir.exists()) {
            return;
        }
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File k : kids) {
                deleteRecursive(k);
            }
        }
    }

    private static void cleanDir(File dir, long cutoff) {
        if (dir == null || !dir.exists()) {
            return;
        }
        File[] kids = dir.listFiles();
        if (kids == null) {
            return;
        }
        for (File k : kids) {
            if (k == null) {
                continue;
            }
            if (k.isDirectory()) {
                cleanDir(k, cutoff);
            } else if (k.lastModified() < cutoff) {
                k.delete();
            }
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    deleteRecursive(k);
                }
            }
        }
        f.delete();
    }
}
