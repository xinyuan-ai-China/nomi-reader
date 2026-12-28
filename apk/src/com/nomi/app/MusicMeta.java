package com.nomi.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v0.9.3 music metadata & lyrics reader (local-first, no network).
 * <ul>
 *   <li>Metadata: MediaMetadataRetriever (title / artist / album / year / genre / duration / bitrate /
 *       sample rate / MIME) + file size / format + embedded album cover.</li>
 *   <li>Lyrics priority: a same-name {@code .lrc} next to the audio file, then embedded lyrics
 *       (ID3v2 USLT, FLAC Vorbis comment LYRICS=, MP4 ©lyr). No lyrics → empty result.</li>
 * </ul>
 */
public final class MusicMeta {

    private MusicMeta() {
    }

    // ---------------------------------------------------------------- data classes

    public static final class Meta {
        public String title = "";
        public String artist = "";
        public String album = "";
        public String albumArtist = "";
        public String year = "";
        public String genre = "";
        public String mime = "";
        public String format = "";
        public String fileName = "";
        public String path = "";
        public int durationMs = 0;
        public int bitrateKbps = 0;
        public int sampleRate = 0;
        public long fileSize = 0L;
        public Bitmap cover = null;
    }

    public static final class LrcLine {
        public int timeMs = 0;
        public String text = "";

        public LrcLine(int timeMs, String text) {
            this.timeMs = timeMs;
            this.text = text == null ? "" : text;
        }
    }

    public static final class Lyrics {
        /** Plain text as shown when there is no time axis. */
        public String raw = "";
        /** Time-tagged lines sorted by time (empty when unsynced). */
        public List<LrcLine> lines = new ArrayList<>();
        public boolean synced = false;
        /** Where the lyrics came from: "同名 .lrc" / "内嵌歌词" / "". */
        public String source = "";
        /** Applied per-song LRC offset in ms (positive = lyrics shown later). */
        public int offsetMs = 0;

        public boolean isEmpty() {
            return (raw == null || raw.trim().length() == 0) && lines.isEmpty();
        }

