package com.nomi.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/**
 * v0.9.3 AI 识谱结果的可视化：
 * <ul>
 *   <li>常见简谱：数字 1–7（C 调，1 = C4）、升号 #、数字上 / 下方圆点表示高 / 低八度、小节线，每行 4 小节 × 4 拍。</li>
 *   <li>常见五线谱：高音谱表五条线、符头、符干、升号、加线（超出五线谱范围的音）与小节线，每行 2 小节。</li>
 * </ul>
 * 识谱不包含节奏识别，符头统一按四分音符等距绘制，只准确表达音高与升降 / 八度。
 */
public final class ScoreView extends View {

    private static final int JP_PER_ROW = 16; // 4 bars × 4 notes
    private static final int ST_PER_ROW = 8;  // 2 bars × 4 notes
    private static final int BEATS_PER_BAR = 4;

    private final int[] midis;
    private final int[] startMs;
    private final float density;
    private final float totalHeight;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();

    public ScoreView(Context c, int[] midis, int[] startMs) {
        super(c);
        this.midis = midis == null ? new int[0] : midis;
        this.startMs = startMs == null ? new int[0] : startMs;
        density = c.getResources().getDisplayMetrics().density;
        int n = this.midis.length;
        int jpRows = Math.max(1, (n + JP_PER_ROW - 1) / JP_PER_ROW);
        int stRows = Math.max(1, (n + ST_PER_ROW - 1) / ST_PER_ROW);
        // Must match the layout constants used in onDraw.
        totalHeight = dp(34) + jpRows * dp(56) + dp(18) + dp(46) + stRows * dp(88) + dp(18);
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

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int n = midis.length;
        float w = getWidth();
        if (w <= 0) {
            return;
        }
        float pad = dp(2);
        float contentW = w - pad * 2f;
        int textColor = Ui.TEXT;
        int subColor = Ui.TEXT3;
        int lineColor = Ui.LINE;
        int brand = Ui.BRAND;

        // ============================================================ 简谱
        float y = dp(16);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        paint.setTextSize(dp(13));
        paint.setColor(textColor);
        canvas.drawText("简谱（C 调，1 = C4）", pad, y, paint);

        y += dp(16);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        paint.setTextSize(dp(10));
        paint.setColor(subColor);
        canvas.drawText("1 2 3 4 5 6 7 = do re mi fa sol la si；数字上方 / 下方圆点 = 高 / 低八度；# = 升半音", pad, y, paint);

        float jpTop = dp(34);
        float jpRowH = dp(56);
        float cellW = contentW / JP_PER_ROW;
        paint.setTextAlign(Paint.Align.CENTER);
        int jpRows = Math.max(1, (n + JP_PER_ROW - 1) / JP_PER_ROW);
        for (int row = 0; row < jpRows; row++) {
            float rowTop = jpTop + row * jpRowH;
            float digitBase = rowTop + dp(30);
            // barlines: start, after every 4 notes, end
            paint.setStrokeWidth(dp(1));
            paint.setColor(lineColor);
            paint.setStyle(Paint.Style.STROKE);
            for (int b = 0; b <= JP_PER_ROW; b += BEATS_PER_BAR) {
                float x = pad + b * cellW;
                canvas.drawLine(x, rowTop + dp(8), x, rowTop + dp(40), paint);
            }
            paint.setStyle(Paint.Style.FILL);
            for (int k = 0; k < JP_PER_ROW; k++) {
                int idx = row * JP_PER_ROW + k;
                if (idx >= n) {
                    break;
                }
                int midi = midis[idx];
                int pc = ((midi % 12) + 12) % 12;
                int oct = midi / 12 - 1;
                int[] digits = {1, 1, 2, 2, 3, 4, 4, 5, 5, 6, 6, 7};
                boolean sharp = pc == 1 || pc == 3 || pc == 6 || pc == 8 || pc == 10;
                float cx = pad + (k + 0.5f) * cellW;
                // accidental (small, upper-left of the digit)
                if (sharp) {
                    paint.setTextSize(dp(9.5f));
                    paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
                    paint.setColor(brand);
                    canvas.drawText("#", cx - dp(7.5f), digitBase - dp(9), paint);
                }
                // digit
                paint.setTextSize(dp(17));
                paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
                paint.setColor(textColor);
                canvas.drawText(String.valueOf(digits[pc]), cx, digitBase, paint);
                // octave dots
                paint.setColor(textColor);
                if (oct >= 5) {
                    int dots = Math.min(2, oct - 4);
                    for (int d = 0; d < dots; d++) {
                        canvas.drawCircle(cx, digitBase - dp(22) - d * dp(6), dp(1.7f), paint);
                    }
                } else if (oct <= 3) {
                    int dots = Math.min(2, 4 - oct);
                    for (int d = 0; d < dots; d++) {
                        canvas.drawCircle(cx, digitBase + dp(7) + d * dp(6), dp(1.7f), paint);
                    }
                }
            }
        }
        paint.setTextAlign(Paint.Align.LEFT);

        // ============================================================ 五线谱
        float stTitleY = jpTop + jpRows * jpRowH + dp(22);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        paint.setTextSize(dp(13));
        paint.setColor(textColor);
        canvas.drawText("五线谱（高音谱表，C 调）", pad, stTitleY, paint);

        float stLegendY = stTitleY + dp(15);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        paint.setTextSize(dp(10));
        paint.setColor(subColor);
        canvas.drawText("符头位置 = 音高；# = 升半音；短横线 = 加线；未识别节奏，按四分音符等距显示", pad, stLegendY, paint);

        float stTop = stTitleY + dp(24);
        float stRowH = dp(88);
        float gap = dp(9);          // distance between staff lines
        float halfGap = gap / 2f;
        int stRows = Math.max(1, (n + ST_PER_ROW - 1) / ST_PER_ROW);
        float stCellW = contentW / ST_PER_ROW;
        // diatonic step within octave for each pitch class (sharp notes share the natural letter below)
        int[] stepOfPc = {0, 0, 1, 1, 2, 3, 3, 4, 4, 5, 5, 6};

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
                canvas.drawLine(pad, ly, w - pad, ly, paint);
            }
            // barlines (each row = 2 bars of 4 notes)
            paint.setStrokeWidth(dp(1.1f));
            for (int b = 0; b <= ST_PER_ROW; b += BEATS_PER_BAR) {
                float x = pad + b * stCellW;
                canvas.drawLine(x, staffTop, x, staffBottom, paint);
            }
            for (int k = 0; k < ST_PER_ROW; k++) {
                int idx = row * ST_PER_ROW + k;
                if (idx >= n) {
                    break;
                }
                int midi = midis[idx];
                int pc = ((midi % 12) + 12) % 12;
                int oct = midi / 12 - 1;
                boolean sharp = pc == 1 || pc == 3 || pc == 6 || pc == 8 || pc == 10;
                int diat = oct * 7 + stepOfPc[pc];
                int steps = diat - 30; // E4 (bottom line) = 0; each step = half a line gap
                float cx = pad + (k + 0.5f) * stCellW;
                float ny = staffBottom - steps * halfGap;

                // ledger lines below / above the staff
                paint.setColor(lineColor);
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
                // sharp sign
                if (sharp) {
                    paint.setStyle(Paint.Style.FILL);
                    paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
                    paint.setTextSize(dp(11));
                    paint.setColor(brand);
                    canvas.drawText("#", cx - dp(15), ny + dp(4), paint);
                }
                // note head (tilted oval)
                float rx = dp(4.8f);
                float ry = dp(3.4f);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(textColor);
                canvas.save();
                canvas.rotate(-22f, cx, ny);
                oval.set(cx - rx, ny - ry, cx + rx, ny + ry);
                canvas.drawOval(oval, paint);
                canvas.restore();
                // stem: notes on / above the middle line point down, lower notes point up
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(1.4f));
                paint.setColor(textColor);
                if (steps >= 4) {
                    float sx = cx - rx * 0.85f;
                    canvas.drawLine(sx, ny, sx, ny + 3.1f * gap, paint);
                } else {
                    float sx = cx + rx * 0.85f;
                    canvas.drawLine(sx, ny, sx, ny - 3.1f * gap, paint);
                }
            }
        }
        paint.setStyle(Paint.Style.FILL);
    }
}
