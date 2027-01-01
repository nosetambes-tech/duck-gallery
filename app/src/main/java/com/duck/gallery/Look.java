package com.duck.gallery;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

/** The colors the person chose: black or white background, and the color of the letters. */
final class Look {
    static final String[] INKS = {"Automático", "Azul", "Morado"};

    static final String[] ACCENT_NAMES = {"Azul", "Morado", "Verde", "Rosa", "Naranja", "Turquesa"};
    static final int[] ACCENTS = {0xFF4A9BFF, 0xFF9C5BE8, 0xFF4CBB50, 0xFFEF5A6F, 0xFFF07427, 0xFF10A8A0};
    private static final int[] ACC_DARK = {R.style.AccDark0, R.style.AccDark1, R.style.AccDark2, R.style.AccDark3, R.style.AccDark4, R.style.AccDark5};
    private static final int[] ACC_LIGHT = {R.style.AccLight0, R.style.AccLight1, R.style.AccLight2, R.style.AccLight3, R.style.AccLight4, R.style.AccLight5};

    static boolean light;
    private static int ink;
    /** "Diseño retro": same app, old-computer look (green letters, boxes with borders, monospace font). */
    static boolean retro;
    static final int RETRO_TEXT = 0xFFA9B88F, RETRO_BG = 0xFF1B211A, RETRO_LINE = 0xFF8FA07A;

    /** Swipe sensitivity for the whole app: 0.6 (very low) to 1.7 (very high). Higher means shorter swipes are enough. */
    static final float[] SENS = {0.6f, 0.8f, 1.0f, 1.3f, 1.7f};
    static final String[] SENS_NAMES = {"Muy baja", "Baja", "Normal", "Alta", "Muy alta"};
    static float sens = 1f;
    static int sensLevel(Context c) { return Math.max(0, Math.min(SENS.length - 1, prefs(c).getInt("sens", 2))); }
    static void setSens(Context c, int level) { prefs(c).edit().putInt("sens", level).apply(); sens = SENS[Math.max(0, Math.min(SENS.length - 1, level))]; }
    /** Fling speed (px/s) below which a fling is ignored; only needed when sensitivity is lower than normal. */
    static boolean flingOk(float vx) { return sens >= 1f || Math.abs(vx) > 1500f * (1f - sens); }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("look", Context.MODE_PRIVATE);
    }

    /** Call before super.onCreate so dialogs and system bars follow the choice too. */
    static void apply(Activity a) {
        retro = prefs(a).getBoolean("retro", false);
        sens = SENS[sensLevel(a)];
        light = !retro && prefs(a).getBoolean("light", false);
        ink = prefs(a).getInt("ink", 0);
        if (retro) {
            a.setTheme(R.style.AppRetro);
            Ui.BLUE = RETRO_TEXT;
            a.getTheme().applyStyle(R.style.AccRetro, true);
            return;
        }
        a.setTheme(light ? R.style.AppLight : R.style.App);
        int acc = Math.max(0, Math.min(ACCENTS.length - 1, prefs(a).getInt("accent", 0)));
        Ui.BLUE = ACCENTS[acc];
        a.getTheme().applyStyle((light ? ACC_LIGHT : ACC_DARK)[acc], true);
    }

    static void setLight(Context c, boolean on) { prefs(c).edit().putBoolean("light", on).apply(); }
    static void setInk(Context c, int choice) { prefs(c).edit().putInt("ink", choice).apply(); }
    static int ink() { return ink; }
    static int accent(Context c) { return Math.max(0, Math.min(ACCENTS.length - 1, prefs(c).getInt("accent", 0))); }
    static void setAccent(Context c, int i) { prefs(c).edit().putInt("accent", i).apply(); }

    /** "Automático" is white letters on black and black letters on white. */
    static String inkName(int choice) {
        return choice == 0 ? (light ? "Negro" : "Blanco") : INKS[choice];
    }

    static void setRetro(Context c, boolean on) { prefs(c).edit().putBoolean("retro", on).apply(); }

    /** Letters drawn over the accent color (buttons). */
    static int onAccent() { return retro ? RETRO_BG : 0xFFFFFFFF; }

    static android.graphics.Typeface bold() {
        return retro ? android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD) : android.graphics.Typeface.DEFAULT_BOLD;
    }

    /** Gives a rounded shape its corners; in the retro design the corners are square and the box has a border. */
    static void style(android.graphics.drawable.GradientDrawable g, int radiusPx) {
        if (!retro) { g.setCornerRadius(radiusPx); return; }
        g.setCornerRadius(0);
        g.setStroke(Math.max(2, Math.round(2 * android.content.res.Resources.getSystem().getDisplayMetrics().density)), RETRO_LINE);
    }

    static int text() {
        if (retro) return RETRO_TEXT;
        if (ink == 1) return light ? 0xFF1565C0 : 0xFF5EA8FF;
        if (ink == 2) return light ? 0xFF6A1B9A : 0xFFC08CFF;
        return light ? 0xFF000000 : 0xFFFFFFFF;
    }

    static int background() { return retro ? RETRO_BG : light ? 0xFFFFFFFF : 0xFF000000; }
    static int card() { return retro ? 0xFF222A20 : light ? 0xFFEEEEF1 : 0xFF222224; }
    static int popup() { return retro ? 0xFF1F261D : light ? 0xFFF4F4F6 : 0xFF39393B; }
    static int dialog() { return retro ? RETRO_BG : light ? 0xFFFFFFFF : 0xFF29292B; }
    static int bar() { return retro ? 0xF01B211A : light ? 0xF2EDEDF0 : 0xF0222224; }
    static int active() { return retro ? 0xFF38432F : light ? 0xFFD8D8DE : 0xFF3A3A3D; }
    static int topBar() { return retro ? 0xF01B211A : light ? 0xF2FFFFFF : 0xF0000000; }
}
