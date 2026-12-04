package com.example.gharpuztranslator;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.animation.LinearInterpolator;

/**
 * Animated watermelon for the Telegram-channel button in Settings (v1.0).
 *
 * Drawn entirely in code (no bitmaps): a watermelon slice that bounces
 * and wobbles, seeds that twinkle, a soft pulsing glow behind it, small
 * sparkles, and every few seconds a little "nudge" (a quick tilt and a
 * pop of the glow) to invite a tap.
 *
 * Cheap: one ValueAnimator drives invalidate(); paths are built once per
 * size. The animation runs only while the view is attached, its window
 * is visible and the view is actually on screen (it pauses when scrolled
 * away or when Settings goes to the background), and it is replaced by
 * a still frame when the system animation scale is 0 ("Remove
 * animations" / reduced motion).
 */
public class MelonView extends View {

    private static final long LOOP_MS = 4800;

    private final Paint rindDark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rindLight = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint flesh = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fleshShine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint seed = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sparkle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path slicePath = new Path();
    private final Path lightPath = new Path();
    private final Path fleshPath = new Path();
    private final Path seedPath = new Path();
    private final RectF oval = new RectF();
    private final Rect visible = new Rect();
    private float[][] seeds = new float[0][];
    private float size;
    private float phase = 0f; // 0..1 over LOOP_MS
    private ValueAnimator animator;
    private boolean onScreen = false;

    private final ViewTreeObserver.OnScrollChangedListener scrollListener = this::updateRunning;

    public MelonView(Context context) {
        super(context);
        init();
    }

