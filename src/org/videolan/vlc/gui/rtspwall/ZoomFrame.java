package org.videolan.vlc.gui.rtspwall;

import android.content.Context;
import android.os.Build;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

/** Clips and transforms a child without resizing its video buffers during a gesture. */
final class ZoomFrame extends FrameLayout {
    private static final float MAX_SCALE = 4f;

    private final ScaleGestureDetector detector;
    private final int touchSlop;
    private View target;
    private boolean gesturesEnabled;
    private boolean captured;
    private float scale = 1f, offsetX, offsetY;
    private float anchorX, anchorY, downX, downY, lastX, lastY;

    ZoomFrame(Context context) {
        super(context);
        setClipChildren(true);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        detector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector gesture) {
                anchorX = gesture.getFocusX();
                anchorY = gesture.getFocusY();
                return true;
            }

            @Override public boolean onScale(ScaleGestureDetector gesture) {
                if (target == null) return false;
                float next = Math.max(1f, Math.min(MAX_SCALE, scale * gesture.getScaleFactor()));
                float ratio = next / scale;
                float centerX = target.getLeft() + target.getWidth() / 2f;
                float centerY = target.getTop() + target.getHeight() / 2f;
                float focusX = gesture.getFocusX(), focusY = gesture.getFocusY();
                offsetX = focusX - centerX - (anchorX - centerX - offsetX) * ratio;
                offsetY = focusY - centerY - (anchorY - centerY - offsetY) * ratio;
                anchorX = focusX;
                anchorY = focusY;
                scale = next;
                apply();
                return true;
            }
        });
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) detector.setQuickScaleEnabled(false);
    }

    void setTarget(View child) {
        target = child;
        child.addOnLayoutChangeListener((v, l, t, r, b, pl, pt, pr, pb) -> apply());
        apply();
    }

    void enableGestures(boolean enabled) {
        if (gesturesEnabled == enabled) return;
        gesturesEnabled = enabled;
        captured = false;
        reset();
    }

    void reset() {
        scale = 1f;
        offsetX = offsetY = 0;
        apply();
    }

    private void apply() {
        if (target == null) return;
        offsetX = constrain(offsetX, target.getLeft(), target.getWidth(), getWidth());
        offsetY = constrain(offsetY, target.getTop(), target.getHeight(), getHeight());
        target.setScaleX(scale);
        target.setScaleY(scale);
        target.setTranslationX(offsetX);
        target.setTranslationY(offsetY);
    }

    private float constrain(float offset, int start, int size, int viewport) {
        if (scale == 1f || size <= 0 || viewport <= 0) return 0f;
        float extension = size * (scale - 1f) / 2f;
        if (size * scale <= viewport) return (viewport - size) / 2f - start;
        return Math.max(viewport - start - size - extension, Math.min(extension - start, offset));
    }

    @Override protected void onSizeChanged(int w, int h, int oldWidth, int oldHeight) {
        super.onSizeChanged(w, h, oldWidth, oldHeight);
        apply();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (!gesturesEnabled) return super.dispatchTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            captured = false;
            downX = lastX = event.getX();
            downY = lastY = event.getY();
        } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
            capture(event);
        }
        detector.onTouchEvent(event);

        if (action == MotionEvent.ACTION_MOVE && event.getPointerCount() == 1) {
            float x = event.getX(), y = event.getY();
            if (!captured && scale > 1f && Math.hypot(x - downX, y - downY) > touchSlop)
                capture(event);
            if (captured && scale > 1f) {
                offsetX += x - lastX;
                offsetY += y - lastY;
                apply();
            }
            lastX = x;
            lastY = y;
        } else if (action == MotionEvent.ACTION_POINTER_UP && event.getPointerCount() == 2) {
            int remaining = 1 - event.getActionIndex();
            lastX = event.getX(remaining);
            lastY = event.getY(remaining);
        }

        boolean handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) captured = false;
        return handled;
    }

    private void capture(MotionEvent event) {
        if (captured) return;
        captured = true;
        MotionEvent cancel = MotionEvent.obtain(event);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.onTouchEvent(cancel);
        cancel.recycle();
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        return gesturesEnabled && captured;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        // Let an ordinary tap reach the click listener. A captured gesture never becomes a tap.
        return captured || super.onTouchEvent(event) || gesturesEnabled;
    }
}
