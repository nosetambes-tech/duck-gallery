package com.duck.gallery;

import android.content.Context;
import android.graphics.*;
import android.view.MotionEvent;
import android.view.View;

/** Shows the photo being edited, with live color changes and a draggable crop frame. */
final class EditView extends View {
    private static final int LEFT = 1, TOP = 2, RIGHT = 4, BOTTOM = 8, MOVE = 16;

    private final float d = getResources().getDisplayMetrics().density;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint shade = new Paint(), frame = new Paint(Paint.ANTI_ALIAS_FLAG), grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF image = new RectF(), crop = new RectF();
    private Bitmap bitmap;
    private boolean cropping;
    private float ratio, lx, ly;
    private int mode;

    EditView(Context c) {
        super(c);
        shade.setColor(0xAA000000);
        frame.setStyle(Paint.Style.STROKE);
        frame.setColor(Color.WHITE);
        frame.setStrokeWidth(3 * d);
        frame.setStrokeCap(Paint.Cap.SQUARE);
        grid.setStyle(Paint.Style.STROKE);
        grid.setColor(0x88FFFFFF);
        grid.setStrokeWidth(1 * d);
    }

    void setBitmap(Bitmap b) {
        bitmap = b;
        fit();
        if (cropping) resetCrop();
        invalidate();
    }

    void setColors(ColorFilter f) {
        paint.setColorFilter(f);
        invalidate();
    }

    float bitmapRatio() { return bitmap == null ? 1f : bitmap.getWidth() / (float) bitmap.getHeight(); }
    boolean isCropping() { return cropping; }

    void startCrop(float ratio) {
        cropping = true;
        this.ratio = ratio;
        resetCrop();
        invalidate();
    }

    void setRatio(float ratio) {
        this.ratio = ratio;
        resetCrop();
        invalidate();
    }

    void stopCrop() {
        cropping = false;
        invalidate();
    }

    /** The crop frame as fractions (0 to 1) of the photo: left, top, right, bottom. */
    float[] relativeCrop() {
        float w = image.width(), h = image.height();
        return new float[]{
                clamp((crop.left - image.left) / w, 0, 1), clamp((crop.top - image.top) / h, 0, 1),
                clamp((crop.right - image.left) / w, 0, 1), clamp((crop.bottom - image.top) / h, 0, 1)};
    }

