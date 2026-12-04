package com.example.gharpuztranslator;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.AttributeSet;
import android.view.View;

/**
 * Draws the active subtitle over the video preview exactly like the
 * burn will look: same font, colours, outline or box, size and
 * position, scaled to the area the video picture really occupies.
 */
public class SubtitleOverlayView extends View {

    private final TextPaint fill = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint stroke = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private SubStyle style = new SubStyle();
    private Typeface typeface = Typeface.DEFAULT;
    private String text = "";
    private int videoW = 16;
    private int videoH = 9;
    private StaticLayout layout;
    private StaticLayout strokeLayout;
    private int layoutWidth = -1;

    public SubtitleOverlayView(Context context) {
        super(context);
        init();
    }

    public SubtitleOverlayView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        boxPaint.setStyle(Paint.Style.FILL);
        setWillNotDraw(false);
    }

    public void setStyle(SubStyle style, Typeface typeface) {
        this.style = style == null ? new SubStyle() : style;
        this.typeface = typeface == null ? Typeface.DEFAULT : typeface;
        invalidateLayout();
    }

    public void setVideoSize(int w, int h) {
        if (w > 0 && h > 0 && (w != videoW || h != videoH)) {
            videoW = w;
            videoH = h;
            invalidateLayout();
        }
    }

    public void setText(String value) {
        String t = value == null ? "" : value;
        if (!t.equals(text)) {
            text = t;
            invalidateLayout();
        }
    }

    public String getText() {
        return text;
    }

    private void invalidateLayout() {
        layout = null;
        strokeLayout = null;
        invalidate();
    }

    /** The rectangle the video picture occupies inside this view. */
    private void contentRect(RectF out) {
        float vw = getWidth();
        float vh = getHeight();
        float scale = Math.min(vw / videoW, vh / videoH);
        float w = videoW * scale;
        float h = videoH * scale;
        out.set((vw - w) / 2f, (vh - h) / 2f, (vw + w) / 2f, (vh + h) / 2f);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        invalidateLayout();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (text.trim().isEmpty() || getWidth() <= 0 || getHeight() <= 0) {
            return;
        }
        RectF area = new RectF();
        contentRect(area);
        float unit = area.height() / 720f; // style sizes are in 720p units
        int width = (int) Math.max(10, area.width() - 60 * unit);
        if (layout == null || layoutWidth != width) {
            float size = Math.max(6f, style.sizePx * unit);
            fill.setTypeface(Typeface.create(typeface, style.bold ? Typeface.BOLD : Typeface.NORMAL));
            fill.setTextSize(size);
            fill.setColor(style.textColor);
            if (style.shadow && !style.boxEnabled) {
                fill.setShadowLayer(Math.max(1f, 2 * unit), unit, unit, 0x99000000);
            } else {
                fill.clearShadowLayer();
            }
            stroke.setTypeface(fill.getTypeface());
            stroke.setTextSize(size);
            stroke.setColor(style.outlineColor);
            stroke.setStrokeWidth(Math.max(0f, style.outlineWidth * 2f * unit));
            layout = make(fill, width);
            strokeLayout = make(stroke, width);
            layoutWidth = width;
        }
        float margin = style.marginV * unit;
        float h = layout.getHeight();
        float top;
        if (style.position == SubStyle.POS_TOP) {
            top = area.top + margin;
        } else if (style.position == SubStyle.POS_MIDDLE) {
            top = area.centerY() - h / 2f;
        } else {
            top = area.bottom - margin - h;
        }
        float left = area.left + (area.width() - width) / 2f;
        int save = canvas.save();
        canvas.clipRect(area);
        canvas.translate(left, top);
        if (style.boxEnabled) {
            boxPaint.setColor(style.boxColor);
            float pad = Math.max(2f, Math.max(2f, style.outlineWidth) * unit * 2f);
            for (int i = 0; i < layout.getLineCount(); i++) {
                box.set(layout.getLineLeft(i) - pad, layout.getLineTop(i) - pad / 2f,
                        layout.getLineRight(i) + pad, layout.getLineBottom(i) + pad / 2f);
                canvas.drawRect(box, boxPaint);
            }
        } else if (style.outlineWidth > 0 && Color.alpha(style.outlineColor) > 0) {
            strokeLayout.draw(canvas);
        }
        layout.draw(canvas);
        canvas.restoreToCount(save);
    }

    private StaticLayout make(TextPaint paint, int width) {
        return StaticLayout.Builder.obtain(text, 0, text.length(), paint, width)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .build();
    }
}
