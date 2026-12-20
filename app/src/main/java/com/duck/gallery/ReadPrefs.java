package com.duck.gallery;

import android.content.Context;
import android.content.SharedPreferences;

/** Reader settings shared by both readers. */
final class ReadPrefs {
    private ReadPrefs() { }

    static final String[] THEMES = {"Claro", "Sepia", "Oscuro", "AMOLED", "Personalizado"};
    private static final int[] BG = {0xFFFFFFFF, 0xFFF4ECD8, 0xFF1E1E22, 0xFF000000};
    private static final int[] FG = {0xFF222222, 0xFF5B4636, 0xFFD0D0D4, 0xFFBDBDBD};
    private static final int[] LINK = {0xFF1A5FB4, 0xFF8A4B14, 0xFF7FB2FF, 0xFF6FA0E8};
    static final String[] FONTS = {"Serif", "Sans", "Mono", "Informal", "Del libro"};
    static final String[] FONT_IDS = {"serif", "sans", "mono", "casual", "book"};
    static final String[] ANIMS = {"Deslizar", "Desvanecer", "Suave", "Ninguna"};
    static final String[] ANIM_IDS = {"slide", "fade", "soft", "none"};

    static SharedPreferences p(Context c) { return c.getSharedPreferences("reader", 0); }

    static int theme(Context c) { return p(c).getInt("theme", Look.light ? 0 : 2); }
    static int bg(Context c) { int t = theme(c); return t < 4 ? BG[t] : p(c).getInt("customBg", 0xFF263238); }
    static int fg(Context c) { int t = theme(c); return t < 4 ? FG[t] : p(c).getInt("customFg", 0xFFECEFF1); }
    static int link(Context c) { int t = theme(c); return t < 4 ? LINK[t] : fg(c); }
    static String bgImage(Context c) { return theme(c) == 4 ? p(c).getString("bgImage", "") : ""; }
    static boolean dark(Context c) { int b = bg(c); return ((b >> 16 & 255) * 3 + (b >> 8 & 255) * 6 + (b & 255)) / 10 < 128; }

    static int font(Context c) { return p(c).getInt("font", 0); }
    static int size(Context c) { return p(c).getInt("size", 19); }
    static int lineHeight(Context c) { return p(c).getInt("lh", 16); }      // x0.1
    static int hMargin(Context c) { return p(c).getInt("mh", 22); }
    static int vMargin(Context c) { return p(c).getInt("mv", 26); }
    static int para(Context c) { return p(c).getInt("para", 6); }           // x0.1 em
    static boolean justify(Context c) { return p(c).getBoolean("justify", false); }
    static boolean scrollMode(Context c) { return p(c).getBoolean("scroll", false); }
    static int anim(Context c) { return p(c).getInt("anim", 0); }
    static int brightness(Context c) { return p(c).getInt("brightness", -1); } // 1..100, -1 = system
    static int orient(Context c) { return p(c).getInt("orient", 0); }
    static int speed(Context c) { return p(c).getInt("speed", 2); }
    static boolean volumeKeys(Context c) { return p(c).getBoolean("volkeys", true); }
    static String dictLang(Context c) { return p(c).getString("dictLang", "es"); }
    static String targetLang(Context c) { return p(c).getString("tgtLang", "es"); }
    static final int[] SCROLL_PX = {20, 40, 70, 110, 160};
    static final int[] PAGE_SECS = {40, 25, 15, 9, 5};
    static final String[] SPEED_NAMES = {"Muy lenta", "Lenta", "Media", "Rápida", "Muy rápida"};
}
