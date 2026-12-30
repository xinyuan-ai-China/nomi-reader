package com.nomi.app;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Local bookshelf: books live in filesDir/books/<id>/source.(epub|txt); metadata in filesDir/books.json. */
public final class Library {

    public static class Book {
        public String id = "";
        public String title = "";
        public String author = "";
        public String format = "txt";
        public long addedAt = 0;
        /** Listening position (updated by PlaybackService). */
        public int lastChapter = 0;
        public int lastSeg = 0;
        /** Pure-reading position (updated by ReaderActivity), independent from listening. */
        public int readChapter = 0;
        public int readSeg = 0;
        public int totalChapters = 0;
        public long chars = 0;

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("title", title);
            o.put("author", author);
            o.put("format", format);
            o.put("addedAt", addedAt);
            o.put("lastChapter", lastChapter);
            o.put("lastSeg", lastSeg);
            o.put("readChapter", readChapter);
            o.put("readSeg", readSeg);
            o.put("totalChapters", totalChapters);
            o.put("chars", chars);
            return o;
        }

        static Book fromJson(JSONObject o) {
            Book b = new Book();
            b.id = o.optString("id");
            b.title = o.optString("title");
            b.author = o.optString("author");
            b.format = o.optString("format", "txt");
            b.addedAt = o.optLong("addedAt");
            b.lastChapter = o.optInt("lastChapter");
            b.lastSeg = o.optInt("lastSeg");
            b.readChapter = o.optInt("readChapter");
            b.readSeg = o.optInt("readSeg");
            b.totalChapters = o.optInt("totalChapters");
            b.chars = o.optLong("chars");
            return b;
        }
    }

    private Library() {
    }

    private static File booksFile(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), "books.json");
    }

    public static File booksDir(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), "books");
    }

    public static File bookDir(Context c, String bookId) {
        return new File(booksDir(c), bookId);
    }

    public static File cacheDir(Context c, String bookId) {
        File d = new File(bookDir(c, bookId), "cache");
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    public static File sourceFile(Context c, Book book) {
        return new File(bookDir(c, book.id), "source." + book.format);
    }

    /** File that all reading / narration paths parse: the AI-cleaned manuscript when available, else the original source. */
    public static File readableFile(Context c, Book book) {
        File clean = BookAi.cleanFile(c, book.id);
        if (clean != null && clean.isFile() && clean.length() > 0) {
            return clean;
        }
        return sourceFile(c, book);
    }

    public static String readableFormat(Context c, Book book) {
        File clean = BookAi.cleanFile(c, book.id);
        if (clean != null && clean.isFile() && clean.length() > 0) {
            return "clean";
        }
        return book.format;
    }

    /** Parse a book for reading/playback, transparently using the AI-cleaned manuscript if present. */
    public static BookParser.BookContent parseBook(Context c, Book book) throws IOException {
        File f = readableFile(c, book);
        if ("clean".equals(readableFormat(c, book))) {
            try {
                return BookParser.parseClean(f);
            } catch (Throwable ignored) {
                // Corrupt/stale clean file: fall through to the original source.
            }
        }
        return BookParser.parse(sourceFile(c, book), book.format);
    }

    public static synchronized List<Book> list(Context c) {
        List<Book> out = new ArrayList<>();
        File f = booksFile(c);
        if (!f.exists()) {
            return out;
        }
        try {
            String raw = new String(readAll(new FileInputStream(f)), "UTF-8");
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                out.add(Book.fromJson(arr.getJSONObject(i)));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static synchronized void saveAll(Context c, List<Book> books) {
        JSONArray arr = new JSONArray();
        for (Book b : books) {
            try {
                arr.put(b.toJson());
            } catch (Exception ignored) {
            }
        }
        File f = booksFile(c);
        File tmp = new File(f.getParentFile(), "books.json.tmp");
        try {
            OutputStream os = new FileOutputStream(tmp);
            try {
                os.write(arr.toString().getBytes("UTF-8"));
            } finally {
                os.close();
            }
            if (f.exists() && !f.delete()) {
                // fall through
            }
            if (!tmp.renameTo(f)) {
                copyFile(tmp, f);
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (Exception ignored) {
        }
    }

    public static Book get(Context c, String bookId) {
        for (Book b : list(c)) {
            if (b.id.equals(bookId)) {
                return b;
            }
        }
        return null;
    }

    public static String displayName(Context c, Uri uri) {
        String name = null;
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(uri, null, null, null, null);
            if (cur != null && cur.moveToFirst()) {
                int idx = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    name = cur.getString(idx);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (cur != null) {
                try {
                    cur.close();
                } catch (Throwable ignored) {
                }
            }
        }
        if (name == null) {
            name = uri.getLastPathSegment();
        }
        return name == null ? "未命名" : name;
    }

    /** Imports one document URI (SAF) into the local shelf. Blocking: call off the main thread. */
    public static Book importUri(Context c, Uri uri) throws Exception {
        String name = displayName(c, uri);
        String mime = c.getContentResolver().getType(uri);
        InputStream in = c.getContentResolver().openInputStream(uri);
        if (in == null) {
            throw new IOException("无法读取所选文件");
        }
        return importStream(c, name, mime, in);
    }

    /** v1.1.0: imports a local file (e.g. downloaded from a cloud drive / NAS) into the shelf. */
    public static Book importFile(Context c, File src) throws Exception {
        if (src == null || !src.isFile()) {
            throw new IOException("文件不存在");
        }
        return importStream(c, src.getName(), null, new FileInputStream(src));
    }

    private static Book importStream(Context c, String name, String mime, InputStream in) throws Exception {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        String format;
        if (lower.endsWith(".epub")) {
            format = "epub";
        } else if (lower.endsWith(".txt")) {
            format = "txt";
        } else if (mime != null && mime.contains("epub")) {
            format = "epub";
        } else if ("text/plain".equalsIgnoreCase(mime) && !lower.contains(".")) {
            format = "txt";
        } else {
            throw new IOException("仅支持导入 EPUB / TXT 电子书文件（收到：" + name + "）");
        }
        String id = "b" + System.currentTimeMillis();
        File dir = bookDir(c, id);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建书库目录");
        }
        File out = new File(dir, "source." + format);
        try {
            OutputStream os = new FileOutputStream(out);
            try {
                copy(in, os);
            } finally {
                os.close();
            }
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }

        BookParser.BookContent content;
        try {
            content = BookParser.parse(out, format);
        } catch (Throwable t) {
            // keep the raw file? no: unsupported/broken file should not stay on shelf
            deleteDir(dir);
            throw new IOException("解析失败：" + t.getMessage());
        }
        Book b = new Book();
        b.id = id;
        b.format = format;
        b.addedAt = System.currentTimeMillis();
        String ct = content.title == null ? "" : content.title.trim();
        String fallbackTitle = name.replaceFirst("\\.[^.]+$", "").trim();
        if ("txt".equals(format) && (ct.length() == 0 || "source".equalsIgnoreCase(ct))) {
            // BookParser saw the temporary file name ("source.txt"): prefer the first short title line, else the original file name.
            b.title = fallbackTitle.length() > 0 ? fallbackTitle : "未命名";
            try {
                String rawHead = BookParser.decode(readAll(new FileInputStream(out)));
                String firstLine = rawHead.replace("\uFEFF", "").split("\n", 2)[0].trim();
                if (firstLine.length() >= 2 && firstLine.length() <= 24 && !firstLine.matches("^第.{1,6}[章节回].*")) {
                    b.title = firstLine;
                }
            } catch (Throwable ignored) {
            }
        } else {
            b.title = ct.length() == 0 ? (fallbackTitle.length() > 0 ? fallbackTitle : "未命名") : ct;
        }
        b.author = content.author == null ? "" : content.author.trim();
        b.totalChapters = content.chapters.size();
        long chars = 0;
        for (BookParser.Chapter ch : content.chapters) {
            chars += ch.text.length();
        }
        b.chars = chars;
        List<Book> books = list(c);
        books.add(0, b);
        saveAll(c, books);
        return b;
    }

    /**
     * Imports plain text fetched from the 发现 page (public-domain book) into the local shelf.
     * Blocking: call off the main thread.
     */
    public static Book importText(Context c, String title, String author, String text) throws Exception {
        String id = "b" + System.currentTimeMillis();
        File dir = bookDir(c, id);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建书库目录");
        }
        File out = new File(dir, "source.txt");
        OutputStream os = new FileOutputStream(out);
        try {
            os.write(text.getBytes("UTF-8"));
        } finally {
            os.close();
        }
        BookParser.BookContent content;
        try {
            content = BookParser.parse(out, "txt");
        } catch (Throwable t) {
            deleteDir(dir);
            throw new IOException("解析失败：" + t.getMessage());
        }
        Book b = new Book();
        b.id = id;
        b.format = "txt";
        b.addedAt = System.currentTimeMillis();
        b.title = title == null || title.trim().length() == 0 ? "未命名" : title.trim();
        b.author = author == null ? "" : author.trim();
        b.totalChapters = content.chapters.size();
        long chars = 0;
        for (BookParser.Chapter ch : content.chapters) {
            chars += ch.text.length();
        }
        b.chars = chars;
        List<Book> books = list(c);
        books.add(0, b);
        saveAll(c, books);
        return b;
    }

    /** v1.3: 资产库里由「发现 → AI 哄睡对话」创建的对话资产（1 个对话 = 1 个独立资产）。 */
    public static boolean isChatBook(Book b) {
        return b != null && ((b.id != null && b.id.startsWith("chat-")) || "AI 哄睡对话".equals(b.author));
    }

    public static List<Book> chatBooks(Context c) {
        List<Book> out = new ArrayList<>();
        for (Book b : list(c)) {
            if (isChatBook(b)) {
                out.add(b);
            }
        }
        return out;
    }

    /**
     * 把一段 AI 哄睡对话保存为独立资产（txt 书稿，可直接阅读 / 按「哄睡故事」模式朗读）。
     * 资产 id 以 chat- 开头，朗读时会被强制锁定为「哄睡故事」模式。
     */
    public static Book importChat(Context c, String title, String text) throws Exception {
        String id = "chat-" + System.currentTimeMillis();
        File dir = bookDir(c, id);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建对话资产目录");
        }
        String body = text == null || text.trim().length() == 0 ? "（空对话）" : text.trim();
        File out = new File(dir, "source.txt");
        OutputStream os = new FileOutputStream(out);
        try {
            os.write(body.getBytes("UTF-8"));
        } finally {
            os.close();
        }
        BookParser.BookContent content;
        try {
            content = BookParser.parse(out, "txt");
        } catch (Throwable t) {
            deleteDir(dir);
            throw new IOException("解析失败：" + t.getMessage());
        }
        Book b = new Book();
        b.id = id;
        b.format = "txt";
        b.addedAt = System.currentTimeMillis();
        b.title = title == null || title.trim().length() == 0 ? "AI 哄睡对话" : title.trim();
        b.author = "AI 哄睡对话";
        b.totalChapters = content.chapters.size();
        long chars = 0;
        for (BookParser.Chapter ch : content.chapters) {
            chars += ch.text.length();
        }
        b.chars = chars;
        List<Book> books = list(c);
        books.add(0, b);
        saveAll(c, books);
        return b;
    }

    public static synchronized void updateProgress(Context c, String bookId, int chapter, int seg) {
        List<Book> books = list(c);
        boolean changed = false;
        for (Book b : books) {
            if (b.id.equals(bookId)) {
                if (b.lastChapter != chapter || b.lastSeg != seg) {
                    b.lastChapter = Math.max(0, chapter);
                    b.lastSeg = Math.max(0, seg);
                    changed = true;
                }
                break;
            }
        }
        if (changed) {
            saveAll(c, books);
        }
    }

    /** Pure-reading position, kept separate from the listening position in lastChapter/lastSeg. */
    public static synchronized void updateReadProgress(Context c, String bookId, int chapter, int seg) {
        List<Book> books = list(c);
        boolean changed = false;
        for (Book b : books) {
            if (b.id.equals(bookId)) {
                if (b.readChapter != chapter || b.readSeg != seg) {
                    b.readChapter = Math.max(0, chapter);
                    b.readSeg = Math.max(0, seg);
                    changed = true;
                }
                break;
            }
        }
        if (changed) {
            saveAll(c, books);
        }
    }

    public static synchronized void delete(Context c, String bookId) {
        List<Book> books = list(c);
        List<Book> keep = new ArrayList<>();
        for (Book b : books) {
            if (!b.id.equals(bookId)) {
                keep.add(b);
            }
        }
        saveAll(c, keep);
        deleteDir(bookDir(c, bookId));
    }

    // ------------------------------------------------------------------ local music

    public static File musicDir(Context c) {
        File d = new File(c.getApplicationContext().getFilesDir(), "music");
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    /** Cover image for a local book (filesDir/books/<id>/cover.jpg) when downloaded, else null. */
    public static File coverFile(Context c, String bookId) {
        if (c == null || bookId == null || bookId.length() == 0) {
            return null;
        }
        try {
            File f = new File(bookDir(c, bookId), "cover.jpg");
            return f.isFile() && f.length() > 0 ? f : null;
        } catch (Throwable t) {
            return null;
        }
    }

    public static File[] listMusic(Context c) {
        File[] fs = musicDir(c).listFiles();
        if (fs == null) {
            return new File[0];
        }
        List<File> out = new ArrayList<>();
        for (File f : fs) {
            if (!f.isFile()) {
                continue;
            }
            // 歌词 / 封面等附属文件不当成音频列出：每首歌的 .lrc 归属到同名歌曲条目里显示
            String n = f.getName().toLowerCase(java.util.Locale.ROOT);
            if (n.startsWith(".") || n.endsWith(".lrc") || n.endsWith(".txt")
                    || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp")) {
                continue;
            }
            out.add(f);
        }
        return out.toArray(new File[0]);
    }

    private static boolean isAudioFile(String name, String mime) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".flac")
                || lower.endsWith(".wav") || lower.endsWith(".ogg") || lower.endsWith(".aac")
                || lower.endsWith(".opus") || lower.endsWith(".wma") || lower.endsWith(".amr")) {
            return true;
        }
        return mime != null && mime.toLowerCase(Locale.ROOT).startsWith("audio/");
    }

    public static File importMusic(Context c, Uri uri) throws Exception {
        String rawName = displayName(c, uri);
        String mime = c.getContentResolver().getType(uri);
        if (!isAudioFile(rawName, mime)) {
            throw new IOException("仅支持导入音频文件（mp3 / m4a / flac / wav / ogg / aac），收到：" + rawName);
        }
        String name = rawName.replaceAll("[\\\\/:*?\"<>|]", "_");
        File out = new File(musicDir(c), name);
        int i = 1;
        while (out.exists()) {
            out = new File(musicDir(c), i + "_" + name);
            i++;
        }
        InputStream in = c.getContentResolver().openInputStream(uri);
        if (in == null) {
            throw new IOException("无法读取音频");
        }
        try {
            OutputStream os = new FileOutputStream(out);
            try {
                copy(in, os);
            } finally {
                os.close();
            }
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    /** v1.1.0: imports a downloaded audio file into filesDir/music with a unique safe name. */
    public static File importMusicFile(Context c, File src, String displayName) throws Exception {
        if (src == null || !src.isFile()) {
            throw new IOException("音频文件不存在");
        }
        String name = (displayName == null || displayName.length() == 0 ? src.getName() : displayName)
                .replaceAll("[\\\\/:*?\"<>|]", "_");
        File out = new File(musicDir(c), name);
        int i = 1;
        while (out.exists()) {
            out = new File(musicDir(c), i + "_" + name);
            i++;
        }
        InputStream in = new FileInputStream(src);
        try {
            OutputStream os = new FileOutputStream(out);
            try {
                copy(in, os);
            } finally {
                os.close();
            }
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ io utils

    public static void copyFile(File from, File to) {
        try {
            InputStream in = new FileInputStream(from);
            try {
                OutputStream os = new FileOutputStream(to);
                try {
                    copy(in, os);
                } finally {
                    os.close();
                }
            } finally {
                in.close();
            }
        } catch (Exception ignored) {
        }
    }

    public static void deleteDir(File dir) {
        if (dir == null || !dir.exists()) {
            return;
        }
        File[] fs = dir.listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (f.isDirectory()) {
                    deleteDir(f);
                } else {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        dir.delete();
    }

    public static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        copy(in, bos);
        return bos.toByteArray();
    }

    public static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[32768];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
    }

    public static String readText(File f) {
        try {
            return new String(readAll(new FileInputStream(f)), "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    public static void writeText(File f, String text) {
        try {
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            OutputStream os = new FileOutputStream(f);
            try {
                os.write(text.getBytes("UTF-8"));
            } finally {
                os.close();
            }
        } catch (Exception ignored) {
        }
    }
}
