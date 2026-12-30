package com.nomi.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * v5 精装书脊封面（b1–b6，指导书 §3.2）：
 * 三段式线性渐变底 + 左侧 0–11dp 精装书脊折痕高光阴影 + 右上角暖月光径向柔光 + 细白内描边。
 * 仅用于无内嵌封面的本地书籍 / 占位封面；真实封面图片仍由 Ui.bookCover 直接加载显示。
 */
public final class BookCoverDrawable extends Drawable {

    private final int[] colors;
    private final float radiusPx;
    private final float density;
    private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint spine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();

    public BookCoverDrawable(Context c, float radiusDp, int[] threeColors) {
        density = c.getResources().getDisplayMetrics().density;
        radiusPx = radiusDp * density;
        colors = threeColors != null && threeColors.length >= 3
                ? new int[]{threeColors[0], threeColors[1], threeColors[2]}
                : Ui.COVER_GRADS[0];
        spine.setStyle(Paint.Style.FILL);
        line.setStyle(Paint.Style.FILL);
        glow.setStyle(Paint.Style.FILL);
        edge.setStyle(Paint.Style.STROKE);
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        rect.set(bounds);
        path.reset();
        path.addRoundRect(rect, radiusPx, radiusPx, Path.Direction.CW);
    }

    @Override
    public void draw(Canvas canvas) {
        float w = rect.width();
        float h = rect.height();
        if (w <= 0 || h <= 0) {
            return;
        }
        // 1) 三段式 155° 渐变底
        body.setShader(new LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
                colors, new float[]{0f, 0.65f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawPath(path, body);
        canvas.save();
        canvas.clipPath(path);
        // 2) 左侧精装书脊折痕：暗部 → 微亮折线 → 高光 → 透明
        float spineW = Math.min(w * 0.24f, 11f * density);
        if (spineW > 0) {
            spine.setShader(new LinearGradient(rect.left, 0, rect.left + spineW, 0,
                    new int[]{0x66000000, 0x33000000, 0x3DFFFFFF, 0x00000000},
                    new float[]{0f, 0.36f, 0.62f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(rect.left, rect.top, rect.left + spineW, rect.bottom, spine);
            // 书脊压痕细线
            line.setColor(0x22FFFFFF);
            float lx = rect.left + spineW * 0.58f;
            canvas.drawRect(lx, rect.top, lx + Math.max(1f, 0.7f * density), rect.bottom, line);
            line.setColor(0x33000000);
            canvas.drawRect(lx + Math.max(1f, 0.8f * density), rect.top, lx + Math.max(1f, 1.4f * density), rect.bottom, line);
        }
        // 3) 右上角暖月光径向柔光
        float gx = rect.left + w * 0.82f;
        float gy = rect.top + h * 0.16f;
        float gr = Math.max(w, h) * 0.62f;
        glow.setShader(new RadialGradient(gx, gy, gr,
                new int[]{0x5CFFF4DA, 0x22FFF4DA, 0x00FFF4DA},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(gx, gy, gr, glow);
        // 4) 顶部微亮边（模拟受光书脊与封面折角）
        line.setShader(new LinearGradient(0, rect.top, 0, rect.top + Math.min(h * 0.28f, 18f * density),
                0x2EFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        canvas.drawRect(rect.left, rect.top, rect.right, rect.top + Math.min(h * 0.28f, 18f * density), line);
        canvas.restore();
        // 5) 细白内描边
        edge.setColor(0x33FFFFFF);
        edge.setStrokeWidth(Math.max(1f, 0.6f * density));
        canvas.drawPath(path, edge);
    }

    @Override
    public void setAlpha(int alpha) {
        body.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        body.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
