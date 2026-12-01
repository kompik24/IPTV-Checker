package com.kompik.iptvplayer;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

/** Вписывает единственный дочерний вид (SurfaceView) в рамку с сохранением пропорций видео. */
final class VideoFrame extends ViewGroup {
    private float aspect = 0f;

    VideoFrame(Context context) {
        super(context);
    }

    void setAspect(float value) {
        if (Math.abs(value - aspect) > 0.001f) {
            aspect = value;
            requestLayout();
        }
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        int h = MeasureSpec.getSize(heightSpec);
        setMeasuredDimension(w, h);
        View child = getChildAt(0);
        if (child == null) return;
        int cw = w, ch = h;
        if (aspect > 0f && w > 0 && h > 0) {
            if (w / (float) h > aspect) cw = Math.round(h * aspect);
            else ch = Math.round(w / aspect);
        }
        child.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        View child = getChildAt(0);
        if (child == null) return;
        int cw = child.getMeasuredWidth(), ch = child.getMeasuredHeight();
        int x = ((r - l) - cw) / 2, y = ((b - t) - ch) / 2;
        child.layout(x, y, x + cw, y + ch);
    }
}
