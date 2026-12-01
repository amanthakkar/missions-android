package com.example.reminders;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.TextPaint;
import android.util.AttributeSet;
import android.widget.TextView;

/**
 * Text with a hard outline stroke behind the fill (v0.5 M3, audit
 * gaps 1 + 8): the mockup's GTA overlays are "display font ~47 px,
 * yellow #ffc21f with black stroke/shadow". The stroke is drawn by
 * rendering the text twice — once stroked, once filled — which is
 * the standard way to outline text without a custom font engine.
 *
 * With no stroke set it behaves exactly like a plain TextView.
 */
public class StrokeTextView extends TextView {
    private float strokeWidthPx = 0;
    private int strokeColor = 0xFF000000;

    public StrokeTextView(Context context) {
        super(context);
    }

    public StrokeTextView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    /** Outline width in pixels + colour. 0 disables the stroke. */
    public void setStroke(float widthPx, int color) {
        strokeWidthPx = widthPx;
        strokeColor = color;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (strokeWidthPx > 0) {
            TextPaint p = getPaint();
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(strokeWidthPx);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setColor(strokeColor);
            super.onDraw(canvas);
            p.setStyle(Paint.Style.FILL);
            p.setColor(getCurrentTextColor());
            super.onDraw(canvas);
        } else {
            super.onDraw(canvas);
        }
    }
}
