package com.duck.gallery;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.OpenableColumns;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyInfo;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.*;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;

/**
 * The vault: photos and videos encrypted with AES-256-GCM (see {@link VaultCrypto}) inside the app's private storage.
 *
 * Keys:
 *  - a random 256-bit master key encrypts the per-file keys;
 *  - the master key is stored only wrapped: first with a key derived from the code (PBKDF2-HMAC-SHA256, 200,000
 *    rounds), then again with a non-exportable Android Keystore key, so the stored blob cannot be attacked off the phone;
 *  - optionally a second copy is wrapped with a Keystore key that needs the fingerprint/biometrics for every use;
 *  - while the vault is open the master key lives only in RAM, and it is wiped when the vault locks.
 * There is no backdoor and no recovery: without the code (or the enrolled biometrics) the files cannot be opened.
 */
final class Vault {
    static final int WORDS = 1, NUMBERS = 2, PATTERN = 3;
    static final int OK = 0, WRONG = 1, LOST = 2, ERROR = 3, WAIT = 4;
    private static final int ITER = 200_000;
    private static final String KS = "AndroidKeyStore", DEV = "archivitos_vault_dev", BIO = "archivitos_vault_bio";
    private static final byte[] KW = {'A', 'K', 'W', '1'};

    static volatile File DIR;
    private static Context app;
    private static volatile byte[] master;
    private static final Map<String, VaultCrypto.Meta> metas = new HashMap<>();
    private static final Handler ui = new Handler(Looper.getMainLooper());

    static void init(Context c) {
        if (app != null) return;
        app = c.getApplicationContext();
        DIR = new File(app.getFilesDir(), "vault");
        DIR.mkdirs();
        // Half-written files from an interrupted import are never kept.
        File[] parts = DIR.listFiles((d, n) -> n.endsWith(".part"));
        if (parts != null) for (File p : parts) p.delete();
    }

    private static File keyDir() {
        File d = new File(app.getFilesDir(), "vaultkeys");
        d.mkdirs();
        return d;
    }

    // ---- Locking ----

    /** Set when the app was left while a vault file was open, so the vault closes itself. */
    static volatile boolean relock;
    private static volatile long leftAt;
    private static int screens;

    static synchronized void opened() { screens++; }
    static synchronized void closed() { if (screens > 0) screens--; }
    static synchronized boolean anyOpen() { return screens > 0; }

    static boolean isUnlocked() { return master != null; }

    static void lock() {
        byte[] m = master;
        master = null;
        if (m != null) Arrays.fill(m, (byte) 0);
        synchronized (metas) { metas.clear(); }
        Thumbs.clear();
        ViewerActivity.sequence = null;
    }

    private static final Runnable AUTO = () -> {
        lock();
        relock = true;
    };

    static void left() {
        leftAt = android.os.SystemClock.elapsedRealtime();
        ui.removeCallbacks(AUTO);
        long d = lockDelay();
        if (d == 0) AUTO.run(); else ui.postDelayed(AUTO, d);
    }

    static void back() {
        leftAt = 0;
        ui.removeCallbacks(AUTO);
    }

    static boolean expired() {
        long l = leftAt;
        boolean gone = master == null && isUnlockedBefore();
        return gone || (l != 0 && android.os.SystemClock.elapsedRealtime() - l > lockDelay());
    }

    private static volatile boolean everUnlocked;
    private static boolean isUnlockedBefore() { return everUnlocked && master == null; }

    static long lockDelay() { return prefs().getInt("delay", 5) * 1000L; }
    static void setLockDelay(int seconds) { prefs().edit().putInt("delay", seconds).apply(); }

    // ---- Settings (nothing secret here) ----

    private static SharedPreferences prefs() { return app.getSharedPreferences("vault", Context.MODE_PRIVATE); }
    private static SharedPreferences prefs(Context c) { init(c); return prefs(); }

    static boolean has(Context c) { return prefs(c).getInt("method", 0) != 0; }
    static int method(Context c) { return prefs(c).getInt("method", 0); }

    static String methodName(int method) {
        return method == WORDS ? "palabras" : method == NUMBERS ? "números" : method == PATTERN ? "patrón" : "";
    }

