package com.nomi.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;

/**
 * v5 液态玻璃材质（仅用于：底部悬浮 Tab、悬浮迷你播放条、播放页控制舱、详情/阅读悬浮条）。
 * - Android API >= 31：半透明液态玻璃渐变 + 顶部 1dp 镜面高光 + 0.5dp 外发丝描边（由宿主设置柔阴影 elevation）；
 * - Android API < 31：优雅降级为 94% 不透明 card 底 + 顶部 1dp 高光边 + 发丝边，绝不呈现浑浊灰底；
 * - 普通内容卡片禁止使用本 Drawable。
 */
public final class GlassDrawable extends Drawable {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hi = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private final float radiusPx;
    private final float density;
    private final int c1;
    private final int c2;
    private final int edgeColor;
    private final int highlightColor;

    public GlassDrawable(Context c, float radiusDp) {
        density = c.getResources().getDisplayMetrics().density;
        radiusPx = radiusDp * density;
        boolean night = Ui.isNight();
        if (Build.VERSION.SDK_INT >= 31) {
            c1 = Ui.GLASS_1;
            c2 = Ui.GLASS_2;
            edgeColor = Ui.GLASS_EDGE;
            highlightColor = Ui.GLASS_HI;
        } else {
            // API < 31：94% 不透明 card 底（保留主题色温，避免半透明叠加后发灰）
            int a = 0xF0;
            if (night) {
                c1 = (a << 24) | 0x141726;
                c2 = (a << 24) | 0x101321;
            } else {
                c1 = (a << 24) | 0xFFFDF9;
                c2 = (a << 24) | 0xF4EFE4;
            }
            edgeColor = Ui.GLASS_EDGE;
            highlightColor = night ? 0x30FFFFFF : 0xCCFFFFFF;
        }
        fill.setStyle(Paint.Style.FILL);
        edge.setStyle(Paint.Style.STROKE);
        hi.setStyle(Paint.Style.FILL);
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
        if (rect.width() <= 0 || rect.height() <= 0) {
            return;
        }
        fill.setShader(new LinearGradient(0, rect.top, 0, rect.bottom, c1, c2, Shader.TileMode.CLAMP));
        canvas.drawPath(path, fill);
        // 顶部 1dp 镜像高光：裁剪在圆角路径内
        canvas.save();
        canvas.clipPath(path);
        hi.setColor(highlightColor);
        float h = Math.max(1f, density * 1.0f);
        canvas.drawRect(rect.left, rect.top, rect.right, rect.top + h, hi);
        canvas.restore();
        // 0.5dp 外发丝描边
        edge.setColor(edgeColor);
        edge.setStrokeWidth(Math.max(1f, density * 0.5f));
        canvas.drawPath(path, edge);
    }

    @Override
    public void setAlpha(int alpha) {
        fill.setAlpha(alpha);
        edge.setAlpha(alpha);
        hi.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        fill.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
