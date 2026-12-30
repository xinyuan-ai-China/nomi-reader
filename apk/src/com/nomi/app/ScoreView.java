package com.nomi.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/**
 * v1.1.0 AI 识谱结果的可视化（本地算法估计调性、速度、拍号与时值）：
 * <ul>
 *   <li>简谱：按估计的调性定调（1 = 主音），数字 1–7、升号 #、上下圆点表示高 / 低八度、小节线，
 *       并按估计时值绘制下划线（八分 / 十六分音符）、附点与延长线。</li>
 *   <li>五线谱：高音谱表、调号（# / b）、小节线、符头（实心四分及更短、空心二分及更长）、符干、符尾（八分 / 十六分）、
 *       附点、临时升降号与加线；每行 4 小节。</li>
 * </ul>
 * 节拍、拍号、时值与调性来自对音频的自动估计（4/4 为默认推定），不是人工校对过的专业乐谱。
 */
public final class ScoreView extends View {

    private static final int BARS_PER_ROW = 2;
    private static final String[] FLAT_ORDER = {"b", "e", "a", "d", "g", "c", "f"};
    private static final int[] SHARP_STEPS = {8, 5, 9, 6, 3, 7, 4}; // F C G D A E B on treble staff (E4 bottom line = 0)
    private static final int[] FLAT_STEPS = {4, 7, 3, 6, 2, 5, 1};  // B E A D G C F
    private static final int[] SHARP_PCS = {5, 0, 7, 2, 9, 4, 11};
    private static final int[] FLAT_PCS = {11, 4, 9, 2, 7, 0, 5};
    private static final int[] SHARP_STEP_OF_PC = {0, 0, 1, 1, 2, 3, 3, 4, 4, 5, 5, 6};
    private static final int[] FLAT_STEP_OF_PC = {0, 1, 1, 2, 2, 3, 4, 4, 5, 5, 6, 6};
    private static final int[] MAJOR_FIFTHS = {0, -5, 2, -3, 4, -1, 6, 1, -4, 3, -2, 5};

    private final int[] midis;
    private final int[] startMs;
    private final int[] durationsMs;
    private final int bpm;
    private final int beatsPerBar;
    private final int tonicPc;
    private final boolean minor;
    private final String keyLabel;
    private final int timeSigNum;
    private final int timeSigDen;
    private final int fifths;
    private final int rowCount;
    private final float density;
    private final float totalHeight;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private boolean printMode = false;

    public ScoreView(Context c, int[] midis, int[] startMs) {
        this(c, midis, startMs, null, 96, 4, 0, false, "C 调（1 = C）");
    }

    public ScoreView(Context c, int[] midis, int[] startMs, int[] durationsMs, int bpm, int beatsPerBar,
                     int tonicPc, boolean minor, String keyLabel) {
        super(c);
        // 清理 <110ms 的泛音毛刺并合并紧邻同音微碎音，避免乐谱密密麻麻无法辨认
        int rawN = (midis == null || startMs == null) ? 0 : Math.min(midis.length, startMs.length);
        int[] cm = new int[rawN];
        int[] cs = new int[rawN];
        int[] cd = new int[rawN];
        int cn = 0;
        for (int i = 0; i < rawN; i++) {
            int m = midis[i];
            int s = startMs[i];
            int d = (durationsMs != null && i < durationsMs.length && durationsMs[i] > 0) ? durationsMs[i] : 250;
            if (d < 110 && rawN > 24) {
                continue;
            }
            if (cn > 0 && cm[cn - 1] == m && (s - (cs[cn - 1] + cd[cn - 1])) < 70) {
                cd[cn - 1] = Math.max(cd[cn - 1], (s + d) - cs[cn - 1]);
            } else {
                cm[cn] = m;
                cs[cn] = s;
                cd[cn] = d;
                cn++;
            }
        }
        this.midis = java.util.Arrays.copyOf(cm, cn);
        this.startMs = java.util.Arrays.copyOf(cs, cn);
        this.durationsMs = java.util.Arrays.copyOf(cd, cn);
        this.bpm = bpm > 0 ? Math.max(40, Math.min(220, bpm)) : 96;
        this.beatsPerBar = (beatsPerBar == 3 || beatsPerBar == 2) ? beatsPerBar : 4;
        this.timeSigNum = this.beatsPerBar;
        this.timeSigDen = 4;
        this.tonicPc = ((tonicPc % 12) + 12) % 12;
        this.minor = minor;
        this.keyLabel = keyLabel == null || keyLabel.length() == 0 ? "C 调（1 = C）" : keyLabel;
        int relMajor = minor ? (this.tonicPc + 3) % 12 : this.tonicPc;
        this.fifths = MAJOR_FIFTHS[relMajor];
        density = c.getResources().getDisplayMetrics().density;

        double beatMs = 60000.0 / this.bpm;
        double rowBeats = (double) BARS_PER_ROW * this.beatsPerBar;
        int maxRow = 0;
        if (this.midis.length > 0 && this.startMs.length > 0) {
            for (int i = 0; i < this.midis.length && i < this.startMs.length; i++) {
                double sb = (this.startMs[i] - this.startMs[0]) / beatMs;
                int row = (int) Math.floor(Math.max(0.0, sb) / rowBeats);
                if (row > maxRow) {
                    maxRow = row;
                }
            }
        }
        rowCount = Math.max(1, Math.min(48, maxRow + 1));
        // Must match the layout constants used in onDraw.
        totalHeight = dp(46) + rowCount * dp(54) + dp(22) + dp(26) + rowCount * dp(96) + dp(18);
    }

