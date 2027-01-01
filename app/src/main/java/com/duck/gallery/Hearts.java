package com.duck.gallery;

import android.content.Context;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.File;
import java.util.Collections;

/** Double tap on a photo: add it to (or remove it from) favorites with a big heart that pops up. */
final class Hearts {
    private Hearts() { }

    /** Flips the favorite state of f and shows the heart over parent. Returns the new state. */
    static boolean toggle(Context c, FrameLayout parent, File f) {
        boolean on = !Store.isFavorite(f);
        Store.setFavorite(Collections.singletonList(f), on);
        pop(c, parent, on);
        return on;
    }

    static void pop(Context c, FrameLayout parent, boolean on) {
        final TextView t = new TextView(c);
        t.setText(on ? "♥" : "♡");
        t.setTextSize(96);
        t.setTextColor(on ? 0xFFFF4D6D : 0xFFDDDDDD);
        t.setShadowLayer(16, 0, 4, 0x88000000);
        t.setGravity(Gravity.CENTER);
        t.setElevation(Ui.dp(c, 20));
        parent.addView(t, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        t.setScaleX(0.4f);
        t.setScaleY(0.4f);
        t.setAlpha(0f);
        t.animate().alpha(1f).scaleX(1.15f).scaleY(1.15f).setDuration(160).withEndAction(() ->
                t.animate().alpha(0f).scaleX(1f).scaleY(1f).setStartDelay(260).setDuration(240)
                        .withEndAction(() -> parent.removeView(t)).start()).start();
    }
}
