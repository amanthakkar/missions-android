package com.example.reminders;

import android.animation.ValueAnimator;
import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

/**
 * A list-row wrapper that adds Any.do-style swipe gestures (v0.6).
 *
 * Child 0 is the reveal layer (the action shown while swiping:
 * green Done on the left, blue Snooze on the right). Child 1 is the
 * row itself, which translates horizontally over it.
 *
 * The gesture is only claimed once horizontal displacement exceeds
 * the touch slop AND exceeds vertical displacement, so it never
 * fights the ScrollView's vertical scroll. On release past ~40% of
 * the row width the swipe commits; otherwise the row springs back.
 * Tap and long-press still work — a tap never reaches the slop, so
 * it is never intercepted.
 */
public class SwipeRowLayout extends FrameLayout {

    public interface OnSwipeListener {
        void onSwipeRight(); // Done
        void onSwipeLeft();  // Snooze
    }

    private static final float COMMIT_FRACTION = 0.4f;

    private final int touchSlop;
    private float downX;
    private float downY;
    private boolean dragging;
    private OnSwipeListener listener;
    private View revealLayer;

    public SwipeRowLayout(Context context) {
        super(context);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
    }

    public void setOnSwipeListener(OnSwipeListener listener) {
        this.listener = listener;
    }

    public void setRevealLayer(View revealLayer) {
        this.revealLayer = revealLayer;
    }

    /** Foreground row view (child 1). */
    private View rowView() {
        return getChildCount() > 1 ? getChildAt(1) : null;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                dragging = false;
                return false;
            case MotionEvent.ACTION_MOVE: {
                if (dragging) return true;
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)) {
                    dragging = true;
                    // Keep the ScrollView from stealing the gesture back.
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    return true;
                }
                return false;
            }
            default:
                return false;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        View row = rowView();
        if (row == null) return super.onTouchEvent(ev);
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_MOVE: {
                if (!dragging) return false;
                float dx = ev.getX() - downX;
                row.setTranslationX(dx);
                updateReveal(dx);
                return true;
            }
            case MotionEvent.ACTION_UP: {
                if (!dragging) return false;
                dragging = false;
                float dx = ev.getX() - downX;
                float width = getWidth();
                if (width > 0 && Math.abs(dx) > width * COMMIT_FRACTION) {
                    // Commit: slide the row off, then fire the action.
                    // The action rebuilds the list, so no spring-back
                    // is needed — the row is gone on the next frame.
                    final boolean right = dx > 0;
                    row.animate().translationX(right ? width : -width)
                            .setDuration(120)
                            .withEndAction(new Runnable() {
                                @Override public void run() {
                                    if (listener == null) return;
                                    if (right) listener.onSwipeRight();
                                    else listener.onSwipeLeft();
                                }
                            }).start();
                } else {
                    springBack(row);
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                if (dragging) {
                    dragging = false;
                    springBack(row);
                    return true;
                }
                return false;
            }
            default:
                return super.onTouchEvent(ev);
        }
    }

    private void springBack(View row) {
        row.animate().translationX(0).setDuration(180).start();
        updateReveal(0);
    }

    /** Reveal-layer colour + label emphasis follow the drag direction:
     * green while swiping right (Done), blue while swiping left
     * (Snooze), neutral when centred. */
    private void updateReveal(float dx) {
        if (revealLayer == null) return;
        if (dx > 0) {
            revealLayer.setBackgroundColor(UiKit.GREEN);
        } else if (dx < 0) {
            revealLayer.setBackgroundColor(UiKit.ACCENT);
        } else {
            revealLayer.setBackgroundColor(UiKit.BG);
        }
    }
}
