package com.duck.gallery;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

/** The colors the person chose: black or white background, and the color of the letters. */
final class Look {
    static final String[] INKS = {"Automático", "Azul", "Morado"};

    static final String[] ACCENT_NAMES = {"Azul", "Morado", "Verde", "Rosa", "Naranja", "Turquesa"};
    static final int[] ACCENTS = {0xFF4A9BFF, 0xFF9C5BE8, 0xFF4CBB50, 0xFFEF5A6F, 0xFFF07427, 0xFF10A8A0};
    private static final int[] ACC_STYLE = {R.style.Acc0, R.style.Acc1, R.style.Acc2, R.style.Acc3, R.style.Acc4, R.style.Acc5};

    static boolean light;
    private static int ink;

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("look", Context.MODE_PRIVATE);
    }

    /** Call before super.onCreate so dialogs and system bars follow the choice too. */
    static void apply(Activity a) {
        light = prefs(a).getBoolean("light", false);
        ink = prefs(a).getInt("ink", 0);
        a.setTheme(light ? R.style.AppLight : R.style.App);
        int acc = Math.max(0, Math.min(ACCENTS.length - 1, prefs(a).getInt("accent", 0)));
        Ui.BLUE = ACCENTS[acc];
        a.getTheme().applyStyle(ACC_STYLE[acc], true);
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

    static int text() {
        if (ink == 1) return light ? 0xFF1565C0 : 0xFF5EA8FF;
        if (ink == 2) return light ? 0xFF6A1B9A : 0xFFC08CFF;
        return light ? 0xFF000000 : 0xFFFFFFFF;
    }

    static int background() { return light ? 0xFFFFFFFF : 0xFF000000; }
    static int card() { return light ? 0xFFEEEEF1 : 0xFF222224; }
    static int popup() { return light ? 0xFFF4F4F6 : 0xFF39393B; }
    static int dialog() { return light ? 0xFFFFFFFF : 0xFF29292B; }
    static int bar() { return light ? 0xF2EDEDF0 : 0xF0222224; }
    static int active() { return light ? 0xFFD8D8DE : 0xFF3A3A3D; }
    static int topBar() { return light ? 0xF2FFFFFF : 0xF0000000; }
}