        /** Index of the line active at {@code positionMs}, or -1 before the first line. */
        public int indexAt(int positionMs) {
            int idx = -1;
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).timeMs <= positionMs) {
                    idx = i;
                } else {
                    break;
                }
            }
            return idx;
        }
    }

    // ---------------------------------------------------------------- metadata

    /** Read metadata for a file in the local music library (or any readable audio file). */
    public static Meta read(Context c, File f) {
        Meta m = new Meta();
        if (f == null) {
            return m;
        }
        m.path = f.getAbsolutePath();
        m.fileName = f.getName();
        m.fileSize = f.length();
        String base = f.getName();
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            m.format = base.substring(dot + 1).toUpperCase(Locale.ROOT);
            base = base.substring(0, dot);
        }
        m.title = base;
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(f.getAbsolutePath());
            String v = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
            if (v != null && v.trim().length() > 0) {
                m.title = v.trim();
            }
            v = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
            if (v != null) {
                m.artist = v.trim();
            }
            v = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
            if (v != null) {
                m.album = v.trim();
            }
            try {
                v = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST);
                if (v != null) {
                    m.albumArtist = v.trim();
                }
            } catch (Throwable ignored) {
            }
            v = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR);
            if (v != null) {
                m.year = v.trim();
            }
            v = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE);
            if (v != null) {
                m.genre = v.trim();
            }
            v = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE);
            if (v != null) {
                m.mime = v.trim();
            }
            m.durationMs = parseInt(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION), 0);
            int kbps = parseInt(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE), 0) / 1000;
            m.bitrateKbps = Math.max(0, kbps);
            try {
                m.sampleRate = parseInt(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE), 0);
            } catch (Throwable ignored) {
            }
            try {
                byte[] pic = mmr.getEmbeddedPicture();
                if (pic != null && pic.length > 0) {
                    m.cover = decodeCover(pic);
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                mmr.release();
            } catch (Throwable ignored) {
            }
        }
        return m;
    }

    public static Meta read(Context c, String fileName) {
        if (fileName == null || fileName.length() == 0) {
            return new Meta();
        }
        return read(c, new File(Library.musicDir(c), fileName));
    }

    private static int parseInt(String s, int def) {
        if (s == null) {
            return def;
        }
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private static Bitmap decodeCover(byte[] pic) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
            int sample = 1;
            while (sample < 16 && (o.outWidth / sample > 640 || o.outHeight / sample > 640)) {
                sample *= 2;
            }
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(pic, 0, pic.length, o2);
        } catch (Throwable t) {
            return null;
        }
    }

    public static String formatDuration(int ms) {
        if (ms <= 0) {
            return "--:--";
        }
        int total = ms / 1000;
        int h = total / 3600;
        int m = (total % 3600) / 60;
        int s = total % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    public static String formatSize(long bytes) {
        if (bytes <= 0) {
            return "--";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(Locale.US, "%.0f KB", kb);
        }
        return String.format(Locale.US, "%.1f MB", kb / 1024.0);
    }

    // ---------------------------------------------------------------- lyrics

    /**
     * Lyrics for an audio file: a same-name {@code .lrc} beside it wins, then embedded lyrics.
     * Never returns null.
     */
    public static Lyrics lyrics(Context c, File audio) {
        Lyrics out = new Lyrics();
        if (audio == null) {
            return out;
        }
        // 1) same-name .lrc (case-insensitive extension)
        File lrc = findLrc(audio);
        if (lrc != null) {
            try {
                String txt = readTextFile(lrc, 1024 * 1024);
                if (txt != null && txt.trim().length() > 0) {
                    Lyrics l = parseLrc(txt);
                    if (!l.isEmpty()) {
                        l.source = "同名 .lrc · " + lrc.getName();
                        return withOffset(c, audio, l);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // 2) embedded
        try {
            String emb = readEmbeddedLyrics(audio);
            if (emb != null && emb.trim().length() > 0) {
                Lyrics l = parseLrc(emb);
                if (!l.isEmpty()) {
                    l.source = "内嵌歌词";
                    return withOffset(c, audio, l);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** Shift synced lyric line times by the per-song offset (seconds remembered in Prefs). */
    private static Lyrics withOffset(Context c, File audio, Lyrics l) {
        if (l == null || audio == null) {
            return l;
        }
        float off = Prefs.lrcOffsetSec(c, audio.getName());
        int ms = Math.round(off * 1000f);
        l.offsetMs = ms;
        if (ms != 0 && l.synced && l.lines != null) {
            for (LrcLine line : l.lines) {
                line.timeMs = Math.max(0, line.timeMs + ms);
            }
        }
        return l;
    }

    /** Delete the sidecar .lrc for a library track (and forget its offset). */
    public static boolean deleteLrc(Context c, String audioFileName) {
        if (c == null || audioFileName == null || audioFileName.length() == 0) {
            return false;
        }
        File audio = new File(Library.musicDir(c), audioFileName);
        File lrc = findLrc(audio);
        boolean ok = false;
        if (lrc != null && lrc.isFile()) {
            ok = lrc.delete();
        }
        Prefs.clearLrcOffset(c, audioFileName);
        LrcFinder.forget(audioFileName);
        return ok;
    }

    public static Lyrics lyrics(Context c, String fileName) {
        if (fileName == null || fileName.length() == 0) {
            return new Lyrics();
        }
        return lyrics(c, new File(Library.musicDir(c), fileName));
    }

    public static File findLrc(File audio) {
        try {
            File dir = audio.getParentFile();
            if (dir == null) {
                return null;
            }
            String n = audio.getName();
            int dot = n.lastIndexOf('.');
            String base = dot > 0 ? n.substring(0, dot) : n;
            File exact = new File(dir, base + ".lrc");
            if (exact.isFile()) {
                return exact;
            }
            File[] fs = dir.listFiles();
            if (fs != null) {
                for (File f : fs) {
                    if (!f.isFile()) {
                        continue;
                    }
                    String fn = f.getName();
                    if ((fn.equalsIgnoreCase(base + ".lrc") || fn.equalsIgnoreCase(base + ".LRC"))
                            && fn.length() == base.length() + 4) {
                        return f;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * v0.9.3: import a user-picked .lrc file for a track in the local music library.
     * The picked lyrics are validated (must parse to non-empty lyrics) and saved as
     * {@code <audio base>.lrc} beside the audio file, so {@link #findLrc(File)} always resolves it
     * regardless of the original file name. Blocking: call off the main thread.
     *
     * @return the saved same-name .lrc file
     */
    public static File importLrc(Context c, String audioFileName, Uri uri) throws Exception {
        if (c == null || audioFileName == null || audioFileName.length() == 0 || uri == null) {
            throw new IOException("无效的歌词导入请求");
        }
        File audio = new File(Library.musicDir(c), audioFileName);
        if (!audio.isFile()) {
            throw new IOException("音乐文件不存在：" + audioFileName);
        }
        byte[] all;
        InputStream in = c.getContentResolver().openInputStream(uri);
        if (in == null) {
            throw new IOException("无法读取所选的歌词文件");
        }
        try {
            all = readAll(in, 1024 * 1024);
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
        if (all == null || all.length == 0) {
            throw new IOException("所选的歌词文件是空的");
        }
        String txt = decodeAuto(all);
        Lyrics parsed = parseLrc(txt);
        if (parsed.isEmpty()) {
            throw new IOException("所选文件不是可识别的歌词（.lrc）");
        }
        String n = audio.getName();
        int dot = n.lastIndexOf('.');
        String base = dot > 0 ? n.substring(0, dot) : n;
        File dir = audio.getParentFile();
        if (dir == null) {
            throw new IOException("音乐目录不可用");
        }
        File old = findLrc(audio);
        File out = new File(dir, base + ".lrc");
        FileOutputStream fo = new FileOutputStream(out, false);
        try {
            fo.write(all);
            fo.flush();
        } finally {
            try {
                fo.close();
            } catch (Throwable ignored) {
            }
        }
        if (old != null && !old.getAbsolutePath().equals(out.getAbsolutePath())) {
            // drop a differently-cased old sidecar so there is only one lyric file per track
            //noinspection ResultOfMethodCallIgnored
            old.delete();
        }
        return out;
    }

    /**
     * v0.9.3: save online-matched lyrics as {@code <audio base>.lrc} (UTF-8) beside the audio file.
     * The text must parse to non-empty lyrics. Blocking: call off the main thread.
     */
    public static File saveLrcText(Context c, String audioFileName, String text) throws Exception {
        if (c == null || audioFileName == null || audioFileName.length() == 0) {
            throw new IOException("无效的歌词保存请求");
        }
        File audio = new File(Library.musicDir(c), audioFileName);
        if (!audio.isFile()) {
            throw new IOException("音乐文件不存在：" + audioFileName);
        }
        if (text == null) {
            throw new IOException("歌词为空");
        }
        String txt = text.replace("\r\n", "\n").replace('\r', '\n').trim();
        Lyrics parsed = parseLrc(txt);
        if (parsed.isEmpty()) {
            throw new IOException("不是可识别的歌词");
        }
        String n = audio.getName();
        int dot = n.lastIndexOf('.');
        String base = dot > 0 ? n.substring(0, dot) : n;
        File dir = audio.getParentFile();
        if (dir == null) {
            throw new IOException("音乐目录不可用");
        }
        File old = findLrc(audio);
        File out = new File(dir, base + ".lrc");
        FileOutputStream fo = new FileOutputStream(out, false);
        try {
            fo.write(txt.getBytes(StandardCharsets.UTF_8));
            fo.flush();
        } finally {
            try {
                fo.close();
            } catch (Throwable ignored) {
            }
        }
        if (old != null && !old.getAbsolutePath().equals(out.getAbsolutePath())) {
            //noinspection ResultOfMethodCallIgnored
            old.delete();
        }
        return out;
    }

    private static final Pattern TIME_TAG = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]");
    private static final Pattern META_TAG = Pattern.compile("^\\[[a-zA-Z]+:[^]]*]$");

    /**
     * Parse LRC-style text. Lines may carry one or more {@code [mm:ss.xx]} tags followed by the text;
     * a text without any time tag is treated as unsynced lyrics.
     */
    public static Lyrics parseLrc(String raw) {
        Lyrics out = new Lyrics();
        if (raw == null) {
            return out;
        }
        String s = raw.replace("\r\n", "\n").replace('\r', '\n');
        // strip UTF-8 BOM
        if (s.length() > 0 && s.charAt(0) == '\uFEFF') {
            s = s.substring(1);
        }
        out.raw = s.trim();
        String[] rows = s.split("\n");
        List<LrcLine> lines = new ArrayList<>();
        for (String row : rows) {
            String r = row.trim();
            if (r.length() == 0) {
                continue;
            }
            if (META_TAG.matcher(r).matches()) {
                continue; // [ti:...] [ar:...] etc.
            }
            Matcher m = TIME_TAG.matcher(r);
            List<Integer> times = new ArrayList<>();
            int end = 0;
            while (m.find()) {
                if (m.start() != end) {
                    break; // tags must be a contiguous prefix
                }
                int mm = parseInt(m.group(1), 0);
                int ss = parseInt(m.group(2), 0);
                int frac = 0;
                String f = m.group(3);
                if (f != null) {
                    if (f.length() == 1) {
                        frac = Integer.parseInt(f) * 100;
                    } else if (f.length() == 2) {
                        frac = Integer.parseInt(f) * 10;
                    } else {
                        frac = Integer.parseInt(f);
                    }
                }
                times.add(mm * 60000 + ss * 1000 + frac);
                end = m.end();
            }
            if (times.isEmpty()) {
                continue;
            }
            String text = r.substring(end).trim();
            for (int t : times) {
                lines.add(new LrcLine(t, text));
            }
        }
        if (!lines.isEmpty()) {
            Collections.sort(lines, new Comparator<LrcLine>() {
                @Override
                public int compare(LrcLine a, LrcLine b) {
                    return a.timeMs - b.timeMs;
                }
            });
            out.lines = lines;
            out.synced = true;
            StringBuilder sb = new StringBuilder();
            for (LrcLine l : lines) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(l.text);
            }
            out.raw = sb.toString().trim();
        }
        return out;
    }

    private static String readTextFile(File f, int maxBytes) throws Exception {
        InputStream in = new FileInputStream(f);
        try {
            byte[] all = readAll(in, maxBytes);
            return decodeAuto(all);
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String decodeAuto(byte[] all) {
        if (all == null || all.length == 0) {
            return "";
        }
        int off = 0;
        if (all.length >= 3 && (all[0] & 0xFF) == 0xEF && (all[1] & 0xFF) == 0xBB && (all[2] & 0xFF) == 0xBF) {
            off = 3;
        }
        try {
            CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return dec.decode(ByteBuffer.wrap(all, off, all.length - off)).toString();
        } catch (CharacterCodingException e) {
            try {
                return new String(all, off, all.length - off, Charset.forName("GBK"));
            } catch (Throwable t) {
                return new String(all, off, all.length - off, StandardCharsets.UTF_8);
            }
        } catch (Throwable t) {
            return new String(all, off, all.length - off, StandardCharsets.UTF_8);
        }
    }

    private static byte[] readAll(InputStream in, int max) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            if (total + n > max) {
                n = max - total;
            }
            if (n <= 0) {
                break;
            }
            bos.write(buf, 0, n);
            total += n;
            if (total >= max) {
                break;
            }
        }
        return bos.toByteArray();
    }

    // ---------------------------------------------------------------- embedded lyrics (raw container parsing)

    /** Best-effort embedded lyrics: ID3v2 USLT (mp3), FLAC Vorbis comment, MP4 ©lyr. Empty when none. */
    static String readEmbeddedLyrics(File f) {
        if (f == null || !f.isFile() || f.length() < 16) {
            return "";
        }
        try {
            FileInputStream in = new FileInputStream(f);
            try {
                byte[] head = new byte[10];
                int n = readFully(in, head, 0, 10);
                if (n >= 10) {
                    if (head[0] == 'I' && head[1] == 'D' && head[2] == '3') {
                        int ver = head[3] & 0xFF;
                        int flags = head[5] & 0xFF;
                        int size = syncsafe(head, 6);
                        if (size > 0) {
                            int cap = Math.min(size, 24 * 1024 * 1024);
                            byte[] tag = new byte[cap + 10];
                            System.arraycopy(head, 0, tag, 0, 10);
                            int got = readFully(in, tag, 10, cap);
                            return parseId3v2Lyrics(tag, 10 + got, ver, flags);
                        }
                    } else if (head[0] == 'f' && head[1] == 'L' && head[2] == 'a' && head[3] == 'C') {
                        String v = parseFlacLyrics(in);
                        if (v != null && v.length() > 0) {
                            return v;
                        }
                    }
                }
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            // MP4 / M4A: moov may be at the start or at the end; scan the first 1.5 MB and the last 4 MB.
            long len = f.length();
            long tailLen = Math.min(len, 4L * 1024 * 1024);
            long tailStart = Math.max(0, len - tailLen);
            try {
                java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
                try {
                    byte[] tail = new byte[(int) tailLen];
                    raf.seek(tailStart);
                    raf.readFully(tail);
                    String v = scanMp4Lyrics(tail);
                    if (v != null && v.length() > 0) {
                        return v;
                    }
                    if (tailStart > 0) {
                        int headLen = (int) Math.min(len, 1536 * 1024);
                        byte[] headBuf = new byte[headLen];
                        raf.seek(0);
                        raf.readFully(headBuf);
                        v = scanMp4Lyrics(headBuf);
                        if (v != null && v.length() > 0) {
                            return v;
                        }
                    }
                } finally {
                    try {
                        raf.close();
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static int readFully(InputStream in, byte[] buf, int off, int len) {
        int total = 0;
        try {
            while (total < len) {
                int n = in.read(buf, off + total, len - total);
                if (n <= 0) {
                    break;
                }
                total += n;
            }
        } catch (Throwable ignored) {
        }
        return total;
    }

    private static int syncsafe(byte[] b, int off) {
        return ((b[off] & 0x7F) << 21) | ((b[off + 1] & 0x7F) << 14) | ((b[off + 2] & 0x7F) << 7) | (b[off + 3] & 0x7F);
    }

    private static int be32(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16) | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    private static int le32(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8) | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    /** Parse ID3v2.2 / v2.3 / v2.4 frames looking for USLT (v2.2: ULT). */
    static String parseId3v2Lyrics(byte[] tag, int len, int ver, int flags) {
        try {
            int pos = 10;
            if (ver <= 2) {
                // ID3v2.2: 3-byte frame id + 3-byte size, no extended header handling beyond skipping
                while (pos + 6 <= len) {
                    if (tag[pos] == 0) {
                        break;
                    }
                    String id = new String(tag, pos, 3, StandardCharsets.ISO_8859_1);
                    int size = ((tag[pos + 3] & 0xFF) << 16) | ((tag[pos + 4] & 0xFF) << 8) | (tag[pos + 5] & 0xFF);
                    int body = pos + 6;
                    if (size <= 0 || body + size > len) {
                        break;
                    }
                    if ("ULT".equals(id)) {
                        String txt = parseUsltBody(tag, body, body + size);
                        if (txt.length() > 0) {
                            return txt;
                        }
                    }
                    pos = body + size;
                }
                return "";
            }
            // extended header (v2.3: size excludes the 4 size bytes; v2.4: syncsafe size includes itself)
            if ((flags & 0x40) != 0 && pos + 4 <= len) {
                if (ver == 4) {
                    pos += Math.max(0, syncsafe(tag, pos));
                } else {
                    pos += Math.max(0, be32(tag, pos) + 4);
                }
            }
            while (pos + 10 <= len) {
                if (tag[pos] == 0) {
                    break;
                }
                String id = new String(tag, pos, 4, StandardCharsets.ISO_8859_1);
                boolean valid = true;
                for (int i = 0; i < 4; i++) {
                    char ch = id.charAt(i);
                    if (!((ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9'))) {
                        valid = false;
                        break;
                    }
                }
                if (!valid) {
                    break;
                }
                int size = ver == 4 ? syncsafe(tag, pos + 4) : be32(tag, pos + 4);
                int body = pos + 10;
                if (size <= 0 || body + size > len) {
                    break;
                }
                if ("USLT".equals(id)) {
                    String txt = parseUsltBody(tag, body, body + size);
                    if (txt.length() > 0) {
                        return txt;
                    }
                }
                pos = body + size;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** USLT body: encoding(1) + language(3) + descriptor(null-terminated) + lyrics. */
    private static String parseUsltBody(byte[] b, int start, int end) {
        if (end - start < 5) {
            return "";
        }
        int enc = b[start] & 0xFF;
        int i = start + 4;
        int textStart;
        if (enc == 1 || enc == 2) {
            textStart = end;
            while (i + 1 < end) {
                if (b[i] == 0 && b[i + 1] == 0) {
                    textStart = i + 2;
                    break;
                }
                i += 2;
            }
        } else {
            textStart = end;
            while (i < end) {
                if (b[i] == 0) {
                    textStart = i + 1;
                    break;
                }
                i++;
            }
        }
        if (textStart >= end) {
            return "";
        }
        return decodeBytes(b, textStart, end - textStart, enc).trim();
    }

    // decode text by ID3 encoding byte: 0=ISO-8859-1 (GBK fallback for CJK), 1=UTF-16+BOM, 2=UTF-16BE, 3=UTF-8
    private static String decodeBytes(byte[] b, int off, int len, int enc) {
        if (len <= 0) {
            return "";
        }
        try {
            Charset cs;
            int s = off;
            int l = len;
            if (enc == 1) {
                if (l >= 2 && (b[s] & 0xFF) == 0xFF && (b[s + 1] & 0xFF) == 0xFE) {
                    cs = StandardCharsets.UTF_16LE;
                    s += 2;
                    l -= 2;
                } else if (l >= 2 && (b[s] & 0xFF) == 0xFE && (b[s + 1] & 0xFF) == 0xFF) {
                    cs = StandardCharsets.UTF_16BE;
                    s += 2;
                    l -= 2;
                } else {
                    cs = StandardCharsets.UTF_16LE;
                }
            } else if (enc == 2) {
                cs = StandardCharsets.UTF_16BE;
            } else if (enc == 3) {
                cs = StandardCharsets.UTF_8;
            } else {
                boolean high = false;
                for (int i = off; i < off + len; i++) {
                    if ((b[i] & 0x80) != 0) {
                        high = true;
                        break;
                    }
                }
                cs = high ? Charset.forName("GBK") : StandardCharsets.ISO_8859_1;
            }
            String str = new String(b, s, l, cs);
            int z = str.indexOf('\0');
            if (z >= 0) {
                str = str.substring(0, z);
            }
            return str.replace("\r\n", "\n").replace('\r', '\n');
        } catch (Throwable t) {
            return "";
        }
    }

    /** FLAC metadata blocks: look for a VORBIS_COMMENT (type 4) with LYRICS / UNSYNCEDLYRICS. */
    private static String parseFlacLyrics(InputStream in) {
        try {
            byte[] hdr = new byte[4];
            while (true) {
                if (readFully(in, hdr, 0, 4) < 4) {
                    return "";
                }
                boolean last = (hdr[0] & 0x80) != 0;
                int type = hdr[0] & 0x7F;
                int blockLen = ((hdr[1] & 0xFF) << 16) | ((hdr[2] & 0xFF) << 8) | (hdr[3] & 0xFF);
                if (type == 4) {
                    int cap = Math.min(blockLen, 16 * 1024 * 1024);
                    byte[] body = new byte[cap];
                    int got = readFully(in, body, 0, cap);
                    String v = parseVorbisComment(body, got);
                    if (v != null && v.length() > 0) {
                        return v;
                    }
                    if (last) {
                        return "";
                    }
                    long skip = blockLen - got;
                    while (skip > 0) {
                        long n = in.skip(skip);
                        if (n <= 0) {
                            return "";
                        }
                        skip -= n;
                    }
                } else {
                    long skip = blockLen;
                    while (skip > 0) {
                        long n = in.skip(skip);
                        if (n <= 0) {
                            return "";
                        }
                        skip -= n;
                    }
                }
                if (last) {
                    return "";
                }
            }
        } catch (Throwable t) {
            return "";
        }
    }

    private static String parseVorbisComment(byte[] b, int len) {
        try {
            int pos = 0;
            if (pos + 4 > len) {
                return "";
            }
            int vendorLen = le32(b, pos);
            pos += 4 + vendorLen;
            if (pos + 4 > len) {
                return "";
            }
            int count = le32(b, pos);
            pos += 4;
            for (int i = 0; i < count && pos + 4 <= len; i++) {
                int clen = le32(b, pos);
                pos += 4;
                if (clen < 0 || pos + clen > len) {
                    break;
                }
                String c = new String(b, pos, clen, StandardCharsets.UTF_8);
                pos += clen;
                int eq = c.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = c.substring(0, eq).trim().toUpperCase(Locale.ROOT);
                if ("LYRICS".equals(key) || "UNSYNCEDLYRICS".equals(key) || "UNSYNCED LYRICS".equals(key)
                        || "SYNCEDLYRICS".equals(key)) {
                    String v = c.substring(eq + 1).trim();
                    if (v.length() > 0) {
                        return v;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /**
     * Scan a raw buffer for an MP4 ©lyr atom:
     * [size(4) at t-4][©lyr(4)][data box size(4)][data(4)][version/flags(4)][locale(4)][utf8 text].
     */
    private static String scanMp4Lyrics(byte[] b) {
        try {
            for (int t = 1; t + 20 <= b.length; t++) {
                if ((b[t] & 0xFF) == 0xA9 && b[t + 1] == 'l' && b[t + 2] == 'y' && b[t + 3] == 'r') {
                    int dataSize = be32(b, t + 4);
                    if (!(b[t + 8] == 'd' && b[t + 9] == 'a' && b[t + 10] == 't' && b[t + 11] == 'a')) {
                        continue;
                    }
                    int textLen = dataSize - 16;
                    int start = t + 20;
                    if (textLen <= 0 || textLen > 4 * 1024 * 1024 || start + textLen > b.length) {
                        continue;
                    }
                    String s = new String(b, start, textLen, StandardCharsets.UTF_8);
                    int z = 0;
                    while (z < s.length() && (s.charAt(z) == '\0' || s.charAt(z) == '\uFEFF')) {
                        z++;
                    }
                    s = s.substring(z).trim();
                    if (s.length() > 0) {
                        return s;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }
}