    private static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }

    private void fit() {
        if (bitmap == null || getWidth() == 0) return;
        float pad = 14 * d;
        float s = Math.min((getWidth() - 2 * pad) / bitmap.getWidth(), (getHeight() - 2 * pad) / bitmap.getHeight());
        float w = bitmap.getWidth() * s, h = bitmap.getHeight() * s;
        image.set((getWidth() - w) / 2, (getHeight() - h) / 2, (getWidth() + w) / 2, (getHeight() + h) / 2);
    }

    private void resetCrop() {
        if (image.isEmpty()) return;
        float w = image.width(), h = image.height();
        if (ratio > 0) {
            if (w / h > ratio) w = h * ratio; else h = w / ratio;
        }
        crop.set(image.centerX() - w / 2, image.centerY() - h / 2, image.centerX() + w / 2, image.centerY() + h / 2);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        fit();
        if (cropping) resetCrop();
    }

    @Override protected void onDraw(Canvas c) {
        if (bitmap == null || bitmap.isRecycled()) return;
        c.drawBitmap(bitmap, null, image, paint);
        if (!cropping) return;
        c.drawRect(image.left, image.top, image.right, crop.top, shade);
        c.drawRect(image.left, crop.bottom, image.right, image.bottom, shade);
        c.drawRect(image.left, crop.top, crop.left, crop.bottom, shade);
        c.drawRect(crop.right, crop.top, image.right, crop.bottom, shade);
        for (int i = 1; i <= 2; i++) {
            float x = crop.left + crop.width() * i / 3, y = crop.top + crop.height() * i / 3;
            c.drawLine(x, crop.top, x, crop.bottom, grid);
            c.drawLine(crop.left, y, crop.right, y, grid);
        }
        grid.setColor(0xCCFFFFFF);
        c.drawRect(crop, grid);
        grid.setColor(0x88FFFFFF);
        float a = 22 * d;
        float[][] corners = {{crop.left, crop.top, 1, 1}, {crop.right, crop.top, -1, 1},
                {crop.left, crop.bottom, 1, -1}, {crop.right, crop.bottom, -1, -1}};
        for (float[] k : corners) {
            c.drawLine(k[0], k[1], k[0] + k[2] * a, k[1], frame);
            c.drawLine(k[0], k[1], k[0], k[1] + k[3] * a, frame);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!cropping) return false;
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mode = hit(x, y);
                lx = x;
                ly = y;
                getParent().requestDisallowInterceptTouchEvent(true);
                return mode != 0;
            case MotionEvent.ACTION_MOVE:
                if (mode == 0) return false;
                drag(x - lx, y - ly);
                lx = x;
                ly = y;
                invalidate();
                return true;
            default:
                mode = 0;
                return true;
        }
    }

    private int hit(float x, float y) {
        float t = 30 * d;
        if (x < crop.left - t || x > crop.right + t || y < crop.top - t || y > crop.bottom + t) return 0;
        boolean l = Math.abs(x - crop.left) < t && Math.abs(x - crop.left) <= Math.abs(x - crop.right);
        boolean r = !l && Math.abs(x - crop.right) < t;
        boolean tp = Math.abs(y - crop.top) < t && Math.abs(y - crop.top) <= Math.abs(y - crop.bottom);
        boolean b = !tp && Math.abs(y - crop.bottom) < t;
        int m = (l ? LEFT : 0) | (tp ? TOP : 0) | (r ? RIGHT : 0) | (b ? BOTTOM : 0);
        if (m == 0 && crop.contains(x, y)) m = MOVE;
        return m;
    }

    private void drag(float dx, float dy) {
        float min = 56 * d;
        if (mode == MOVE) {
            crop.offset(clamp(dx, image.left - crop.left, image.right - crop.right),
                    clamp(dy, image.top - crop.top, image.bottom - crop.bottom));
            return;
        }
        if ((mode & LEFT) != 0) crop.left = clamp(crop.left + dx, image.left, crop.right - min);
        if ((mode & RIGHT) != 0) crop.right = clamp(crop.right + dx, crop.left + min, image.right);
        if ((mode & TOP) != 0) crop.top = clamp(crop.top + dy, image.top, crop.bottom - min);
        if ((mode & BOTTOM) != 0) crop.bottom = clamp(crop.bottom + dy, crop.top + min, image.bottom);
        if (ratio > 0) keepRatio();
    }

    /** With a fixed shape, the side that is being dragged decides the other one. */
    private void keepRatio() {
        boolean horizontal = (mode & (LEFT | RIGHT)) != 0, vertical = (mode & (TOP | BOTTOM)) != 0;
        float w = crop.width(), h = crop.height();
        if (horizontal && !vertical) {
            h = w / ratio;
            if (h > image.height()) {
                h = image.height();
                w = h * ratio;
                if ((mode & LEFT) != 0) crop.left = crop.right - w; else crop.right = crop.left + w;
            }
            float top = clamp(crop.centerY() - h / 2, image.top, image.bottom - h);
            crop.top = top;
            crop.bottom = top + h;
        } else if (vertical && !horizontal) {
            w = h * ratio;
            if (w > image.width()) {
                w = image.width();
                h = w / ratio;
                if ((mode & TOP) != 0) crop.top = crop.bottom - h; else crop.bottom = crop.top + h;
            }
            float left = clamp(crop.centerX() - w / 2, image.left, image.right - w);
            crop.left = left;
            crop.right = left + w;
        } else {
            h = w / ratio;
            float maxH = (mode & TOP) != 0 ? crop.bottom - image.top : image.bottom - crop.top;
            if (h > maxH) {
                h = maxH;
                w = h * ratio;
                if ((mode & LEFT) != 0) crop.left = crop.right - w; else crop.right = crop.left + w;
            }
            if ((mode & TOP) != 0) crop.top = crop.bottom - h; else crop.bottom = crop.top + h;
        }
    }
}
