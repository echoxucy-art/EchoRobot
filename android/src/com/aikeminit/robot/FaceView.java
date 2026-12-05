package com.aikeminit.robot;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;

final class FaceView extends View {
    enum Mood { IDLE, BLINK, HAPPY, WINK, CURIOUS, UP, SLEEP, LISTEN, THINK, READY, SURPRISE }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path curve = new Path();
    private Mood mood = Mood.IDLE;
    private long changedAt;
    private float lookX;
    private float gaze;
    private float lift;
    private float openness = 1f;
    private boolean dim;
    private boolean camera;

    FaceView(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void show(Mood value, float direction) {
        mood = value;
        lookX = direction;
        changedAt = SystemClock.uptimeMillis();
        invalidate();
    }

    void setDim(boolean value) {
        dim = value;
        invalidate();
    }

    void setCamera(boolean value) {
        camera = value;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (camera) return;

        canvas.drawColor(0xff080a0a);
        float scale = Math.min(getWidth() / 960f, getHeight() / 540f);
        if (scale <= 0) return;
        canvas.save();
        canvas.translate(getWidth() * 0.5f, getHeight() * 0.49f);
        canvas.scale(scale, scale);

        float age = SystemClock.uptimeMillis() - changedAt;
        float targetOpen = 1f;
        if (mood == Mood.BLINK) targetOpen = 0.07f;
        if (mood == Mood.SLEEP) targetOpen = 0.19f;
        if (mood == Mood.SURPRISE || mood == Mood.UP || mood == Mood.CURIOUS) targetOpen = 1.28f;
        if (mood == Mood.THINK) targetOpen = 0.68f;
        gaze += (lookX * 67 - gaze) * 0.26f;
        float targetLift = mood == Mood.UP ? -62 : mood == Mood.CURIOUS ? -17 : 0;
        lift += (targetLift - lift) * 0.23f;
        openness += (targetOpen - openness) * 0.32f;

        int color = Color.rgb(255, 193, 95);
        if (dim || mood == Mood.SLEEP) color = Color.rgb(170, 103, 39);
        if (mood == Mood.LISTEN) color = Color.rgb(108, 221, 244);
        if (mood == Mood.READY) color = Color.rgb(115, 238, 169);
        paint.setColor(color);

        drawEye(canvas, -144 + gaze, lift, false);
        drawEye(canvas, 144 + gaze, lift, true);
        if (mood == Mood.LISTEN || mood == Mood.THINK) drawListeningDots(canvas, age);
        canvas.restore();

        if (Math.abs(targetOpen - openness) > 0.01f || Math.abs(lookX * 67 - gaze) > 0.6f
                || Math.abs(targetLift - lift) > 0.6f || mood == Mood.LISTEN || mood == Mood.THINK) {
            postInvalidateOnAnimation();
        }
    }

    private void drawEye(Canvas canvas, float x, float y, boolean right) {
        if (mood == Mood.HAPPY) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(17);
            paint.setStrokeCap(Paint.Cap.ROUND);
            curve.reset();
            curve.moveTo(x - 51, y + 19);
            curve.cubicTo(x - 35, y - 35, x + 35, y - 35, x + 51, y + 19);
            canvas.drawPath(curve, paint);
            paint.setStyle(Paint.Style.FILL);
            return;
        }
        float halfHeight = mood == Mood.WINK && right ? 10 : 53 * openness;
        float halfWidth = mood == Mood.UP ? 53 : 62;
        if (mood == Mood.CURIOUS && (right == (lookX > 0))) halfHeight *= 1.15f;
        rect.set(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight);
        float radius = Math.min(35, halfHeight);
        canvas.drawRoundRect(rect, radius, radius, paint);
    }

    private void drawListeningDots(Canvas canvas, float age) {
        int alpha = paint.getAlpha();
        for (int i = 0; i < 3; ++i) {
            float phase = age / 135f - i * 0.95f;
            paint.setAlpha(90 + Math.round((1 + (float) Math.sin(phase)) * 64));
            canvas.drawCircle((i - 1) * 20f, 114, 4, paint);
        }
        paint.setAlpha(alpha);
    }
}