    public void setPrintMode(boolean print) {
        this.printMode = print;
    }

    /** 导出白底黑字 A4 多页 PDF 乐谱，返回保存路径（保存于应用外部导出目录/Downloads）。 */
    public java.io.File exportPdf(Context c, String rawTitle) throws Exception {
        String safe = (rawTitle == null || rawTitle.trim().length() == 0 ? "诺眠识谱" : rawTitle.trim())
                .replaceAll("[\\\\/:*?\"<>|]", "_");
        if (safe.length() > 36) {
            safe = safe.substring(0, 36);
        }
        // 先以白底高清宽度（1080px）渲染完整乐谱位图，再按 A4 比例清晰分页写入 PdfDocument
        int renderW = 1080;
        boolean oldPrint = this.printMode;
        this.printMode = true;
        measure(MeasureSpec.makeMeasureSpec(renderW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec((int) Math.ceil(totalHeight), MeasureSpec.EXACTLY));
        int renderH = Math.max(400, getMeasuredHeight());
        layout(0, 0, renderW, renderH);
        android.graphics.Bitmap full = android.graphics.Bitmap.createBitmap(renderW, renderH, android.graphics.Bitmap.Config.ARGB_8888);
        Canvas bmpCanvas = new Canvas(full);
        bmpCanvas.drawColor(0xFFFFFFFF);
        draw(bmpCanvas);
        this.printMode = oldPrint;

        // A4 尺寸（72dpi 标准点：595 x 842）
        int pageW = 595;
        int pageH = 842;
        int marginX = 32;
        int headerH = 56;
        int footerH = 26;
        int bodyW = pageW - marginX * 2;
        int bodyH = pageH - headerH - footerH;
        float scale = bodyW / (float) renderW;
        int sliceSrcH = Math.max(200, (int) Math.floor(bodyH / scale));
        int totalPages = Math.max(1, (int) Math.ceil(renderH / (float) sliceSrcH));

        android.graphics.pdf.PdfDocument doc = new android.graphics.pdf.PdfDocument();
        Paint hp = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (int p = 0; p < totalPages; p++) {
            android.graphics.pdf.PdfDocument.PageInfo info = new android.graphics.pdf.PdfDocument.PageInfo.Builder(pageW, pageH, p + 1).create();
            android.graphics.pdf.PdfDocument.Page page = doc.startPage(info);
            Canvas pc = page.getCanvas();
            pc.drawColor(0xFFFFFFFF);
            // 页眉
            hp.setColor(0xFF14161F);
            hp.setTypeface(Typeface.create("serif", Typeface.BOLD));
            hp.setTextSize(15f);
            hp.setTextAlign(Paint.Align.LEFT);
            pc.drawText("《" + safe + "》 · 诺眠 AI 乐谱", marginX, 28f, hp);
            hp.setColor(0xFF666B7A);
            hp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            hp.setTextSize(9.5f);
            pc.drawText(keyLabel + "  ·  " + timeSigNum + "/" + timeSigDen + "  ·  约 " + bpm + " BPM", marginX, 44f, hp);
            hp.setColor(0xFFE0E3EC);
            pc.drawLine(marginX, 50f, pageW - marginX, 50f, hp);

            int srcTop = p * sliceSrcH;
            int srcBot = Math.min(renderH, srcTop + sliceSrcH);
            int dstH = Math.round((srcBot - srcTop) * scale);
            android.graphics.Rect srcRect = new android.graphics.Rect(0, srcTop, renderW, srcBot);
            android.graphics.Rect dstRect = new android.graphics.Rect(marginX, headerH, marginX + bodyW, headerH + dstH);
            pc.drawBitmap(full, srcRect, dstRect, null);

            // 页脚页码
            hp.setColor(0xFF888D9C);
            hp.setTextSize(9f);
            hp.setTextAlign(Paint.Align.CENTER);
            pc.drawText("第 " + (p + 1) + " / " + totalPages + " 页 · 诺眠 NOMI", pageW / 2f, pageH - 10f, hp);
            doc.finishPage(page);
        }
        full.recycle();

        java.io.File outDir = new java.io.File(c.getExternalFilesDir(android.os.Environment.DIRECTORY_DOCUMENTS), "scores");
        if (!outDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            outDir.mkdirs();
        }
        java.io.File outFile = new java.io.File(outDir, "NOMI-乐谱-" + safe + ".pdf");
        java.io.FileOutputStream fos = new java.io.FileOutputStream(outFile);
        try {
            doc.writeTo(fos);
        } finally {
            fos.close();
            doc.close();
        }
        return outFile;
    }

    /** 导出白底黑字高清乐谱长图 PNG。 */
    public java.io.File exportPng(Context c, String rawTitle) throws Exception {
        String safe = (rawTitle == null || rawTitle.trim().length() == 0 ? "诺眠识谱" : rawTitle.trim())
                .replaceAll("[\\\\/:*?\"<>|]", "_");
        if (safe.length() > 36) {
            safe = safe.substring(0, 36);
        }
        int renderW = 1080;
        boolean oldPrint = this.printMode;
        this.printMode = true;
        measure(MeasureSpec.makeMeasureSpec(renderW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec((int) Math.ceil(totalHeight), MeasureSpec.EXACTLY));
        int renderH = Math.max(400, getMeasuredHeight());
        layout(0, 0, renderW, renderH);
        int headH = 110;
        android.graphics.Bitmap full = android.graphics.Bitmap.createBitmap(renderW, renderH + headH, android.graphics.Bitmap.Config.ARGB_8888);
        Canvas bc = new Canvas(full);
        bc.drawColor(0xFFFFFFFF);
        Paint hp = new Paint(Paint.ANTI_ALIAS_FLAG);
        hp.setColor(0xFF14161F);
        hp.setTypeface(Typeface.create("serif", Typeface.BOLD));
        hp.setTextSize(34f);
        bc.drawText("《" + safe + "》 · 诺眠 AI 乐谱", 36f, 52f, hp);
        hp.setColor(0xFF666B7A);
        hp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        hp.setTextSize(22f);
        bc.drawText(keyLabel + "  ·  " + timeSigNum + "/" + timeSigDen + "  ·  约 " + bpm + " BPM", 36f, 88f, hp);
        bc.save();
        bc.translate(0f, headH);
        draw(bc);
        bc.restore();
        this.printMode = oldPrint;

        java.io.File outDir = new java.io.File(c.getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES), "scores");
        if (!outDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            outDir.mkdirs();
        }
        java.io.File outFile = new java.io.File(outDir, "NOMI-乐谱-" + safe + ".png");
        java.io.FileOutputStream fos = new java.io.FileOutputStream(outFile);
        try {
            full.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, fos);
        } finally {
            fos.close();
            full.recycle();
        }
        return outFile;
    }

