package com.example.reminders;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/**
 * A small Canvas-drawn glyph (v0.6).
 *
 * No emoji, no unicode symbols, no drawables: every icon is drawn
 * with Paint paths / circles / lines, so it can never render as
 * tofu or an emoji on any device. The glyph is drawn in the view's
 * own colour via setColor(); stroke width is ~2dp.
 *
 * Used by the popup card's round icon buttons, the tab bar, and the
 * voice (mic) button — one icon language everywhere.
 */
public class GlyphView extends View {
    public static final int CHECK = 0;
    public static final int TARGET = 1;    // Doing / focus
    public static final int CLOCK = 2;     // Snooze
    public static final int PENCIL = 3;    // Edit
    public static final int MIC = 4;       // Voice
    public static final int LIST = 5;      // Lists tab
    public static final int CALENDAR = 6;  // Calendar tab
    public static final int PROFILE = 7;   // Profile tab
    public static final int PLAY = 8;      // Voice-note playback (v0.6.1)
    public static final int STOP = 9;      // Stop playback (v0.6.1)
    public static final int INBOX = 10;    // Potential tab (v0.5 M4)

    private int glyph = CHECK;
    private int color = UiKit.INK;
    private final Paint paint = new Paint();

    public GlyphView(Context context) {
        super(context);
        init();
    }

    public GlyphView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        paint.setAntiAlias(true);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    public void setGlyph(int glyph) {
        this.glyph = glyph;
        invalidate();
    }