    public MelonView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        rindDark.setColor(0xFF1E6B2E);
        rindLight.setColor(0xFFB8E07A);
        flesh.setColor(0xFFF0405A);
        fleshShine.setColor(0x33FFFFFF);
        seed.setColor(0xFF2A1A12);
        sparkle.setColor(Color.WHITE);
        sparkle.setStrokeCap(Paint.Cap.ROUND);
        shadow.setColor(0x33000000);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        size = Math.min(w, h);
        buildPaths();
    }

    /** Slice = half disc (flat side up), built around (0,0). */
    private void buildPaths() {
        float r = size * 0.36f;
        slicePath.reset();
        oval.set(-r, -r, r, r);
        slicePath.moveTo(-r, 0);
        slicePath.arcTo(oval, 180, -180, false);
        slicePath.close();
        float r2 = r * 0.88f;
        lightPath.reset();
        oval.set(-r2, -r2, r2, r2);
        lightPath.moveTo(-r2, 0);
        lightPath.arcTo(oval, 180, -180, false);
        lightPath.close();
        float r3 = r * 0.78f;
        fleshPath.reset();
        oval.set(-r3, -r3, r3, r3);
        fleshPath.moveTo(-r3, 0);
        fleshPath.arcTo(oval, 180, -180, false);
        fleshPath.close();
        // Seeds: small teardrops pointing to the centre of the flat side.
        float s = r * 0.085f;
        seedPath.reset();
        seedPath.moveTo(0, -s * 1.4f);
        seedPath.quadTo(s, 0, 0, s);
        seedPath.quadTo(-s, 0, 0, -s * 1.4f);
        seedPath.close();
        seeds = new float[][]{
                {-0.45f, 0.30f}, {0f, 0.42f}, {0.45f, 0.30f},
                {-0.22f, 0.60f}, {0.22f, 0.60f}, {-0.62f, 0.14f}, {0.62f, 0.14f}};
        for (float[] p : seeds) {
            p[0] *= r3;
            p[1] *= r3;
        }
        glow.setShader(new RadialGradient(0, 0, size * 0.5f,
                new int[]{0x66FF6F8A, 0x22FF6F8A, 0x00FF6F8A},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        sparkle.setStrokeWidth(Math.max(1.5f, size * 0.025f));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (size <= 0) {
            return;
        }
        double t = phase * Math.PI * 2;
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f + size * 0.05f;

        // Nudge: a quick wiggle + glow pop in the last part of the loop.
        float nudge = 0f;
        if (phase > 0.80f) {
            float k = (phase - 0.80f) / 0.20f;
            nudge = (float) (Math.sin(k * Math.PI * 4) * (1 - k));
        }
        float bounce = (float) Math.abs(Math.sin(t * 2)) * size * 0.06f;
        float wobble = (float) Math.sin(t * 2) * 6f + nudge * 14f;
        float squash = 1f + (1f - (float) Math.abs(Math.sin(t * 2))) * 0.04f;
        float glowScale = 0.9f + 0.12f * (float) (0.5 + 0.5 * Math.sin(t * 2))
                + Math.abs(nudge) * 0.25f;

        // Glow
        canvas.save();
        canvas.translate(cx, cy - size * 0.06f);
        canvas.scale(glowScale, glowScale);
        canvas.drawCircle(0, 0, size * 0.5f, glow);
        canvas.restore();

        // Ground shadow shrinks while the slice is up.
        float shW = size * 0.30f * (1f - bounce / (size * 0.2f));
        oval.set(cx - shW, cy + size * 0.33f, cx + shW, cy + size * 0.37f);
        canvas.drawOval(oval, shadow);

        canvas.save();
        canvas.translate(cx, cy - bounce);
        canvas.rotate(wobble);
        canvas.scale(squash, 2f - squash);
        canvas.translate(0, -size * 0.12f);
        canvas.drawPath(slicePath, rindDark);
        canvas.drawPath(lightPath, rindLight);
        canvas.drawPath(fleshPath, flesh);
        // Shine strip along the flat edge.
        float r3 = size * 0.36f * 0.78f;
        oval.set(-r3 * 0.85f, size * 0.01f, r3 * 0.85f, size * 0.05f);
        canvas.drawRoundRect(oval, size * 0.02f, size * 0.02f, fleshShine);
        // Twinkling seeds
        for (int i = 0; i < seeds.length; i++) {
            float tw = (float) (0.55 + 0.45 * Math.sin(t * 3 + i * 1.7));
            seed.setAlpha(Math.round(150 + 105 * tw));
            canvas.save();
            canvas.translate(seeds[i][0], seeds[i][1]);
            float sc = 0.85f + 0.3f * tw;
            canvas.rotate((float) Math.toDegrees(Math.atan2(-seeds[i][0], seeds[i][1])));
            canvas.scale(sc, sc);
            canvas.drawPath(seedPath, seed);
            canvas.restore();
        }
        canvas.restore();

        // Sparkles around the slice, appearing one after another.
        for (int i = 0; i < 3; i++) {
            double p = (phase * 3 + i / 3.0) % 1.0;
            float a = (float) Math.sin(p * Math.PI);
            if (a <= 0.05f) {
                continue;
            }
            float ang = (float) (i * 2.1 + 0.6);
            float rad = size * (0.40f + 0.04f * i);
            float sx = cx + (float) Math.cos(ang) * rad;
            float sy = cy - size * 0.1f - (float) Math.abs(Math.sin(ang)) * rad * 0.8f;
            float len = size * 0.045f * a;
            sparkle.setAlpha(Math.round(230 * a));
            canvas.drawLine(sx - len, sy, sx + len, sy, sparkle);
            canvas.drawLine(sx, sy - len, sx, sy + len, sparkle);
        }
    }

    // ------------------------------------------------------------ animation control

    private static boolean animationsAllowed() {
        return Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled();
    }

    private void updateRunning() {
        boolean show = isAttachedToWindow() && getWindowVisibility() == VISIBLE
                && isShown() && getGlobalVisibleRect(visible);
        onScreen = show;
        if (show && animationsAllowed()) {
            start();
        } else {
            stop();
        }
    }

    private void start() {
        if (animator != null) {
            if (animator.isPaused()) {
                animator.resume();
            }
            return;
        }
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(LOOP_MS);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            phase = (float) a.getAnimatedValue();
            invalidate();
        });
        animator.start();
    }

    private void stop() {
        if (animator != null && animator.isRunning()) {
            animator.pause();
        }
        if (!animationsAllowed()) {
            phase = 0.25f; // a pleasant still frame
            invalidate();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnScrollChangedListener(scrollListener);
        post(this::updateRunning);
    }

    @Override
    protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnScrollChangedListener(scrollListener);
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        updateRunning();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (isAttachedToWindow()) {
            updateRunning();
        }
    }

    public boolean isAnimatingNow() {
        return onScreen && animator != null && animator.isRunning() && !animator.isPaused();
    }
}
