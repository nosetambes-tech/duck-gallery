package com.duck.gallery;

import android.content.Context;
import android.graphics.*;
import android.view.MotionEvent;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

/** Nine dots to join, like the Android unlock pattern. Reports the dots as digits 0-8 in order. */
final class PatternView extends View {
    interface Done { void done(String code); }

    private final float d = getResources().getDisplayMetrics().density;
    private final float[] cx = new float[9], cy = new float[9];
    private final List<Integer> path = new ArrayList<>();
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float fx, fy;
    private boolean drawing;
    private Done done;

    PatternView(Context c) {
        super(c);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(5 * d);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
    }

    void setOnDone(Done done) { this.done = done; }

    @Override protected void onMeasure(int w, int h) {
        int size = Math.min(MeasureSpec.getSize(w), (int) (320 * d));
        setMeasuredDimension(size, size);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        float step = w / 3f;
        for (int i = 0; i < 9; i++) {
            cx[i] = step * (i % 3) + step / 2;
            cy[i] = step * (i / 3) + step / 2;
        }
    }

    private int hit(float x, float y) {
        float r = getWidth() / 6f;
        for (int i = 0; i < 9; i++) if (Math.hypot(x - cx[i], y - cy[i]) < r) return i;
        return -1;
    }

    private void add(int i) {
        if (path.contains(i)) return;
        if (!path.isEmpty()) {
            // Crossing a dot that is in the way counts it too, as on Android.
            int a = path.get(path.size() - 1);
            int ar = a / 3, ac = a % 3, br = i / 3, bc = i % 3;
            if ((ar + br) % 2 == 0 && (ac + bc) % 2 == 0) {
                int mid = (ar + br) / 2 * 3 + (ac + bc) / 2;
                if (mid != a && mid != i && !path.contains(mid)) path.add(mid);
            }
        }
        path.add(i);
        performHapticFeedback(HapticFeedbackConstants_VIRTUAL_KEY);
    }

    private static final int HapticFeedbackConstants_VIRTUAL_KEY = 1;

    @Override public boolean onTouchEvent(MotionEvent e) {
        fx = e.getX();
        fy = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                path.clear();
                drawing = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                // fall through
            case MotionEvent.ACTION_MOVE: {
                int i = hit(fx, fy);
                if (i >= 0) add(i);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                drawing = false;
                invalidate();
                if (!path.isEmpty() && done != null) {
                    StringBuilder code = new StringBuilder();
                    for (int i : path) code.append(i);
                    done.done(code.toString());
                }
                return true;
            }
        }
        return true;
    }

    @Override protected void onDraw(Canvas c) {
        int ink = Look.text();
        line.setColor(Ui.BLUE);
        for (int k = 1; k < path.size(); k++)
            c.drawLine(cx[path.get(k - 1)], cy[path.get(k - 1)], cx[path.get(k)], cy[path.get(k)], line);
        if (drawing && !path.isEmpty()) {
            int last = path.get(path.size() - 1);
            c.drawLine(cx[last], cy[last], fx, fy, line);
        }
        for (int i = 0; i < 9; i++) {
            boolean on = path.contains(i);
            dot.setColor(on ? Ui.BLUE : ink);
            dot.setAlpha(on ? 255 : 150);
            c.drawCircle(cx[i], cy[i], (on ? 10 : 7) * d, dot);
            if (on) {
                dot.setAlpha(60);
                c.drawCircle(cx[i], cy[i], 24 * d, dot);
            }
        }
    }
}
