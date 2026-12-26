package com.duck.gallery;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;

/** The app icon on the home screen: white, black or retro. Each one is a launcher entry that is turned on or off. */
final class Logos {
    private Logos() { }

    static final String[] NAMES = {"Blanco", "Negro", "Retro"};
    private static final String[] ALIASES = {".LogoWhite", ".LogoBlack", ".LogoRetro"};

    private static ComponentName name(Context c, int i) {
        return new ComponentName(c.getPackageName(), c.getPackageName().startsWith("com.duck.gallery") ? "com.duck.gallery" + ALIASES[i] : c.getPackageName() + ALIASES[i]);
    }

    static int current(Context c) {
        PackageManager pm = c.getPackageManager();
        for (int i = 0; i < ALIASES.length; i++) {
            int s = pm.getComponentEnabledSetting(name(c, i));
            if (s == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) return i;
        }
        return 0; // nothing chosen yet: the white one is on by default
    }

    static void set(Context c, int which) {
        PackageManager pm = c.getPackageManager();
        pm.setComponentEnabledSetting(name(c, which), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
        for (int i = 0; i < ALIASES.length; i++)
            if (i != which) pm.setComponentEnabledSetting(name(c, i), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
    }
}
