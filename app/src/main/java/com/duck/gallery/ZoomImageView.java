package com.duck.gallery;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.ImageView;

/** Photo that can be zoomed with two fingers, double tap, and moved around once zoomed. Swipes change photo when not zoomed. */
final class ZoomImageView extends ImageView {
    interface Swipe { void by(int direction); }

    private static final float MAX = 6f;
    private final Matrix m = new Matrix();
    private final float[] v = new float[9];
    private final Swipe swipe;
    private final ScaleGestureDetector scaler;
    private final GestureDetector gestures;
    private float fit = 1f;
    /** Optional: gets one-finger touches while the photo is not zoomed (used to swipe a card away). */
    View.OnTouchListener pager;
    /** Optional: called on a single tap (after it is clear it is not a double tap). */
    Runnable tap;
    /** Optional: replaces the double-tap zoom (pinch still zooms). */
    Runnable doubleTap;
    private boolean paging;

    ZoomImageView(Context c, Swipe swipe) {
        super(c);
        this.swipe = swipe;
        setScaleType(ScaleType.MATRIX);
        scaler = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                zoomBy(d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                return true;
            }
        });
        gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }

            @Override public boolean onDoubleTap(MotionEvent e) {
                if (doubleTap != null) { doubleTap.run(); return true; }
                if (zoomed()) fit(); else zoomBy(2.5f, e.getX(), e.getY());
                return true;
            }

            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                if (!zoomed()) return false;
                m.postTranslate(-dx, -dy);
                clamp();
                setImageMatrix(m);
                return true;
            }

            @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                if (swipe != null && !zoomed() && Math.abs(vx) > Math.abs(vy)) swipe.by(vx < 0 ? 1 : -1);
                return true;
            }

            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                if (tap != null) tap.run();
                return true;
            }
        });
    }

    private float scale() {
        m.getValues(v);
        return v[Matrix.MSCALE_X];
    }

    private boolean zoomed() { return scale() > fit * 1.02f; }

    /** Shows the whole photo, centered. */
    void fit() {
        Drawable d = getDrawable();
        int vw = getWidth(), vh = getHeight();
        m.reset();
        if (d != null && vw > 0 && vh > 0 && d.getIntrinsicWidth() > 0 && d.getIntrinsicHeight() > 0) {
            float dw = d.getIntrinsicWidth(), dh = d.getIntrinsicHeight();
            fit = Math.min(vw / dw, vh / dh);
            m.postScale(fit, fit);
            m.postTranslate((vw - dw * fit) / 2f, (vh - dh * fit) / 2f);
        }
        setImageMatrix(m);
    }

    private void zoomBy(float factor, float fx, float fy) {
        float cur = scale();
        float target = Math.max(fit, Math.min(fit * MAX, cur * factor));
        float f = target / cur;
        m.postScale(f, f, fx, fy);
        clamp();
        setImageMatrix(m);
    }

    private void clamp() {
        Drawable d = getDrawable();
        if (d == null) return;
        RectF r = new RectF(0, 0, d.getIntrinsicWidth(), d.getIntrinsicHeight());
        m.mapRect(r);
        float vw = getWidth(), vh = getHeight(), dx = 0, dy = 0;
        if (r.width() <= vw) dx = (vw - r.width()) / 2f - r.left;
        else if (r.left > 0) dx = -r.left;
        else if (r.right < vw) dx = vw - r.right;
        if (r.height() <= vh) dy = (vh - r.height()) / 2f - r.top;
        else if (r.top > 0) dy = -r.top;
        else if (r.bottom < vh) dy = vh - r.bottom;
        m.postTranslate(dx, dy);
    }

    @Override public void setImageDrawable(Drawable d) {
        super.setImageDrawable(d);
        fit();
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        // a picture set before the first layout has no size to fit to yet
        if (getDrawable() != null && getWidth() > 0 && fit == 1f && !zoomed()) fit();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        fit();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        scaler.onTouchEvent(e);
        if (pager != null) {
            if (scaler.isInProgress() || e.getPointerCount() > 1 || zoomed()) {
                if (paging) {
                    MotionEvent c = MotionEvent.obtain(e);
                    c.setAction(MotionEvent.ACTION_CANCEL);
                    pager.onTouch(this, c);
                    c.recycle();
                    paging = false;
                }
            } else {
                paging = e.getActionMasked() != MotionEvent.ACTION_UP && e.getActionMasked() != MotionEvent.ACTION_CANCEL;
                pager.onTouch(this, e);
            }
        }
        if (!scaler.isInProgress()) gestures.onTouchEvent(e);
        return true;
    }
}
