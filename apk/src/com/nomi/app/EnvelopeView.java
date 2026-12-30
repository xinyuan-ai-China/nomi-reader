package com.nomi.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.View;

/**
 * v5 屏 20「声线自定义」实时声色包络曲线卡片：
 * 品牌靛蓝（基波） + 琥珀金（谐波/气声暖度）双层半透明柔波，随音高 / 语速 / 温暖度实时形变。
 */
public final class EnvelopeView extends View {

    private final Paint brandLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint goldLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint brandFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint goldFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path brandPath = new Path();
    private final Path goldPath = new Path();

    private float pitch = 1f;
    private float rate = 1f;
    private float warmth = 0.5f;

    public EnvelopeView(Context c) {
        super(c);
        float d = c.getResources().getDisplayMetrics().density;
        brandLine.setStyle(Paint.Style.STROKE);
        brandLine.setColor(Ui.BRAND);
        brandLine.setStrokeWidth(1.8f * d);
        brandLine.setStrokeCap(Paint.Cap.ROUND);
        brandLine.setStrokeJoin(Paint.Join.ROUND);
        goldLine.setStyle(Paint.Style.STROKE);
        goldLine.setColor(Ui.GOLD);
        goldLine.setStrokeWidth(1.5f * d);
        goldLine.setStrokeCap(Paint.Cap.ROUND);
        goldLine.setStrokeJoin(Paint.Join.ROUND);
        brandFill.setStyle(Paint.Style.FILL);
        goldFill.setStyle(Paint.Style.FILL);
        grid.setStyle(Paint.Style.STROKE);
        grid.setColor(Ui.alpha(Ui.LINE, 0.8f));
        grid.setStrokeWidth(Math.max(1f, 0.7f * d));
        dot.setStyle(Paint.Style.FILL);
        dot.setColor(Ui.GOLD);
    }

    public void setParams(float pitch, float rate, float warmth) {
        this.pitch = Math.max(0.5f, Math.min(1.8f, pitch));
        this.rate = Math.max(0.6f, Math.min(1.6f, rate));
        this.warmth = Math.max(0f, Math.min(1f, warmth));
        invalidate();
    }

    public float getPitch() {
        return pitch;
    }

    public float getRate() {
        return rate;
    }

    public float getWarmth() {
        return warmth;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float d = getResources().getDisplayMetrics().density;
        float padX = 12f * d;
        float padY = 12f * d;
        float left = padX;
        float right = w - padX;
        float midY = h / 2f;
        float ampMax = Math.max(8f, h / 2f - padY);
        float span = Math.max(1f, right - left);

        // 背景基线与轻网格
        for (int i = 1; i <= 3; i++) {
            float y = padY + (h - padY * 2f) * i / 4f;
            canvas.drawLine(left, y, right, y, grid);
        }

        // 基波（品牌紫）：频率随语速增大，振幅随音高增大
        float cycles = 2.2f * rate;
        float ampBrand = ampMax * (0.34f + 0.34f * clamp01((pitch - 0.5f) / 1.3f));
        brandPath.reset();
        int steps = 96;
        for (int i = 0; i <= steps; i++) {
            float t = i / (float) steps;
            float x = left + span * t;
            float envelope = 0.55f + 0.45f * (float) Math.sin(Math.PI * t);
            float phase = t * (float) (Math.PI * 2.0) * cycles;
            float y = midY - (float) Math.sin(phase) * ampBrand * envelope;
            if (i == 0) {
                brandPath.moveTo(x, y);
            } else {
                brandPath.lineTo(x, y);
            }
        }
        // 基波下方半透明柔光填充
        brandPath.lineTo(right, midY);
        brandPath.lineTo(left, midY);
        brandPath.close();
        brandFill.setShader(new LinearGradient(left, 0, right, 0,
                Ui.alpha(Ui.BRAND, 0.20f + 0.10f * clamp01((pitch - 0.5f) / 1.3f)),
                Ui.alpha(Ui.BRAND, 0.03f), Shader.TileMode.CLAMP));
        canvas.drawPath(brandPath, brandFill);

        // 基波描边（重新描一条不闭合曲线）
        brandPath.reset();
        for (int i = 0; i <= steps; i++) {
            float t = i / (float) steps;
            float x = left + span * t;
            float envelope = 0.55f + 0.45f * (float) Math.sin(Math.PI * t);
            float phase = t * (float) (Math.PI * 2.0) * cycles;
            float y = midY - (float) Math.sin(phase) * ampBrand * envelope;
            if (i == 0) {
                brandPath.moveTo(x, y);
            } else {
                brandPath.lineTo(x, y);
            }
        }
        canvas.drawPath(brandPath, brandLine);

        // 谐波 / 气声暖度（琥珀金）：温暖度越高，二次谐波越饱满、高频毛刺越柔
        float cycles2 = cycles * 1.85f;
        float ampGold = ampMax * (0.14f + 0.46f * warmth);
        goldPath.reset();
        for (int i = 0; i <= steps; i++) {
            float t = i / (float) steps;
            float x = left + span * t;
            float envelope = 0.5f + 0.5f * (float) Math.sin(Math.PI * t);
            float phase = t * (float) (Math.PI * 2.0) * cycles2 + 0.6f;
            float y = midY - (float) Math.sin(phase) * ampGold * envelope
                    - (float) Math.sin(phase * 0.5f) * ampGold * 0.18f * warmth;
            if (i == 0) {
                goldPath.moveTo(x, y);
            } else {
                goldPath.lineTo(x, y);
            }
        }
        goldPath.lineTo(right, midY);
        goldPath.lineTo(left, midY);
        goldPath.close();
        goldFill.setShader(new LinearGradient(left, 0, right, 0,
                Ui.alpha(Ui.GOLD, 0.18f + 0.14f * warmth), Ui.alpha(Ui.GOLD, 0.02f), Shader.TileMode.CLAMP));
        canvas.drawPath(goldPath, goldFill);

        goldPath.reset();
        for (int i = 0; i <= steps; i++) {
            float t = i / (float) steps;
            float x = left + span * t;
            float envelope = 0.5f + 0.5f * (float) Math.sin(Math.PI * t);
            float phase = t * (float) (Math.PI * 2.0) * cycles2 + 0.6f;
            float y = midY - (float) Math.sin(phase) * ampGold * envelope
                    - (float) Math.sin(phase * 0.5f) * ampGold * 0.18f * warmth;
            if (i == 0) {
                goldPath.moveTo(x, y);
            } else {
                goldPath.lineTo(x, y);
            }
        }
        canvas.drawPath(goldPath, goldLine);

        // 右上角实时参数微标（小光点）
        float dotR = 2.4f * d;
        canvas.drawCircle(right - dotR, padY + dotR, dotR, dot);
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }
}
