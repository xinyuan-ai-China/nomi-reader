package com.nomi.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * v5 屏 05 资产空态插画：原创双色矢量「弯月与展开书卷」（brand + gold + 星月光晕）。
 * 纯 Canvas 绘制，随双主题 token 自动换色；不使用位图，不重绘 App Logo。
 */
public final class EmptyShelfView extends View {

    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint goldFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint goldStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint brandFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint brandStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path moon = new Path();
    private final Path book = new Path();
    private final Path spine = new Path();
    private final RectF rect = new RectF();

    public EmptyShelfView(Context c) {
        super(c);
        halo.setStyle(Paint.Style.FILL);
        halo.setColor(Ui.alpha(Ui.BRAND, 0.06f));
        goldFill.setStyle(Paint.Style.FILL);
        goldFill.setColor(Ui.alpha(Ui.GOLD, 0.28f));
        goldStroke.setStyle(Paint.Style.STROKE);
        goldStroke.setColor(Ui.GOLD);
        goldStroke.setStrokeWidth(dp(c, 1.6f));
        goldStroke.setStrokeJoin(Paint.Join.ROUND);
        goldStroke.setStrokeCap(Paint.Cap.ROUND);
        brandFill.setStyle(Paint.Style.FILL);
        brandFill.setColor(Ui.alpha(Ui.BRAND, 0.16f));
        brandStroke.setStyle(Paint.Style.STROKE);
        brandStroke.setColor(Ui.BRAND);
        brandStroke.setStrokeWidth(dp(c, 1.6f));
        brandStroke.setStrokeJoin(Paint.Join.ROUND);
        brandStroke.setStrokeCap(Paint.Cap.ROUND);
    }

    private float dp(Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        // 以 78×66 设计稿为基准等比缩放并居中
        float sx = w / 78f;
        float sy = h / 66f;
        float s = Math.min(sx, sy);
        canvas.save();
        canvas.translate((w - 78f * s) / 2f, (h - 66f * s) / 2f);
        canvas.scale(s, s);

        // 1) 品牌紫柔和光晕
        canvas.drawCircle(39f, 33f, 29f, halo);

        // 2) 弯月（琥珀金半透明填充 + 描边）
        moon.reset();
        moon.moveTo(47f, 15f);
        moon.cubicTo(39.2f, 15f, 33f, 21.2f, 33f, 29f);
        moon.cubicTo(33f, 35.6f, 37.4f, 41.2f, 43.4f, 43f);
        moon.cubicTo(36.8f, 43.6f, 31.2f, 38.1f, 31.2f, 31.4f);
        moon.cubicTo(31.2f, 23f, 38.6f, 15f, 47f, 15f);
        moon.close();
        canvas.drawPath(moon, goldFill);
        moon.reset();
        moon.moveTo(47f, 15f);
        moon.cubicTo(39.2f, 15f, 33f, 21.2f, 33f, 29f);
        moon.cubicTo(33f, 35.6f, 37.4f, 41.2f, 43.4f, 43f);
        moon.cubicTo(50.4f, 41.4f, 55.8f, 36.2f, 57.6f, 29.4f);
        moon.cubicTo(55.8f, 31.8f, 52.4f, 33f, 48.8f, 32.4f);
        moon.cubicTo(44.2f, 31.6f, 41f, 27.4f, 41f, 22.8f);
        moon.cubicTo(41f, 19.8f, 43.2f, 17.2f, 47f, 15f);
        moon.close();
        canvas.drawPath(moon, goldStroke);

        // 3) 展开书卷（品牌紫半透明填充 + 描边）
        book.reset();
        book.moveTo(18f, 45f);
        book.cubicTo(25f, 43f, 32f, 44f, 39f, 48f);
        book.cubicTo(46f, 44f, 53f, 43f, 60f, 45f);
        book.lineTo(60f, 56f);
        book.cubicTo(53f, 54f, 46f, 55f, 39f, 59f);
        book.cubicTo(32f, 55f, 25f, 54f, 18f, 56f);
        book.close();
        canvas.drawPath(book, brandFill);
        canvas.drawPath(book, brandStroke);

        // 4) 书卷中缝
        spine.reset();
        spine.moveTo(39f, 48f);
        spine.lineTo(39f, 59f);
        canvas.drawPath(spine, brandStroke);

        // 5) 星月点缀
        Paint dot = goldStroke;
        canvas.drawCircle(24f, 23f, 1.8f, dot);
        canvas.drawCircle(58f, 21f, 1.3f, brandStroke);
        canvas.restore();
    }
}