    static void setOptions(Context c, String name, boolean lockOnScreenOff, boolean useTrash) {
        prefs(c).edit().putString("name", name).putBoolean("lockOff", lockOnScreenOff).putBoolean("useTrash", useTrash).apply();
    }
    static String name(Context c) { return prefs(c).getString("name", "Bóveda"); }
    static boolean lockOnScreenOff(Context c) { return prefs(c).getBoolean("lockOff", true); }
    static void setLockOnScreenOff(Context c, boolean on) { prefs(c).edit().putBoolean("lockOff", on).apply(); }
    static boolean useTrash(Context c) { return prefs(c).getBoolean("useTrash", false); }
    static boolean secure(Context c) { return prefs(c).getBoolean("secure", true); }
    static void setSecure(Context c, boolean on) { prefs(c).edit().putBoolean("secure", on).apply(); }

    // ---- Wrong codes: pauses that grow ----

    static long waitMs(Context c) { return Math.max(0, prefs(c).getLong("until", 0) - System.currentTimeMillis()); }
    static void lockFor(Context c, long ms) { prefs(c).edit().putLong("until", System.currentTimeMillis() + ms).apply(); }
    static int fails(Context c) { return prefs(c).getInt("fails", 0) % 5; }

    private static void failed(Context c) {
        int n = prefs(c).getInt("fails", 0) + 1;
        prefs(c).edit().putInt("fails", n).apply();
        if (n % 5 == 0) lockFor(c, Math.min(15 * 60_000L, 30_000L << Math.min(5, n / 5 - 1)));
    }

    private static void succeeded(Context c) { prefs(c).edit().putInt("fails", 0).putLong("until", 0).apply(); }

    // ---- Keys ----

    private static byte[] kek(String code, byte[] salt, int iter) throws GeneralSecurityException {
        SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        PBEKeySpec spec = new PBEKeySpec(code.toCharArray(), salt, iter, 256);
        try { return f.generateSecret(spec).getEncoded(); } finally { spec.clearPassword(); }
    }

    private static KeyStore keystore() throws GeneralSecurityException, IOException {
        KeyStore ks = KeyStore.getInstance(KS);
        ks.load(null);
        return ks;
    }

