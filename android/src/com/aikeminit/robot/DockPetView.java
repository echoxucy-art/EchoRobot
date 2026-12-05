package com.aikeminit.robot;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

final class DockPetView extends View {
    enum Pose {
        IDLE(0, 0, 4000, 250, 150, 160, 190, 750),
        WAVE(3, 0, 240, 250, 280, 400),
        JUMP(4, 0, 260, 280, 280, 280, 440),
        FAILED(5, 3, 1200),
        WAIT(6, 0, 3100, 300, 400, 750),
        WORK(7, 1, 1200),
        REVIEW(8, 0, 1200),
        GREET(3, 0, 220, 230, 230, 420),
        CONNECT(0, 0, 1200),
        THINK(7, 1, 1200),
        LOOK_FRONT(9, 2, 1200),
        LOOK_REAR(10, 4, 1200),
        SPEAK(8, 0, 2600, 400),
        NOD(8, 0, 250, 260, 280, 310, 280, 400);

        final int row;
        final int column;
        final int[] durations;
        final int length;

        Pose(int row, int column, int... durations) {
            this.row = row;
            this.column = column;
            this.durations = durations;
            int total = 0;
            for (int duration : durations) total += duration;
            length = total;
        }
    }

    interface SessionSwipe { void move(int direction); }

    private static final int FRAME_WIDTH = 192;
    private static final int FRAME_HEIGHT = 208;
    private static final float[] STARS = {0.12f, 0.19f, 0.23f, 0.41f, 0.28f, 0.13f, 0.43f, 0.25f,
            0.56f, 0.09f, 0.65f, 0.18f, 0.77f, 0.12f, 0.85f, 0.35f, 0.91f, 0.21f, 0.11f, 0.55f};
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Rect source = new Rect();
    private final RectF target = new RectF();
    private final Bitmap atlas;
    private final Bitmap lookingAtlas;
    private final SessionSwipe swipe;
    private Shader sky;
    private Pose pose = Pose.IDLE;
    private Pose gesture;
    private long lastGesture;
    private long started = SystemClock.uptimeMillis();
    private float downX;

    DockPetView(Context context, SessionSwipe swipe) {
        super(context);
        this.swipe = swipe;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inScaled = false;
        atlas = BitmapFactory.decodeResource(getResources(), R.drawable.reverie, options);
        lookingAtlas = BitmapFactory.decodeResource(getResources(), R.drawable.reverie_look, options);
        setContentDescription("爱可小狐狸，轻点打招呼，左右滑动切换会话");
        setClickable(true);
        setFocusable(true);
    }

    void showPose(Pose next) {
        if (pose == next) return;
        pose = next;
        if (gesture == null) started = SystemClock.uptimeMillis();
        invalidate();
    }

    void play(Pose once) {
        long now = SystemClock.uptimeMillis();
        if (gesture != null && once != Pose.GREET && now - lastGesture < 1500) return;
        gesture = once;
        started = lastGesture = now;
        invalidate();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        if (height > 0) sky = new LinearGradient(0, 0, width * .36f, height,
                0xff211a38, 0xff101e31, Shader.TileMode.CLAMP);
    }

    @Override protected void onDraw(Canvas canvas) {
        float width = getWidth(), height = getHeight();
        if (width == 0 || height == 0) return;
        paint.setShader(sky);
        canvas.drawRect(0, 0, width, height, paint);
        paint.setShader(null);
        paint.setColor(0xff70617f);
        for (int index = 0; index < STARS.length; index += 2) {
            float size = Math.max(1, width * (index % 4 == 0 ? .004f : .002f));
            canvas.drawCircle(width * STARS[index], height * STARS[index + 1], size, paint);
        }
        paint.setColor(0xffb59b72);
        float x = width * .82f, y = height * .25f;
        float cross = height * .015f;
        canvas.drawLine(x - cross, y, x + cross, y, paint);
        canvas.drawLine(x, y - cross, x, y + cross, paint);
        paint.setColor(0x66101627);
        float center = width * .45f;
        float ground = Math.min(width * .19f, height * .37f);
        target.set(center - ground, height * .82f, center + ground, height * .91f);
        canvas.drawOval(target, paint);
        if (atlas == null) return;

        long now = SystemClock.uptimeMillis();
        if (gesture != null && now - started >= gesture.length) {
            gesture = null;
            started = now;
        }
        Pose active = gesture == null ? pose : gesture;
        if (active.row >= 9 && lookingAtlas == null) active = Pose.WAIT;
        Bitmap sheet = active.row >= 9 ? lookingAtlas : atlas;
        int row = active.row >= 9 ? active.row - 9 : active.row;
        int offset = (int) ((now - started) % active.length);
        int frame = 0;
        while (offset >= active.durations[frame]) offset -= active.durations[frame++];
        int column = active.column + frame;
        source.set(column * FRAME_WIDTH, row * FRAME_HEIGHT,
                (column + 1) * FRAME_WIDTH, (row + 1) * FRAME_HEIGHT);
        float scale = Math.min(width * .67f / FRAME_WIDTH, height * .75f / FRAME_HEIGHT);
        float w = FRAME_WIDTH * scale, h = FRAME_HEIGHT * scale;
        target.set(center - w / 2, height * .49f - h / 2, center + w / 2, height * .49f + h / 2);
        paint.setColor(0xffffffff);
        canvas.drawBitmap(sheet, source, target, paint);
        if (gesture != null || active.durations.length > 1) {
            postInvalidateDelayed(Math.max(16, active.durations[frame] - offset));
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                return true;
            case MotionEvent.ACTION_UP:
                float delta = event.getX() - downX;
                if (Math.abs(delta) >= 44 * getResources().getDisplayMetrics().density) {
                    swipe.move(delta < 0 ? 1 : -1);
                    return true;
                }
                return performClick();
            default:
                return true;
        }
    }

    @Override public boolean performClick() {
        super.performClick();
        play(Pose.WAVE);
        return true;
    }
}