    private float dp(float v) {
        return v * density;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        if (w <= 0) {
            w = getResources().getDisplayMetrics().widthPixels - (int) dp(64);
        }
        setMeasuredDimension(w, (int) Math.ceil(totalHeight));
    }

    private float beatsOf(int i) {
        if (i < 0 || i >= durationsMs.length || durationsMs[i] <= 0) {
            return 1f;
        }
        float b = durationsMs[i] / (60000f / bpm);
        return Math.max(0.2f, Math.min(4f, b));
    }

    private String sigOf(int pc) {
        // Is this pitch class already altered by the key signature?
        boolean covered = false;
        if (fifths > 0) {
            for (int k = 0; k < fifths && k < SHARP_PCS.length; k++) {
                if (SHARP_PCS[k] == pc) {
                    covered = true;
                    break;
                }
            }
        } else if (fifths < 0) {
            for (int k = 0; k < -fifths && k < FLAT_PCS.length; k++) {
                if (FLAT_PCS[k] == pc) {
                    covered = true;
                    break;
                }
            }
        }
        boolean natural = pc == 0 || pc == 2 || pc == 4 || pc == 5 || pc == 7 || pc == 9 || pc == 11;
        if (natural || covered) {
            return "";
        }
        return fifths < 0 ? "b" : "#";
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int n = midis.length;
        float w = getWidth();
        if (w <= 0) {
            return;
        }
        float pad = dp(4);
        float contentW = w - pad * 2f;
        int textColor = printMode ? 0xFF14161F : Ui.TEXT;
        int subColor = printMode ? 0xFF5A6070 : Ui.TEXT3;
        int lineColor = printMode ? 0xFFC8CDD8 : Ui.LINE;
        int brand = printMode ? 0xFF2E3A9E : Ui.BRAND;
        if (printMode) {
            canvas.drawColor(0xFFFFFFFF);
        }
        double beatMs = 60000.0 / bpm;
        double rowBeats = (double) BARS_PER_ROW * beatsPerBar;

        // ============================================================ 简谱
        float y = dp(16);
        paint.setStyle(Paint.Style.FILL);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        paint.setTextSize(dp(13));
        paint.setColor(textColor);
        paint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText("简谱（" + keyLabel + "，" + timeSigNum + "/" + timeSigDen + "，速度约 " + bpm + " BPM）", pad, y, paint);

        y += dp(16);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        paint.setTextSize(dp(9.5f));
        paint.setColor(subColor);
        canvas.drawText("每行 2 小节 · 数字 = 音级 · 上/下圆点 = 高/低八度 · # = 升半音 · 下划线 = 八分/十六分 · 短横线 = 延长", pad, y, paint);

        float jpTop = dp(46);
        float jpRowH = dp(54);
        float textLeft = pad + dp(22);
        float innerW = Math.max(dp(120), contentW - dp(30));
        float minJpGap = dp(20);
        int jpRows = rowCount;
        for (int row = 0; row < jpRows; row++) {
            float rowTop = jpTop + row * jpRowH;
            float digitBase = rowTop + dp(30);
            // 小节号
            paint.setStyle(Paint.Style.FILL);
            paint.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
            paint.setTextSize(dp(9f));
            paint.setColor(subColor);
            paint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(String.valueOf(row * BARS_PER_ROW + 1), textLeft - dp(6), digitBase - dp(2), paint);
            // barlines
            paint.setStrokeWidth(dp(1));
            paint.setColor(lineColor);
            paint.setStyle(Paint.Style.STROKE);
            for (int b = 0; b <= BARS_PER_ROW; b++) {
                float bx = textLeft + (float) (b * beatsPerBar / rowBeats) * innerW;
                canvas.drawLine(bx, rowTop + dp(8), bx, rowTop + dp(42), paint);
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setTextAlign(Paint.Align.CENTER);
            float lastCx = -1000f;
            float maxCx = textLeft + innerW - dp(10);
            for (int i = 0; i < n && i < startMs.length; i++) {
                double sb = (startMs[i] - startMs[0]) / beatMs;
                int r = (int) Math.floor(Math.max(0.0, sb) / rowBeats);
                if (r != row) {
                    continue;
                }
                double beatInRow = Math.max(0.0, sb - row * rowBeats);
                if (beatInRow > rowBeats - 0.25) {
                    beatInRow = rowBeats - 0.25;
                }
                float cx = textLeft + dp(10) + (float) (beatInRow / rowBeats) * (innerW - dp(18));
                if (cx < lastCx + minJpGap) {
                    cx = lastCx + minJpGap;
                }
                if (cx > maxCx) {
                    continue;
                }
                lastCx = cx;
                String token = MusicAi.notationOfKey(midis[i], tonicPc, minor);
                boolean sharp = token.startsWith("#");
                int dots = 0;
                char oct = token.charAt(token.length() - 1);
                if (oct == '\'' || oct == ',') {
                    for (int k = token.length() - 1; k >= 0 && token.charAt(k) == oct; k--) {
                        dots++;
                    }
                    dots = Math.min(2, dots);
                }
                char digit = token.charAt(sharp ? 1 : 0);
                if (sharp) {
                    paint.setTextSize(dp(9));
                    paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
                    paint.setColor(brand);
                    canvas.drawText("#", cx - dp(8), digitBase - dp(9), paint);
                }
                paint.setTextSize(dp(17));
                paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
                paint.setColor(textColor);
                canvas.drawText(String.valueOf(digit), cx, digitBase, paint);
                if (oct == '\'') {
                    for (int d = 0; d < dots; d++) {
                        canvas.drawCircle(cx, digitBase - dp(21) - d * dp(5.5f), dp(1.6f), paint);
                    }
                } else if (oct == ',') {
                    for (int d = 0; d < dots; d++) {
                        canvas.drawCircle(cx, digitBase + dp(7) + d * dp(5.5f), dp(1.6f), paint);
                    }
                }
                float beats = beatsOf(i);
                // duration underlines: eighth = 1, sixteenth = 2
                int under = beats <= 0.3f ? 2 : (beats <= 0.6f ? 1 : 0);
                paint.setStrokeWidth(dp(1.1f));
                paint.setColor(textColor);
                for (int u = 0; u < under; u++) {
                    float uy = digitBase + dp(4.5f) + u * dp(3.6f);
                    canvas.drawLine(cx - dp(5.5f), uy, cx + dp(5.5f), uy, paint);
                }
                // augmentation dash(es) for half / dotted-half / whole notes
                if (beats >= 1.4f) {
                    paint.setTextSize(dp(12));
                    paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
                    int dashes = beats >= 3.5f ? 3 : (beats >= 2.8f ? 2 : 1);
                    for (int d = 1; d <= dashes; d++) {
                        canvas.drawText("–", cx + d * dp(10), digitBase - dp(2), paint);
                    }
                }
                // augmentation dot for dotted values (1.5 / 3 / 0.75)
                boolean dotted = (beats > 1.3f && beats < 1.7f) || (beats > 2.8f && beats < 3.2f) || (beats > 0.65f && beats < 0.85f);
                if (dotted) {
                    canvas.drawCircle(cx + dp(10), digitBase - dp(5), dp(1.7f), paint);
                }
            }
            paint.setTextAlign(Paint.Align.LEFT);
        }
        paint.setTextAlign(Paint.Align.LEFT);

        // ============================================================ 五线谱
        float stTitleY = jpTop + jpRows * jpRowH + dp(20);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        paint.setTextSize(dp(13));
        paint.setColor(textColor);
        canvas.drawText("五线谱（高音谱表，" + keyLabel + "，" + timeSigNum + "/" + timeSigDen + "）", pad, stTitleY, paint);

        float stLegendY = stTitleY + dp(15);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        paint.setTextSize(dp(9.5f));
        paint.setColor(subColor);
        canvas.drawText("实心符头 = 四分及更短 · 空心 = 二分/全音符 · 符尾 = 八分/十六分 · 圆点 = 附点 · 调号与临时升降号", pad, stLegendY, paint);

        float stTop = stTitleY + dp(26);
        float stRowH = dp(96);
        float gap = dp(7);
        float halfGap = gap / 2f;
        int stRows = rowCount;
        float sigW = Math.abs(fifths) * dp(6.5f) + dp(12);
        float left = pad + dp(12) + sigW;
        float usable = Math.max(dp(60), w - pad - dp(6) - left);
        float minStGap = dp(18);

        for (int row = 0; row < stRows; row++) {
            float rowTop = stTop + row * stRowH;
            float staffTop = rowTop + dp(26);
            float staffBottom = staffTop + 4 * gap;
            // five staff lines
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(0.9f));
            paint.setColor(lineColor);
            for (int l = 0; l < 5; l++) {
                float ly = staffTop + l * gap;
                canvas.drawLine(pad + dp(4), ly, w - pad, ly, paint);
            }
            // key signature
            paint.setStyle(Paint.Style.FILL);
            paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            paint.setTextSize(dp(10));
            paint.setColor(textColor);
            paint.setTextAlign(Paint.Align.CENTER);
            if (fifths > 0) {
                for (int k = 0; k < fifths && k < SHARP_STEPS.length; k++) {
                    float sx = pad + dp(12) + k * dp(6.5f);
                    float sy = staffBottom - SHARP_STEPS[k] * halfGap + dp(3.5f);
                    canvas.drawText("#", sx, sy, paint);
                }
            } else if (fifths < 0) {
                for (int k = 0; k < -fifths && k < FLAT_STEPS.length; k++) {
                    float sx = pad + dp(12) + k * dp(6.5f);
                    float sy = staffBottom - FLAT_STEPS[k] * halfGap + dp(3.5f);
                    canvas.drawText("b", sx, sy, paint);
                }
            }
            paint.setTextAlign(Paint.Align.LEFT);
            // barlines: 4 bars per row
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1.1f));
            paint.setColor(lineColor);
            for (int b = 0; b <= BARS_PER_ROW; b++) {
                float bx = left + (float) (b * (double) beatsPerBar / rowBeats) * usable;
                canvas.drawLine(bx, staffTop, bx, staffBottom, paint);
            }
            float lastStCx = -1000f;
            float maxStCx = left + usable - dp(8);
            for (int i = 0; i < n && i < startMs.length; i++) {
                double sb = (startMs[i] - startMs[0]) / beatMs;
                int r = (int) Math.floor(Math.max(0.0, sb) / rowBeats);
                if (r != row) {
                    continue;
                }
                double beatInRow = Math.max(0.0, sb - row * rowBeats);
                if (beatInRow > rowBeats - 0.25) {
                    beatInRow = rowBeats - 0.25;
                }
                float cx = left + dp(10) + (float) (beatInRow / rowBeats) * (usable - dp(18));
                if (cx < lastStCx + minStGap) {
                    cx = lastStCx + minStGap;
                }
                if (cx > maxStCx) {
                    continue;
                }
                lastStCx = cx;
                int midi = midis[i];
                int pc = ((midi % 12) + 12) % 12;
                int oct = midi / 12 - 1;
                boolean flatSpelling = fifths < 0;
                int stepOfPc = flatSpelling ? FLAT_STEP_OF_PC[pc] : SHARP_STEP_OF_PC[pc];
                int diat = oct * 7 + stepOfPc;
                int steps = diat - 30; // E4 (bottom line) = 0; each diatonic step = half a gap
                float ny = staffBottom - steps * halfGap;
                float beats = beatsOf(i);

                // ledger lines below / above the staff
                paint.setColor(lineColor);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(1f));
                if (steps <= -2) {
                    for (int s = -2; s >= steps; s -= 2) {
                        float ly = staffBottom - s * halfGap;
                        canvas.drawLine(cx - dp(9), ly, cx + dp(9), ly, paint);
                    }
                } else if (steps >= 10) {
                    for (int s = 10; s <= steps; s += 2) {
                        float ly = staffBottom - s * halfGap;
                        canvas.drawLine(cx - dp(9), ly, cx + dp(9), ly, paint);
                    }
                }
                // accidental (only when not covered by the key signature)
                String sig = sigOf(pc);
                if (sig.length() > 0) {
                    paint.setStyle(Paint.Style.FILL);
                    paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
                    paint.setTextSize(dp(10.5f));
                    paint.setColor(brand);
                    paint.setTextAlign(Paint.Align.CENTER);
                    canvas.drawText(sig, cx - dp(11), ny + dp(3.6f), paint);
                    paint.setTextAlign(Paint.Align.LEFT);
                }
                // note head: open (hollow) for half notes and longer, filled for quarter and shorter
                float rx = dp(4.7f);
                float ry = dp(3.3f);
                boolean hollow = beats >= 1.6f;
                if (hollow) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(dp(1.5f));
                    paint.setColor(textColor);
                } else {
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(textColor);
                }
                canvas.save();
                canvas.rotate(-22f, cx, ny);
                oval.set(cx - rx, ny - ry, cx + rx, ny + ry);
                canvas.drawOval(oval, paint);
                canvas.restore();
                // augmentation dot
                boolean dotted = (beats > 1.3f && beats < 1.7f) || (beats > 2.8f && beats < 3.2f) || (beats > 0.65f && beats < 0.85f);
                if (dotted) {
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(textColor);
                    float dy = (steps % 2 == 0) ? ny - halfGap : ny;
                    canvas.drawCircle(cx + rx + dp(3.2f), dy, dp(1.5f), paint);
                }
                // stem + flags (whole notes have no stem)
                if (beats < 3.4f) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(dp(1.4f));
                    paint.setColor(textColor);
                    boolean stemUp = steps < 4;
                    float sx = stemUp ? cx + rx * 0.85f : cx - rx * 0.85f;
                    float stemLen = 3.1f * gap;
                    float sy = stemUp ? ny - stemLen : ny + stemLen;
                    canvas.drawLine(sx, ny, sx, sy, paint);
                    int flags = beats <= 0.3f ? 2 : (beats <= 0.6f ? 1 : 0);
                    float dir = stemUp ? 1f : -1f;
                    for (int f = 0; f < flags; f++) {
                        float fy = sy + dir * f * dp(3.4f);
                        canvas.drawLine(sx, fy, sx + dp(4.2f), fy + dir * dp(5.0f), paint);
                    }
                }
            }
        }
        paint.setStyle(Paint.Style.FILL);
    }
}
