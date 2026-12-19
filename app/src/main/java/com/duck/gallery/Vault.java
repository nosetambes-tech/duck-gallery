package com.duck.gallery;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import java.io.File;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Private files: moved to a hidden folder, out of every gallery, behind a code.
 * The code is stored only as a salted hash. The files themselves are hidden, not encrypted.
 */
final class Vault {
    static final int WORDS = 1, NUMBERS = 2, PATTERN = 3;
    static final File DIR = new File(Store.HOME, "vault");
    private static final File ORIGINS = new File(Store.HOME, "vault.properties");

    /** Set when the app was left while a vault file was open, so the vault closes itself. */
    static volatile boolean relock;

    /** When the app last went out of sight; a short grace period avoids closing the vault on a passing pause. */
    private static volatile long leftAt;
    static void left() { leftAt = android.os.SystemClock.elapsedRealtime(); }
    static void back() { leftAt = 0; }
    static boolean expired() { long l = leftAt; return l != 0 && android.os.SystemClock.elapsedRealtime() - l > 5000; }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("vault", Context.MODE_PRIVATE);
    }

    static boolean has(Context c) { return prefs(c).getInt("method", 0) != 0; }
    static int method(Context c) { return prefs(c).getInt("method", 0); }

    static String methodName(int method) {
        return method == WORDS ? "palabras" : method == NUMBERS ? "números" : method == PATTERN ? "patrón" : "";
    }

    static void set(Context c, int method, String secret) {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        prefs(c).edit().putInt("method", method)
                .putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
                .putString("hash", hash(secret, salt)).apply();
    }

    static void clear(Context c) { prefs(c).edit().clear().apply(); }

    static void setOptions(Context c, String name, boolean lockOnScreenOff, boolean useTrash) {
        prefs(c).edit().putString("name", name).putBoolean("lockOff", lockOnScreenOff).putBoolean("useTrash", useTrash).apply();
    }
    static String name(Context c) { return prefs(c).getString("name", "Bóveda"); }
    static boolean lockOnScreenOff(Context c) { return prefs(c).getBoolean("lockOff", true); }
    static boolean useTrash(Context c) { return prefs(c).getBoolean("useTrash", false); }

    static boolean check(Context c, String secret) {
        String salt = prefs(c).getString("salt", null), want = prefs(c).getString("hash", null);
        if (salt == null || want == null) return false;
        String got = hash(secret, Base64.decode(salt, Base64.NO_WRAP));
        return MessageDigest.isEqual(got.getBytes(), want.getBytes());
    }

    private static String hash(String secret, byte[] salt) {
        try {
            SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1");
            byte[] h = f.generateSecret(new PBEKeySpec(secret.toCharArray(), salt, 10000, 160)).getEncoded();
            return Base64.encodeToString(h, Base64.NO_WRAP);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Milliseconds left of the pause after too many wrong codes. */
    static long waitMs(Context c) { return Math.max(0, prefs(c).getLong("until", 0) - System.currentTimeMillis()); }
    static void lockFor(Context c, long ms) {
        prefs(c).edit().putLong("until", System.currentTimeMillis() + ms).apply();
    }

    static boolean inVault(File f) { return f.getPath().startsWith(DIR.getPath() + "/"); }

    static List<File> list() { return Util.media(DIR); }

    /** Returns how many files could not be moved. */
    static synchronized int add(Context c, Collection<File> files) {
        DIR.mkdirs();
        Properties origins = Store.read(ORIGINS);
        List<File> gone = new ArrayList<>();
        int failed = 0;
        for (File f : files) {
            if (!f.isFile()) continue;
            File target = Util.unique(DIR, f.getName());
            if (f.renameTo(target)) {
                origins.setProperty(target.getName(), f.getPath());
                gone.add(f);
            } else failed++;
        }
        Store.write(ORIGINS, origins);
        Util.scan(c, gone.toArray(new File[0]));
        return failed;
    }

    /** Puts files back where they came from (or in "Mis álbumes" if that folder is gone). */
    static synchronized void restore(Context c, Collection<File> files) {
        Properties origins = Store.read(ORIGINS);
        List<File> back = new ArrayList<>();
        for (File f : files) {
            String path = origins.getProperty(f.getName());
            File old = path != null ? new File(path) : new File(Util.ALBUMS, f.getName());
            File dir = old.getParentFile();
            if (dir == null || !(dir.isDirectory() || dir.mkdirs())) dir = Util.ALBUMS;
            dir.mkdirs();
            File target = Util.unique(dir, old.getName());
            if (f.renameTo(target)) {
                origins.remove(f.getName());
                back.add(target);
            }
        }
        Store.write(ORIGINS, origins);
        Util.scan(c, back.toArray(new File[0]));
    }

    static synchronized void destroy(Collection<File> files) {
        Properties origins = Store.read(ORIGINS);
        for (File f : files) if (inVault(f) && f.delete()) origins.remove(f.getName());
        Store.write(ORIGINS, origins);
    }
}
