package com.openultron.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * The glowing Ultron orb. It breathes when idle, pulses with your voice while listening,
 * and changes colour with what Ultron is doing.
 */
public class OrbView extends View {

    public static final int IDLE = 0;
    public static final int LISTENING = 1;
    public static final int BUSY = 2;
    public static final int SPEAKING = 3;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private ValueAnimator anim;
    private float phase = 0f;
    private float level = 0f;
    private int state = IDLE;

    public OrbView(Context ctx) {
        super(ctx);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(3f * ctx.getResources().getDisplayMetrics().density);
    }

    public void setState(int s) {
        state = s;
        invalidate();
    }

    public void setLevel(float l) {
        if (l > level) {
            level = Math.min(1f, l);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(2400);
        anim.setRepeatCount(ValueAnimator.INFINITE);
        anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(a -> {
            phase = (Float) a.getAnimatedValue();
            level *= 0.94f;
            invalidate();
        });
        anim.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (anim != null) {
            anim.cancel();
        }
        super.onDetachedFromWindow();
    }

    private int color() {
        switch (state) {
            case LISTENING:
                return Color.parseColor("#FF3D71");
            case BUSY:
                return Color.parseColor("#FFC107");
            case SPEAKING:
                return Color.parseColor("#00E676");
            default:
                return Color.parseColor("#00E5FF");
        }
    }

    private static int alpha(int c, int a) {
        return Color.argb(Math.max(0, Math.min(255, a)), Color.red(c), Color.green(c), Color.blue(c));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float base = Math.min(getWidth(), getHeight()) / 2f * 0.5f;
        double ang = phase * 2.0 * Math.PI;
        float speed = state == SPEAKING ? 3f : 1f;
        float pulse = 1f + 0.06f * (float) Math.sin(ang * speed) + level * 0.3f;
        int c = color();
        float r = base * pulse;

        paint.setShader(new RadialGradient(cx, cy, r * 2f,
                new int[]{alpha(c, 150), alpha(c, 0)}, null, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, r * 2f, paint);

        paint.setShader(new RadialGradient(cx - r * 0.3f, cy - r * 0.3f, r * 1.3f,
                new int[]{Color.WHITE, c, alpha(c, 200)}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, r, paint);
        paint.setShader(null);

        for (int k = 0; k < 3; k++) {
            float t = (phase * speed + k / 3f) % 1f;
            ring.setColor(alpha(c, (int) (140 * (1f - t))));
            canvas.drawCircle(cx, cy, r * (1f + 0.9f * t), ring);
        }
    }
}