    public void setColor(int color) {
        this.color = color;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int def = UiKit.dp(getContext(), 24);
        int w = resolveSize(def, widthSpec);
        int h = resolveSize(def, heightSpec);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float s = Math.min(w, h);
        float cx = w / 2f;
        float cy = h / 2f;
        paint.setColor(color);
        paint.setStrokeWidth(Math.max(1.5f, s * 0.085f)); // ~2dp at 24dp
        float u = s / 100f; // 0..100 unit space, centred
        float ox = cx - 50f * u;
        float oy = cy - 50f * u;

        switch (glyph) {
            case CHECK: {
                // Tick: (25,52) -> (42,70) -> (78,30).
                canvas.drawLine(ox + 25 * u, oy + 52 * u,
                        ox + 42 * u, oy + 70 * u, paint);
                canvas.drawLine(ox + 42 * u, oy + 70 * u,
                        ox + 78 * u, oy + 30 * u, paint);
                break;
            }
            case TARGET: {
                // Two concentric circles + centre dot.
                canvas.drawCircle(cx, cy, 36 * u, paint);
                canvas.drawCircle(cx, cy, 17 * u, paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy, 5 * u, paint);
                paint.setStyle(Paint.Style.STROKE);
                break;
            }
            case CLOCK: {
                canvas.drawCircle(cx, cy, 36 * u, paint);
                canvas.drawLine(cx, cy, cx, cy - 20 * u, paint);
                canvas.drawLine(cx, cy, cx + 15 * u, cy + 9 * u, paint);
                break;
            }
            case PENCIL: {
                // Diagonal pencil body with a pointed tip (lower left)
                // and a flat eraser end (upper right).
                android.graphics.Path p = new android.graphics.Path();
                p.moveTo(ox + 28 * u, oy + 72 * u);
                p.lineTo(ox + 64 * u, oy + 36 * u);
                p.lineTo(ox + 72 * u, oy + 44 * u);
                p.lineTo(ox + 36 * u, oy + 80 * u);
                p.close();
                canvas.drawPath(p, paint);
                // Tip: the point at the lower-left corner.
                canvas.drawLine(ox + 28 * u, oy + 72 * u,
                        ox + 36 * u, oy + 80 * u, paint);
                // Eraser line near the top end.
                canvas.drawLine(ox + 60 * u, oy + 40 * u,
                        ox + 68 * u, oy + 48 * u, paint);
                break;
            }
            case MIC: {
                // Capsule head.
                android.graphics.RectF head = new android.graphics.RectF(
                        ox + 36 * u, oy + 14 * u, ox + 64 * u, oy + 56 * u);
                canvas.drawRoundRect(head, 14 * u, 14 * u, paint);
                // Arc cradle under the head.
                android.graphics.RectF cradle = new android.graphics.RectF(
                        ox + 30 * u, oy + 44 * u, ox + 70 * u, oy + 76 * u);
                canvas.drawArc(cradle, 20, 140, false, paint);
                // Stand + base.
                canvas.drawLine(cx, oy + 72 * u, cx, oy + 86 * u, paint);
                canvas.drawLine(ox + 38 * u, oy + 86 * u,
                        ox + 62 * u, oy + 86 * u, paint);
                break;
            }
            case LIST: {
                // Three dots + three lines.
                float[] ys = {28, 50, 72};
                paint.setStyle(Paint.Style.FILL);
                for (float y : ys) {
                    canvas.drawCircle(ox + 28 * u, oy + y * u, 4 * u, paint);
                }
                paint.setStyle(Paint.Style.STROKE);
                for (float y : ys) {
                    canvas.drawLine(ox + 42 * u, oy + y * u,
                            ox + 76 * u, oy + y * u, paint);
                }
                break;
            }
            case CALENDAR: {
                android.graphics.RectF body = new android.graphics.RectF(
                        ox + 22 * u, oy + 28 * u, ox + 78 * u, oy + 80 * u);
                canvas.drawRoundRect(body, 6 * u, 6 * u, paint);
                // Top bar.
                canvas.drawLine(ox + 22 * u, oy + 42 * u,
                        ox + 78 * u, oy + 42 * u, paint);
                // Two tabs.
                canvas.drawLine(ox + 36 * u, oy + 20 * u,
                        ox + 36 * u, oy + 34 * u, paint);
                canvas.drawLine(ox + 64 * u, oy + 20 * u,
                        ox + 64 * u, oy + 34 * u, paint);
                break;
            }
            case PROFILE: {
                // Head circle + shoulders arc.
                canvas.drawCircle(cx, oy + 36 * u, 14 * u, paint);
                android.graphics.RectF shoulders = new android.graphics.RectF(
                        ox + 24 * u, oy + 56 * u, ox + 76 * u, oy + 96 * u);
                canvas.drawArc(shoulders, 180, 180, false, paint);
                break;
            }
            case PLAY: {
                // Filled right-pointing triangle.
                android.graphics.Path p = new android.graphics.Path();
                p.moveTo(ox + 34 * u, oy + 24 * u);
                p.lineTo(ox + 34 * u, oy + 76 * u);
                p.lineTo(ox + 72 * u, oy + 50 * u);
                p.close();
                paint.setStyle(Paint.Style.FILL);
                canvas.drawPath(p, paint);
                paint.setStyle(Paint.Style.STROKE);
                break;
            }
            case STOP: {
                // Filled square.
                paint.setStyle(Paint.Style.FILL);
                canvas.drawRect(ox + 28 * u, oy + 28 * u,
                        ox + 72 * u, oy + 72 * u, paint);
                paint.setStyle(Paint.Style.STROKE);
                break;
            }
            case INBOX: {
                // Open tray: box with a front flap + down arrow.
                android.graphics.RectF tray = new android.graphics.RectF(
                        ox + 20 * u, oy + 38 * u, ox + 80 * u, oy + 78 * u);
                canvas.drawRoundRect(tray, 4 * u, 4 * u, paint);
                canvas.drawLine(ox + 20 * u, oy + 52 * u,
                        ox + 80 * u, oy + 52 * u, paint);
                canvas.drawLine(cx, oy + 22 * u, cx, oy + 40 * u, paint);
                canvas.drawLine(cx - 9 * u, oy + 33 * u, cx, oy + 42 * u, paint);
                canvas.drawLine(cx + 9 * u, oy + 33 * u, cx, oy + 42 * u, paint);
                break;
            }
            default:
                break;
        }
    }
}
