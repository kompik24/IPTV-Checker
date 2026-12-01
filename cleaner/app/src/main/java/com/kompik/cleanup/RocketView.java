package com.kompik.cleanup;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;

/** Ракета, нарисованная кодом (без картинок): стоит на старте, по команде взлетает и появляется снова. */
final class RocketView extends View {
    private static final long FLIGHT_MS = 1400;
    private static final float TOTAL = 1.4f;   // 0..1 — полёт, 1..1.4 — новая ракета «проявляется»

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private long launchedAt = 0;

    RocketView(Context context) {
        super(context);
    }

    void launch() {
        launchedAt = SystemClock.uptimeMillis();
        invalidate();
    }

    private void fill(int color, int alpha) {
        paint.setColor(color);
        paint.setAlpha(alpha * Color.alpha(color) / 255);
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        float unit = Math.min(w, h) / 10f;      // вся ракета рисуется в долях этой единицы
        float cx = w / 2f;
        float padY = h * 0.78f;                 // линия «земли» под ракетой

        float t = 0f;
        boolean flying = false;
        if (launchedAt != 0) {
            t = (SystemClock.uptimeMillis() - launchedAt) / (float) FLIGHT_MS;
            if (t >= TOTAL) launchedAt = 0;
            else flying = true;
        }
        float rise = 0f;
        int alpha = 255;
        if (launchedAt != 0 && t <= 1f) rise = t * t * h * 0.95f;
        else if (launchedAt != 0) alpha = (int) ((t - 1f) / (TOTAL - 1f) * 255);
        float bottom = padY - rise;             // нижний край корпуса

        // дым у старта
        if (launchedAt != 0) {
            float k = Math.min(t, 1.2f);
            for (int i = 0; i < 6; i++) {
                float side = (i % 2 == 0 ? -1 : 1) * (0.6f + i * 0.45f) * unit * k;
                float r = unit * (0.5f + 0.35f * i) * (0.4f + k);
                int a = (int) (170 * Math.max(0f, 1.3f - k));
                fill(0xFFB8C0CC, a);
                c.drawCircle(cx + side, padY + unit * 0.3f - i * unit * 0.1f, r, paint);
            }
        }

        // пламя
        if (launchedAt != 0 && t <= 1f) {
            float flick = 1f + 0.25f * (float) Math.sin(SystemClock.uptimeMillis() / 35.0);
            float len = unit * (2.5f + 3f * t) * flick;
            path.reset();
            path.moveTo(cx - unit * 0.9f, bottom);
            path.lineTo(cx + unit * 0.9f, bottom);
            path.lineTo(cx, bottom + len);
            path.close();
            fill(0xFFFF8A24, 255);
            c.drawPath(path, paint);
            path.reset();
            path.moveTo(cx - unit * 0.5f, bottom);
            path.lineTo(cx + unit * 0.5f, bottom);
            path.lineTo(cx, bottom + len * 0.6f);
            path.close();
            fill(0xFFFFD25A, 255);
            c.drawPath(path, paint);
        }

        float bodyW = unit * 1.8f, bodyH = unit * 4.4f, noseH = unit * 2.2f;
        float bodyTop = bottom - bodyH;

        // стабилизаторы
        fill(0xFFFF8A24, alpha);
        path.reset();
        path.moveTo(cx - bodyW, bottom - unit * 2.4f);
        path.lineTo(cx - bodyW - unit * 1.4f, bottom + unit * 0.6f);
        path.lineTo(cx - bodyW, bottom);
        path.close();
        c.drawPath(path, paint);
        path.reset();
        path.moveTo(cx + bodyW, bottom - unit * 2.4f);
        path.lineTo(cx + bodyW + unit * 1.4f, bottom + unit * 0.6f);
        path.lineTo(cx + bodyW, bottom);
        path.close();
        c.drawPath(path, paint);

        // корпус
        fill(0xFFE9EDF2, alpha);
        rect.set(cx - bodyW, bodyTop, cx + bodyW, bottom);
        c.drawRect(rect, paint);
        // нос
        fill(0xFFFF8A24, alpha);
        path.reset();
        path.moveTo(cx - bodyW, bodyTop);
        path.lineTo(cx, bodyTop - noseH);
        path.lineTo(cx + bodyW, bodyTop);
        path.close();
        c.drawPath(path, paint);
        // иллюминатор
        fill(0xFF4AA8FF, alpha);
        c.drawCircle(cx, bodyTop + bodyH * 0.35f, unit * 0.75f, paint);
        fill(0xFF1B2230, alpha);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(unit * 0.2f);
        c.drawCircle(cx, bodyTop + bodyH * 0.35f, unit * 0.75f, paint);
        paint.setStyle(Paint.Style.FILL);

        // стартовая площадка
        fill(0xFF2A323D, 255);
        rect.set(cx - unit * 3.2f, padY + unit * 0.7f, cx + unit * 3.2f, padY + unit * 1.1f);
        c.drawRect(rect, paint);

        if (flying) postInvalidateDelayed(16);
    }
}