    private static SecretKey deviceKey(boolean create) throws GeneralSecurityException, IOException {
        KeyStore ks = keystore();
        Key k = ks.getKey(DEV, null);
        if (k != null) return (SecretKey) k;
        if (!create) return null;
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KS);
        g.init(new KeyGenParameterSpec.Builder(DEV, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return g.generateKey();
    }

    private static File codeFile() { return new File(keyDir(), "code.bin"); }
    private static File bioFile() { return new File(keyDir(), "bio.bin"); }

    private static void atomicWrite(File f, byte[] data) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(data);
            o.getFD().sync();
        }
        if (!tmp.renameTo(f)) throw new IOException("No se pudo guardar la clave");
    }

    private static void writeCodeWrap(byte[] key, String code) throws Exception {
        byte[] salt = VaultCrypto.random(16), ivB = VaultCrypto.random(12);
        byte[] k = kek(code, salt, ITER);
        byte[] inner = VaultCrypto.gcm(Cipher.ENCRYPT_MODE, k, ivB, KW).doFinal(key);
        Arrays.fill(k, (byte) 0);
        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        plain.write(ivB);
        plain.write(inner);
        Cipher outer = Cipher.getInstance("AES/GCM/NoPadding");
        outer.init(Cipher.ENCRYPT_MODE, deviceKey(true));
        byte[] ivA = outer.getIV(), ct = outer.doFinal(plain.toByteArray());
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(file);
        d.write(KW);
        d.writeInt(ITER);
        d.write(salt);
        d.writeByte(ivA.length);
        d.write(ivA);
        d.writeInt(ct.length);
        d.write(ct);
        atomicWrite(codeFile(), file.toByteArray());
    }

    /** Returns the master key for this code, or null if the code is wrong. Throws if the Keystore key is gone. */
    private static byte[] readCodeWrap(String code) throws Exception {
        byte[] all;
        try (DataInputStream d = new DataInputStream(new FileInputStream(codeFile()))) {
            all = new byte[(int) codeFile().length()];
            d.readFully(all);
        }
        DataInputStream d = new DataInputStream(new ByteArrayInputStream(all));
        byte[] m = new byte[4];
        d.readFully(m);
        if (!Arrays.equals(m, KW)) throw new IOException("Clave dañada");
        int iter = d.readInt();
        byte[] salt = new byte[16];
        d.readFully(salt);
        byte[] ivA = new byte[d.readUnsignedByte()];
        d.readFully(ivA);
        byte[] ct = new byte[d.readInt()];
        d.readFully(ct);
        SecretKey dev = deviceKey(false);
        if (dev == null) throw new KeyLost();
        byte[] plain;
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, dev, new GCMParameterSpec(128, ivA));
            plain = c.doFinal(ct);
        } catch (GeneralSecurityException e) {
            throw new KeyLost();
        }
        byte[] k = kek(code, salt, iter);
        try {
            return VaultCrypto.gcm(Cipher.DECRYPT_MODE, k, Arrays.copyOfRange(plain, 0, 12), KW)
                    .doFinal(plain, 12, plain.length - 12);
        } catch (GeneralSecurityException e) {
            return null; // wrong code
        } finally {
            Arrays.fill(k, (byte) 0);
            Arrays.fill(plain, (byte) 0);
        }
    }

    private static final class KeyLost extends IOException { }

    /** Creates the vault keys for a new code. The vault stays open. */
    static void create(Context c, int method, String code) throws Exception {
        init(c);
        byte[] key = VaultCrypto.random(32);
        writeCodeWrap(key, code);
        prefs().edit().putInt("method", method).putInt("fails", 0).putLong("until", 0).putBoolean("bio", false).apply();
        bioFile().delete();
        master = key;
        everUnlocked = true;
    }

    /** New code (and type) for an open vault: only the small key blob changes, the files are untouched. */
    static void changeCode(Context c, int method, String code) throws Exception {
        byte[] key = master;
        if (key == null) throw new IOException("La bóveda está bloqueada");
        writeCodeWrap(key, code);
        prefs(c).edit().putInt("method", method).apply();
    }

    /** Tries to open the vault with the code. Slow on purpose (key stretching): call it off the main thread. */
    static int unlock(Context c, String code) {
        init(c);
        if (waitMs(c) > 0) return WAIT;
        try {
            if (!codeFile().exists()) {
                // Vault made before encryption existed: its code was kept as a salted hash.
                if (legacyCheck(c, code)) {
                    create(c, method(c), code);
                    succeeded(c);
                    return OK;
                }
                failed(c);
                return WRONG;
            }
            byte[] key = readCodeWrap(code);
            if (key == null) { failed(c); return WRONG; }
            master = key;
            everUnlocked = true;
            succeeded(c);
            cleanup();
            return OK;
        } catch (KeyLost e) {
            return LOST;
        } catch (Exception e) {
            return ERROR;
        }
    }

    /** Checks a code again without changing the state (used before exporting or deleting). */
    static boolean verify(Context c, String code) {
        init(c);
        if (waitMs(c) > 0 || master == null) return false;
        try {
            byte[] k = readCodeWrap(code);
            boolean ok = k != null && MessageDigest.isEqual(k, master);
            if (k != null) Arrays.fill(k, (byte) 0);
            if (!ok) failed(c); else succeeded(c);
            return ok;
        } catch (Exception e) {
            return false;
        }
    }

    // ---- Fingerprint / biometrics ----

    interface Result { void done(boolean ok, String message); }

    static boolean bioAvailable(Context c) {
        if (Build.VERSION.SDK_INT < 29) return false;
        try {
            android.hardware.biometrics.BiometricManager m = c.getSystemService(android.hardware.biometrics.BiometricManager.class);
            if (m == null) return false;
            int r = Build.VERSION.SDK_INT >= 30
                    ? m.canAuthenticate(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    : m.canAuthenticate();
            return r == android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS;
        } catch (RuntimeException e) {
            return false;
        }
    }

    static boolean bioEnabled(Context c) { return prefs(c).getBoolean("bio", false) && bioFile().exists(); }

    private static SecretKey bioKey(boolean create) throws GeneralSecurityException, IOException {
        KeyStore ks = keystore();
        Key k = ks.getKey(BIO, null);
        if (k != null && !create) return (SecretKey) k;
        if (k != null) ks.deleteEntry(BIO);
        if (!create) return null;
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KS);
        KeyGenParameterSpec.Builder b = new KeyGenParameterSpec.Builder(BIO, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true);
        if (Build.VERSION.SDK_INT >= 30) b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG);
        else b.setUserAuthenticationValidityDurationSeconds(-1);
        g.init(b.build());
        return g.generateKey();
    }

    private static void prompt(Activity a, String title, Cipher cipher, Result r, java.util.function.Consumer<Cipher> ok) {
        android.hardware.biometrics.BiometricPrompt.Builder b = new android.hardware.biometrics.BiometricPrompt.Builder(a)
                .setTitle(title).setSubtitle("Bóveda de Archivitos")
                .setNegativeButton("Usar código", a.getMainExecutor(), (d, w) -> r.done(false, null));
        if (Build.VERSION.SDK_INT >= 30) b.setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG);
        android.hardware.biometrics.BiometricPrompt p = b.build();
        p.authenticate(new android.hardware.biometrics.BiometricPrompt.CryptoObject(cipher), new CancellationSignal(),
                a.getMainExecutor(), new android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                    @Override public void onAuthenticationSucceeded(android.hardware.biometrics.BiometricPrompt.AuthenticationResult res) {
                        try { ok.accept(res.getCryptoObject().getCipher()); }
                        catch (RuntimeException e) { r.done(false, "No se pudo usar la huella"); }
                    }
                    @Override public void onAuthenticationError(int code, CharSequence msg) {
                        // 10 and 13 are "user cancelled"; the negative button already answered.
                        if (code != 10 && code != 13) r.done(false, String.valueOf(msg));
                    }
                });
    }

    /** Turns on fingerprint unlock. The vault must be open (the master key is needed to wrap it). */
    static void bioEnable(Activity a, Result r) {
        byte[] key = master;
        if (key == null || !bioAvailable(a)) { r.done(false, "La huella no está disponible"); return; }
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, bioKey(true));
            prompt(a, "Activar huella", c, r, cipher -> {
                try {
                    byte[] iv = cipher.getIV(), ct = cipher.doFinal(key);
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    bo.write(iv.length);
                    bo.write(iv);
                    bo.write(ct);
                    atomicWrite(bioFile(), bo.toByteArray());
                    prefs(a).edit().putBoolean("bio", true).apply();
                    r.done(true, "Huella activada");
                } catch (Exception e) {
                    r.done(false, "No se pudo activar la huella");
                }
            });
        } catch (Exception e) {
            r.done(false, "No se pudo activar la huella");
        }
    }

    static void bioDisable(Context c) {
        bioFile().delete();
        prefs(c).edit().putBoolean("bio", false).apply();
        try { keystore().deleteEntry(BIO); } catch (Exception ignored) { }
    }

    /** Opens the vault with the fingerprint. */
    static void bioUnlock(Activity a, Result r) {
        init(a);
        if (!bioEnabled(a)) { r.done(false, null); return; }
        try {
            byte[] all = new byte[(int) bioFile().length()];
            try (DataInputStream d = new DataInputStream(new FileInputStream(bioFile()))) { d.readFully(all); }
            int n = all[0] & 0xFF;
            byte[] iv = Arrays.copyOfRange(all, 1, 1 + n), ct = Arrays.copyOfRange(all, 1 + n, all.length);
            SecretKey k = bioKey(false);
            if (k == null) { bioDisable(a); r.done(false, "La huella ya no es válida. Usa tu código."); return; }
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, k, new GCMParameterSpec(128, iv));
            prompt(a, "Desbloquear con huella", c, r, cipher -> {
                try {
                    master = cipher.doFinal(ct);
                    everUnlocked = true;
                    succeeded(a);
                    cleanup();
                    r.done(true, null);
                } catch (Exception e) {
                    r.done(false, "No se pudo abrir con la huella");
                }
            });
        } catch (KeyPermanentlyInvalidatedException e) {
            bioDisable(a);
            r.done(false, "Cambiaron las huellas del teléfono. Usa tu código y vuelve a activarla.");
        } catch (Exception e) {
            r.done(false, "No se pudo usar la huella");
        }
    }

    /** Short text for the security screen: where the Keystore key lives. */
    static String keyInfo() {
        try {
            SecretKey k = deviceKey(false);
            if (k == null) return "Clave del teléfono: no creada";
            KeyInfo info = (KeyInfo) SecretKeyFactory.getInstance(k.getAlgorithm(), KS).getKeySpec(k, KeyInfo.class);
            return info.isInsideSecureHardware() ? "Clave guardada en el chip de seguridad del teléfono"
                    : "Clave guardada en el Keystore del sistema (sin chip dedicado)";
        } catch (Exception e) {
            return "Clave guardada en el Keystore de Android";
        }
    }

    /** Removes the vault completely (only when it is empty). */
    static void clear(Context c) {
        init(c);
        lock();
        codeFile().delete();
        bioFile().delete();
        File albums = new File(DIR, "albums.dat");
        albums.delete();
        try { KeyStore ks = keystore(); ks.deleteEntry(DEV); ks.deleteEntry(BIO); } catch (Exception ignored) { }
        prefs().edit().clear().apply();
    }

    /** The code or the phone key is lost: the files cannot be recovered. Starts over (deletes everything). */
    static void reset(Context c) {
        init(c);
        File[] all = DIR.listFiles();
        if (all != null) for (File f : all) f.delete();
        clear(c);
    }

    // ---- Old vault (hidden but not encrypted): code check and migration ----

    private static final File LEGACY = new File(Store.HOME, "vault");
    private static final File ORIGINS = new File(Store.HOME, "vault.properties");

    private static boolean legacyCheck(Context c, String secret) {
        String salt = prefs(c).getString("salt", null), want = prefs(c).getString("hash", null);
        if (salt == null || want == null) return false;
        try {
            SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1");
            byte[] h = f.generateSecret(new PBEKeySpec(secret.toCharArray(), Base64.decode(salt, Base64.NO_WRAP), 10000, 160)).getEncoded();
            return MessageDigest.isEqual(Base64.encodeToString(h, Base64.NO_WRAP).getBytes(), want.getBytes());
        } catch (Exception e) {
            return false;
        }
    }

    static List<File> legacyFiles() { return LEGACY.isDirectory() ? Util.media(LEGACY) : new ArrayList<>(); }

    /** Encrypts what the old vault had, checks it, and only then removes the old copy. Returns how many failed. */
    static synchronized int migrate(Context c, Archives.Progress p) {
        List<File> old = legacyFiles();
        Properties origins = Store.read(ORIGINS);
        int failed = 0;
        long total = 0, done = 0;
        for (File f : old) total += f.length();
        for (File f : old) {
            if (p.cancelled()) { failed += 1; break; }
            final long base = done;
            try {
                VaultCrypto.Meta m = new VaultCrypto.Meta();
                m.name = f.getName();
                String o = origins.getProperty(f.getName());
                m.origDir = o != null && new File(o).getParent() != null ? new File(o).getParent() : "";
                if (o != null) m.name = new File(o).getName();
                m.date = f.lastModified();
                m.size = f.length();
                final long tt = total;
                importFile(f, m, b -> p.step(base + b, tt, f.getName()));
                wipe(f);
                origins.remove(f.getName());
            } catch (Exception e) {
                failed++;
            }
            done += f.length();
        }
        Store.write(ORIGINS, origins);
        if (failed == 0 && legacyFiles().isEmpty()) prefs(c).edit().remove("salt").remove("hash").apply();
        return failed;
    }

    // ---- Files ----

    static boolean inVault(File f) {
        File d = DIR;
        return d != null && f.getPath().startsWith(d.getPath() + "/");
    }

    private static File[] files(String ext) {
        File d = DIR;
        File[] fs = d == null ? null : d.listFiles((x, n) -> n.endsWith(ext));
        return fs == null ? new File[0] : fs;
    }

    /** How many files are inside (no key needed). */
    static int count(Context c) { init(c); return files(".avt").length; }

    static VaultCrypto.Meta meta(File f) {
        byte[] m = master;
        if (m == null) return null;
        synchronized (metas) {
            VaultCrypto.Meta x = metas.get(f.getName());
            if (x != null) return x;
        }
        try {
            VaultCrypto.Meta x = VaultCrypto.readMeta(f, m);
            synchronized (metas) { metas.put(f.getName(), x); }
            return x;
        } catch (IOException e) {
            return null;
        }
    }

    /** The real name of a stored file (stored names on disk are random). */
    static String nameOf(File f) {
        VaultCrypto.Meta m = meta(f);
        return m == null ? f.getName() : m.name;
    }

    static List<File> list() { return list(false); }

    /** Files in the vault, newest first. Empty while the vault is locked. */
    static List<File> list(boolean trashed) {
        List<File> out = new ArrayList<>();
        if (master == null) return out;
        Map<File, Long> date = new HashMap<>();
        for (File f : files(trashed ? ".del" : ".avt")) {
            VaultCrypto.Meta m = meta(f);
            if (m == null) continue;
            out.add(f);
            date.put(f, m.date);
        }
        out.sort((a, b) -> Long.compare(date.get(b), date.get(a)));
        return out;
    }

    static final int IMAGE = 0, VIDEO = 1, AUDIO = 2, PDF = 3, TEXT = 4, OTHER = 5;

    private static boolean ends(String n, String... exts) {
        for (String e : exts) if (n.endsWith(e)) return true;
        return false;
    }

    /** What a vault file is, judged by its real (encrypted inside) name. */
    static int kind(File f) {
        String n = nameOf(f).toLowerCase(Locale.ROOT);
        if (ends(n, ".mp4", ".mkv", ".webm", ".3gp", ".mov", ".avi")) return VIDEO;
        if (ends(n, ".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp", ".heic", ".heif", ".avif")) return IMAGE;
        if (ends(n, ".mp3", ".m4a", ".aac", ".wav", ".ogg", ".oga", ".opus", ".flac", ".amr", ".mid")) return AUDIO;
        if (ends(n, ".pdf")) return PDF;
        if (ends(n, ".txt", ".md", ".csv", ".json", ".xml", ".log", ".html", ".htm", ".ini", ".yml", ".yaml", ".srt", ".vcf", ".ics")) return TEXT;
        return OTHER;
    }

    /** Pictures and videos: the ones the photo viewer can swipe through. */
    static boolean isMedia(File f) { int k = kind(f); return k == IMAGE || k == VIDEO; }

    static boolean isVideo(File f) {
        String n = nameOf(f).toLowerCase(Locale.ROOT);
        for (String e : new String[]{".mp4", ".mkv", ".webm", ".3gp", ".mov", ".avi"}) if (n.endsWith(e)) return true;
        return false;
    }

    private static String randomName() {
        StringBuilder sb = new StringBuilder();
        for (byte b : VaultCrypto.random(16)) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    /** Encrypts one file, checks it decrypts back to the same bytes, then publishes it. */
    private static File importStream(InputStream in, VaultCrypto.Meta m, java.util.function.LongConsumer progress) throws IOException {
        byte[] key = master;
        if (key == null) throw new IOException("La bóveda está bloqueada");
        File d = DIR;
        d.mkdirs();
        StatFs fs = new StatFs(d.getPath());
        if (m.size > 0 && fs.getAvailableBytes() < m.size + (8L << 20)) throw new IOException("No hay espacio suficiente en el teléfono");
        String id = randomName();
        File part = new File(d, id + ".part"), out = new File(d, id + ".avt");
        try {
            byte[] sha = VaultCrypto.encrypt(in, part, key, m, progress);
            try (VaultCrypto.Reader r = new VaultCrypto.Reader(part, key)) {
                if (!MessageDigest.isEqual(sha, r.digest(null))) throw new IOException("La verificación falló");
            }
            if (!part.renameTo(out)) throw new IOException("No se pudo guardar");
            return out;
        } catch (IOException | RuntimeException e) {
            part.delete();
            throw e;
        }
    }

    private static File importFile(File f, VaultCrypto.Meta m, java.util.function.LongConsumer progress) throws IOException {
        try (InputStream in = new FileInputStream(f)) { return importStream(in, m, progress); }
    }

    /** Best effort: overwrite then delete, so the clear copy does not stay on the flash. */
    private static boolean wipe(File f) {
        try (RandomAccessFile r = new RandomAccessFile(f, "rw")) {
            byte[] zeros = new byte[1 << 16];
            for (long left = r.length(); left > 0; left -= zeros.length) r.write(zeros, 0, (int) Math.min(zeros.length, left));
            r.getFD().sync();
        } catch (IOException ignored) { }
        return f.delete();
    }

    static final class Added { int ok, failed, notDeleted; String error; }

    /** Encrypts files from the gallery and removes the originals. */
    static Added add(Context c, Collection<File> files, String album, Archives.Progress p) {
        Added res = new Added();
        List<File> gone = new ArrayList<>();
        long total = 0, done = 0;
        for (File f : files) total += f.length();
        for (File f : files) {
            if (p.cancelled()) break;
            if (!f.isFile()) continue;
            final long base = done, tt = total;
            try {
                VaultCrypto.Meta m = new VaultCrypto.Meta();
                m.name = f.getName();
                m.album = album == null ? "" : album;
                File parent = f.getParentFile();
                m.origDir = parent == null ? "" : parent.getPath();
                m.date = f.lastModified();
                m.size = f.length();
                importFile(f, m, b -> p.step(base + b, tt, f.getName()));
                res.ok++;
                if (wipe(f)) gone.add(f); else res.notDeleted++;
            } catch (Exception e) {
                res.failed++;
                res.error = e.getMessage();
            }
            done += f.length();
        }
        Util.scan(c, gone.toArray(new File[0]));
        return res;
    }

    /** Encrypts files chosen with the system picker. The originals are removed when the provider allows it. */
    static Added addUris(Context c, List<Uri> uris, String album, Archives.Progress p) {
        Added res = new Added();
        int i = 0;
        for (Uri u : uris) {
            if (p.cancelled()) break;
            final int idx = i++;
            try {
                VaultCrypto.Meta m = new VaultCrypto.Meta();
                m.album = album == null ? "" : album;
                m.date = System.currentTimeMillis();
                try (android.database.Cursor q = c.getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
                    if (q != null && q.moveToFirst()) { m.name = q.getString(0); m.size = q.getLong(1); }
                }
                if (m.name == null || m.name.isEmpty()) m.name = "archivo_" + System.currentTimeMillis();
                final long size = Math.max(1, m.size);
                try (InputStream in = c.getContentResolver().openInputStream(u)) {
                    if (in == null) throw new IOException("No se pudo leer");
                    importStream(in, m, b -> p.step(Math.min(size, b), size, (idx + 1) + " de " + uris.size() + " · " + m.name));
                }
                res.ok++;
                try {
                    if (!android.provider.DocumentsContract.deleteDocument(c.getContentResolver(), u)) res.notDeleted++;
                } catch (Exception e) {
                    res.notDeleted++;
                }
            } catch (Exception e) {
                res.failed++;
                res.error = e.getMessage();
            }
        }
        return res;
    }

    /**
     * Decrypts files back to a normal folder (their old album when it exists). With remove=true they leave the vault.
     * A damaged file is reported and nothing partial is left behind.
     */
    static Added export(Context c, Collection<File> files, boolean remove, Archives.Progress p) {
        Added res = new Added();
        List<File> made = new ArrayList<>();
        long total = 0, done = 0;
        byte[] key = master;
        if (key == null) { res.failed = files.size(); res.error = "La bóveda está bloqueada"; return res; }
        for (File f : files) { VaultCrypto.Meta m = meta(f); if (m != null) total += m.size; }
        for (File f : files) {
            if (p.cancelled()) break;
            VaultCrypto.Meta m = meta(f);
            if (m == null) { res.failed++; continue; }
            File dir = m.origDir.isEmpty() ? Util.ALBUMS : new File(m.origDir);
            if (!dir.isDirectory() && !dir.mkdirs()) dir = Util.ALBUMS;
            dir.mkdirs();
            File target = Util.unique(dir, m.name);
            File tmp = new File(dir, "." + target.getName() + ".part");
            final long base = done, tt = Math.max(1, total);
            try (VaultCrypto.Reader r = new VaultCrypto.Reader(f, key);
                 OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[1 << 16];
                InputStream in = r.stream();
                long n = 0;
                for (int k; (k = in.read(buf)) > 0; ) {
                    out.write(buf, 0, k);
                    n += k;
                    p.step(base + n, tt, m.name);
                    if (p.cancelled()) throw new IOException("Cancelado");
                }
                out.flush();
                if (!tmp.renameTo(target)) throw new IOException("No se pudo guardar");
                target.setLastModified(m.date);
                made.add(target);
                res.ok++;
                if (remove) wipeCrypto(f);
            } catch (Exception e) {
                tmp.delete();
                res.failed++;
                res.error = e.getMessage();
            }
            done += m.size;
        }
        Util.scan(c, made.toArray(new File[0]));
        return res;
    }

    /** Destroys the file key inside the header first (so nothing can ever open it), then deletes the file. */
    private static void wipeCrypto(File f) {
        try (RandomAccessFile r = new RandomAccessFile(f, "rw")) {
            r.seek(0);
            r.write(VaultCrypto.random(VaultCrypto.HEADER));
            r.getFD().sync();
        } catch (IOException ignored) { }
        f.delete();
        synchronized (metas) { metas.remove(f.getName()); }
    }

    static void destroy(Collection<File> files) {
        for (File f : files) if (inVault(f)) wipeCrypto(f);
    }

    /** Moves files to the vault's own bin (still encrypted). */
    static void toTrash(Collection<File> files) {
        for (File f : files) {
            File t = new File(f.getPath().replaceAll("\\.avt$", ".del"));
            if (f.renameTo(t)) synchronized (metas) { metas.remove(f.getName()); }
        }
    }

    static void fromTrash(Collection<File> files) {
        for (File f : files) {
            File t = new File(f.getPath().replaceAll("\\.del$", ".avt"));
            f.renameTo(t);
        }
    }

    private static void cleanup() {
        // Items that stayed in the bin for 30 days go for good.
        long limit = System.currentTimeMillis() - 30L * 24 * 3600 * 1000;
        for (File f : files(".del")) if (f.lastModified() < limit) wipeCrypto(f);
    }

    // ---- Names and albums ----

    static boolean rename(File f, String name) {
        VaultCrypto.Meta m = meta(f);
        if (m == null || name.trim().isEmpty()) return false;
        VaultCrypto.Meta n = copy(m);
        n.name = name.trim().replace('/', '-');
        return save(f, n);
    }

    static boolean setAlbum(File f, String album) {
        VaultCrypto.Meta m = meta(f);
        if (m == null) return false;
        VaultCrypto.Meta n = copy(m);
        n.album = album;
        return save(f, n);
    }

    private static VaultCrypto.Meta copy(VaultCrypto.Meta m) {
        VaultCrypto.Meta n = new VaultCrypto.Meta();
        n.name = m.name; n.album = m.album; n.origDir = m.origDir; n.date = m.date; n.size = m.size;
        return n;
    }

    private static boolean save(File f, VaultCrypto.Meta n) {
        byte[] key = master;
        if (key == null) return false;
        try {
            VaultCrypto.writeMeta(f, key, n);
            synchronized (metas) { metas.put(f.getName(), n); }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static File albumsFile() { return new File(DIR, "albums.dat"); }

    /** Private albums: the names of the empty ones are kept in a small encrypted file. */
    static synchronized List<String> albums() {
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        byte[] key = master;
        if (key == null) return new ArrayList<>();
        try {
            File f = albumsFile();
            if (f.isFile()) {
                byte[] all = new byte[(int) f.length()];
                try (DataInputStream d = new DataInputStream(new FileInputStream(f))) { d.readFully(all); }
                byte[] txt = VaultCrypto.gcm(Cipher.DECRYPT_MODE, key, Arrays.copyOfRange(all, 0, 12), "ALB".getBytes())
                        .doFinal(all, 12, all.length - 12);
                for (String s : new String(txt, "UTF-8").split("\n")) if (!s.isEmpty()) names.add(s);
            }
        } catch (Exception ignored) { }
        for (File f : files(".avt")) {
            VaultCrypto.Meta m = meta(f);
            if (m != null && !m.album.isEmpty()) names.add(m.album);
        }
        return new ArrayList<>(names);
    }

    private static synchronized void saveAlbums(Collection<String> names) {
        byte[] key = master;
        if (key == null) return;
        try {
            byte[] iv = VaultCrypto.random(12);
            byte[] ct = VaultCrypto.gcm(Cipher.ENCRYPT_MODE, key, iv, "ALB".getBytes())
                    .doFinal(android.text.TextUtils.join("\n", names).getBytes("UTF-8"));
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            bo.write(iv);
            bo.write(ct);
            atomicWrite(albumsFile(), bo.toByteArray());
        } catch (Exception ignored) { }
    }

    static void addAlbum(String name) {
        List<String> all = albums();
        for (String s : all) if (s.equalsIgnoreCase(name)) return;
        all.add(name);
        saveAlbums(all);
    }

    static void renameAlbum(String from, String to) {
        for (File f : files(".avt")) {
            VaultCrypto.Meta m = meta(f);
            if (m != null && m.album.equals(from)) setAlbum(f, to);
        }
        List<String> all = albums();
        all.remove(from);
        if (!all.contains(to)) all.add(to);
        saveAlbums(all);
    }

    /** Deleting an album keeps its files (they go back to "sin álbum"). */
    static void deleteAlbum(String name) {
        for (File f : files(".avt")) {
            VaultCrypto.Meta m = meta(f);
            if (m != null && m.album.equals(name)) setAlbum(f, "");
        }
        List<String> all = albums();
        all.remove(name);
        saveAlbums(all);
    }

    // ---- Showing files without ever writing them in clear ----

    static VaultCrypto.Reader reader(File f) throws IOException { return new VaultCrypto.Reader(f, master); }

    /** Picture or video frame for the grid (side) or the viewer (maxSide), decrypted in memory only. */
    static Bitmap decode(File f, int side, boolean thumb) {
        byte[] key = master;
        if (key == null) return null;
        try (VaultCrypto.Reader r = new VaultCrypto.Reader(f, key)) {
            if (isVideo(f)) {
                MediaMetadataRetriever mm = new MediaMetadataRetriever();
                try {
                    mm.setDataSource(r);
                    Bitmap b = Build.VERSION.SDK_INT >= 27
                            ? mm.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, side, side)
                            : mm.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    return b;
                } finally {
                    try { mm.release(); } catch (Exception ignored) { }
                }
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(new BufferedInputStream(r.stream(), 1 << 16), null, o);
            int sample = 1;
            while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= side) sample *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            Bitmap b = BitmapFactory.decodeStream(new BufferedInputStream(r.stream(), 1 << 16), null, o);
            if (b == null) return null;
            try {
                ExifInterface ex = new ExifInterface(r.stream());
                int deg;
                switch (ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                    case 6: deg = 90; break;
                    case 3: deg = 180; break;
                    case 8: deg = 270; break;
                    default: deg = 0;
                }
                if (deg != 0) {
                    Matrix mx = new Matrix();
                    mx.postRotate(deg);
                    b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), mx, true);
                }
            } catch (Exception ignored) { }
            return b;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
