package com.nomi.app;

import android.content.Context;
import android.widget.TextView;

/** Book cover view with a fixed height/width ratio (default 4:3, like a paperback) for the shelves. */
public final class CoverCell extends TextView {

    private float ratio = 4f / 3f;

    public CoverCell(Context c) {
        super(c);
    }

    public void setRatio(float heightOverWidth) {
        ratio = heightOverWidth;
        requestLayout();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int mode = MeasureSpec.getMode(widthMeasureSpec);
        int w = MeasureSpec.getSize(widthMeasureSpec);
        if (mode == MeasureSpec.UNSPECIFIED || w <= 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            return;
        }
        int h = (int) (w * ratio + 0.5f);
        // Let TextView build its internal layout with the exact cover height so gravity/centering works.
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
    }
}
