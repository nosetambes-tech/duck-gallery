package com.duck.gallery;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;

/**
 * The vault screen: unlock (code or fingerprint), browse the encrypted files, import, export, albums and security.
 * Nothing is ever shown from disk in clear: pictures are decrypted in memory, and the vault locks itself when you leave.
 */
public class VaultActivity extends Activity {
    private static final int RED = 0xFFFF6B6B, GREY = 0xFF999999, GREEN = 0xFF3DBE6B, IMPORT = 77;

    private android.content.BroadcastReceiver screenOff;
    private FrameLayout stage;
    private boolean internal, unlocked, selecting, trashMode, bioTried;
    private String album; // null = everything, "" = without album
    private final List<File> all = new ArrayList<>(), items = new ArrayList<>();
    private final Set<File> picked = new LinkedHashSet<>();

    // content screen
    private BaseAdapter adapter;
    private TextView title, cancel, empty, count;
    private View more, lockNow;
    private LinearLayout bar, chips;

    @Override protected void onCreate(Bundle state) {
        Look.apply(this);
        super.onCreate(state);
        Vault.init(this);
        if (Vault.secure(this)) getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        Vault.relock = false;
        Vault.opened();
        stage = new FrameLayout(this);
        stage.setFitsSystemWindows(true);
        setContentView(stage);
        screenOff = new android.content.BroadcastReceiver() {
            @Override public void onReceive(android.content.Context c, Intent i) {
                if (Vault.lockOnScreenOff(VaultActivity.this)) { Vault.lock(); finish(); }
            }
        };
        registerReceiver(screenOff, new android.content.IntentFilter(Intent.ACTION_SCREEN_OFF));
        if (Vault.has(this)) {
            if (Vault.isUnlocked()) showContent(false); else unlock(null);
        } else if (getIntent().hasExtra("method")) enter(getIntent().getIntExtra("method", Vault.WORDS), false, null);
        else chooseMethod(false);
    }

    @Override protected void onResume() {
        super.onResume();
        internal = false;
        if (unlocked && (Vault.relock || Vault.expired() || !Vault.isUnlocked())) {
            Vault.relock = false;
            finish();
            return;
        }
        Vault.back();
        if (unlocked && adapter != null) reload();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (screenOff != null) { try { unregisterReceiver(screenOff); } catch (RuntimeException ignored) { } }
        Vault.closed();
        if (isFinishing() && !Vault.anyOpen()) Vault.lock();
    }

    @Override protected void onStop() {
        super.onStop();
        if (!internal && !isFinishing()) Vault.left(); // leaving the app locks the vault
    }

    private int dp(float v) { return Ui.dp(this, v); }

    // ---- Pages ----

    private LinearLayout page(String heading, String sub, boolean error) {
        stage.removeAllViews();
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setPadding(dp(20), dp(64), dp(20), dp(24));
        ImageView lock = new ImageView(this);
        lock.setImageResource(R.drawable.ic_lock);
        lock.setColorFilter(Color.WHITE);
        lock.setPadding(dp(18), dp(18), dp(18), dp(18));
        lock.setBackground(Ui.round(this, Ui.BLUE, 36));
        col.addView(lock, dp(72), dp(72));
        TextView h = Ui.text(this, heading, 26, Look.text(), Gravity.CENTER);
        h.setTypeface(Look.bold());
        h.setPadding(0, dp(20), 0, 0);
        col.addView(h);
        TextView s = Ui.text(this, sub, 15, error ? RED : GREY, Gravity.CENTER);
        s.setPadding(0, dp(8), 0, dp(28));
        col.addView(s);
        scroll.addView(col, -1, -2);
        stage.addView(scroll, -1, -1);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(52), dp(52), Gravity.TOP | Gravity.START);
        lp.setMargins(dp(8), dp(8), 0, 0);
        stage.addView(Ui.icon(this, R.drawable.ic_back, this::finish), lp);
        return col;
    }

    private void chooseMethod(boolean changing) {
        LinearLayout col = page(changing ? "Nuevo código" : "Crea tu bóveda", "Elige cómo quieres desbloquearla", false);
        col.addView(Ui.card(this, R.drawable.ic_letters, Ui.BLUE, "Palabras",
                "Una contraseña con letras o palabras", () -> enter(Vault.WORDS, changing, null)), -1, -2);
        col.addView(Ui.card(this, R.drawable.ic_hash, 0xFF9C5BE8, "Números",
                "Un PIN numérico", () -> enter(Vault.NUMBERS, changing, null)), -1, -2);
        col.addView(Ui.card(this, R.drawable.ic_dialpad, 0xFF10A8A0, "Patrón",
                "Une puntos como en Android", () -> enter(Vault.PATTERN, changing, null)), -1, -2);
        TextView note = Ui.text(this, "Los archivos se cifran de verdad (AES-256) y se guardan en la memoria privada de la app. "
                + "No hay puerta trasera: si olvidas el código y no tienes la huella activada, nadie puede recuperarlos, ni siquiera Archivitos.",
                13, GREY, Gravity.CENTER);
        note.setPadding(dp(12), dp(24), dp(12), 0);
        col.addView(note);
    }

    private static String rule(int method) {
        return method == Vault.WORDS ? "Escribe una palabra o frase de 4 caracteres o más"
                : method == Vault.NUMBERS ? "Elige un PIN de 4 a 12 dígitos"
                : "Dibuja un patrón con al menos 4 puntos";
    }

    private static boolean valid(int method, String s) {
        return method == Vault.NUMBERS ? s.length() >= 4 && s.length() <= 12 : s.length() >= 4;
    }

    private void enter(int method, boolean changing, String error) {
        LinearLayout col = page("Nuevo código", error != null ? error : rule(method), error != null);
        col.addView(SecretInput.create(this, method, s -> {
            if (valid(method, s)) confirm(method, s, changing);
            else enter(method, changing, method == Vault.PATTERN ? "Une al menos 4 puntos" : "Es demasiado corto");
        }));
    }

    private void confirm(int method, String first, boolean changing) {
        LinearLayout col = page("Repítelo", "Para estar seguros de que lo recuerdas", false);
        col.addView(SecretInput.create(this, method, s -> {
            if (!s.equals(first)) { enter(method, changing, "No coinciden, inténtalo de nuevo"); return; }
            page(changing ? "Cambiando el código" : "Creando tu bóveda", "Generando las claves de cifrado…", false);
            new Thread(() -> {
                String err = null;
                try {
                    if (changing) Vault.changeCode(this, method, s); else Vault.create(this, method, s);
                } catch (Exception e) {
                    err = e.getMessage() == null ? "error" : e.getMessage();
                }
                final String fail = err;
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    if (fail != null) { enter(method, changing, "No se pudo crear: " + fail); return; }
                    Util.toast(this, changing ? "Código cambiado" : "Bóveda creada");
                    unlocked = true;
                    if (!changing && Vault.bioAvailable(this)) offerBio(); else showContent(true);
                });
            }).start();
        }));
    }

    private void offerBio() {
        new Dlg(this).setTitle("¿Usar tu huella?").setIcon(R.drawable.ic_lock)
                .setMessage("Puedes abrir la bóveda con la huella o la biometría del teléfono además del código. "
                        + "Si cambias las huellas del teléfono tendrás que volver a activarla.")
                .setCancelable(false)
                .setPositiveButton("Activar", (d, w) -> Vault.bioEnable(this, (ok, msg) -> {
                    if (msg != null) Util.toast(this, msg);
                    showContent(true);
                }))
                .setNegativeButton("Ahora no", (d, w) -> showContent(true)).show();
    }

    // ---- Unlocking ----

    private void unlock(String error) {
        unlocked = false;
        int method = Vault.method(this);
        long wait = Vault.waitMs(this);
        String ask = method == Vault.WORDS ? "Escribe tu contraseña"
                : method == Vault.NUMBERS ? "Escribe tu PIN" : "Dibuja tu patrón";
        if (wait > 0) {
            page(Vault.name(this), "Demasiados intentos. Espera " + (wait / 1000 + 1) + " s", true);
            stage.postDelayed(() -> { if (!isDestroyed() && !unlocked) unlock(null); }, Math.min(wait, 1000) + 50);
            return;
        }
        LinearLayout col = page(Vault.name(this), error != null ? error : ask, error != null);
        col.addView(SecretInput.create(this, method, s -> {
            page(Vault.name(this), "Verificando…", false);
            new Thread(() -> {
                int r = Vault.unlock(this, s);
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    if (r == Vault.OK) afterUnlock();
                    else if (r == Vault.LOST) lost();
                    else if (r == Vault.WAIT) unlock(null);
                    else if (r == Vault.WRONG) {
                        int left = 5 - Vault.fails(this);
                        unlock(Vault.waitMs(this) > 0 ? null : "Código incorrecto (" + Math.max(1, 5 - left) + " de 5)");
                    } else unlock("No se pudo desbloquear");
                });
            }).start();
        }));
        if (Vault.bioEnabled(this)) {
            TextView b = Ui.pill(this, "Usar huella", this::bio);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.topMargin = dp(24);
            col.addView(b, lp);
            if (!bioTried) { bioTried = true; stage.post(this::bio); }
        }
    }

    private void bio() {
        Vault.bioUnlock(this, (ok, msg) -> {
            if (isDestroyed()) return;
            if (ok) afterUnlock();
            else if (msg != null) Util.toast(this, msg);
        });
    }

    private void lost() {
        LinearLayout col = page("No se puede abrir", "La clave que protegía esta bóveda en el teléfono ya no existe "
                + "(por ejemplo, tras restaurar o reinstalar). Los archivos cifrados no se pueden recuperar: "
                + "no hay copia de la clave ni puerta trasera.", true);
        col.addView(Ui.pill(this, "Borrar la bóveda y empezar de nuevo", () ->
                Util.confirm(this, "Se borrarán para siempre todos los archivos cifrados de la bóveda. ¿Continuar?", () -> {
                    Vault.reset(this);
                    chooseMethod(false);
                })));
    }

    private void afterUnlock() {
        unlocked = true;
        List<File> old = Vault.legacyFiles();
        if (old.isEmpty()) {
            Vault.migrate(this, new Archives.Progress() {
                public void step(long d, long t, String n) { }
                public boolean cancelled() { return false; }
            }); // just forgets the old code hash
            showContent(true);
            return;
        }
        final int[] failed = {0};
        Work.run(this, "Cifrando tu bóveda anterior…", p -> failed[0] = Vault.migrate(this, p), err -> {
            Util.toast(this, failed[0] == 0 && err == null ? "Tu bóveda ahora está cifrada"
                    : "Algunos archivos no se pudieron cifrar y siguen en la bóveda anterior. Se intentará de nuevo al abrirla.");
            showContent(true);
        });
    }

    // ---- Inside the vault ----

    private void showContent(boolean animate) {
        unlocked = true;
        selecting = false;
        trashMode = false;
        album = null;
        picked.clear();
        stage.removeAllViews();

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(8), dp(4), dp(8), dp(4));
        head.addView(Ui.icon(this, R.drawable.ic_menu, this::drawer), dp(52), dp(52));
        title = Ui.text(this, "Bóveda", 22, Look.text(), Gravity.START);
        title.setTypeface(Look.bold());
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        cancel = Ui.text(this, "Cancelar", 17, Look.text(), Gravity.CENTER);
        cancel.setTypeface(Look.bold());
        cancel.setPadding(dp(16), dp(10), dp(16), dp(10));
        cancel.setOnClickListener(v -> { selecting = false; picked.clear(); refreshContent(); });
        head.addView(cancel);
        lockNow = Ui.icon(this, R.drawable.ic_lock, () -> { Vault.lock(); finish(); });
        head.addView(lockNow, dp(52), dp(52));
        more = Ui.icon(this, R.drawable.ic_more, this::menu);
        head.addView(more, dp(52), dp(52));
        col.addView(head);

        // Protected indicator and counters
        LinearLayout status = new LinearLayout(this);
        status.setGravity(Gravity.CENTER_VERTICAL);
        status.setPadding(dp(14), dp(8), dp(14), dp(8));
        status.setBackground(Ui.round(this, Look.card(), 18));
        TextView dot = Ui.text(this, "●", 12, GREEN, Gravity.CENTER);
        status.addView(dot);
        TextView prot = Ui.text(this, "  Protegida · cifrado AES-256", 13, Look.text(), Gravity.START);
        status.addView(prot, new LinearLayout.LayoutParams(0, -2, 1));
        count = Ui.text(this, "", 13, GREY, Gravity.END);
        status.addView(count);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.setMargins(dp(14), 0, dp(14), dp(6));
        col.addView(status, sl);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        chips = new LinearLayout(this);
        chips.setPadding(dp(10), 0, dp(10), dp(6));
        hs.addView(chips);
        col.addView(hs, new LinearLayout.LayoutParams(-1, -2));

        GridView grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setHorizontalSpacing(dp(2));
        grid.setVerticalSpacing(dp(2));
        grid.setClipToPadding(false);
        grid.setPadding(0, 0, 0, dp(96));
        adapter = new Cells();
        grid.setAdapter(adapter);
        col.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));
        stage.addView(col, -1, -1);

        empty = Ui.text(this, "", 15, GREY, Gravity.CENTER);
        empty.setPadding(dp(40), dp(120), dp(40), 0);
        stage.addView(empty, new FrameLayout.LayoutParams(-1, -1));

        bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        bar.setBackground(Ui.round(this, Look.bar(), 36));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, dp(68), Gravity.BOTTOM);
        lp.setMargins(dp(12), 0, dp(12), dp(10));
        stage.addView(bar, lp);
        reload();

        if (animate) {
            col.setAlpha(0f);
            col.setTranslationY(dp(40));
            col.animate().alpha(1f).translationY(0).setStartDelay(150).setDuration(380).start();
            ImageView badge = new ImageView(this);
            badge.setImageResource(R.drawable.ic_check);
            badge.setColorFilter(Color.WHITE);
            badge.setPadding(dp(22), dp(22), dp(22), dp(22));
            badge.setBackground(Ui.round(this, GREEN, 50));
            stage.addView(badge, new FrameLayout.LayoutParams(dp(100), dp(100), Gravity.CENTER));
            badge.setScaleX(0.4f);
            badge.setScaleY(0.4f);
            badge.animate().scaleX(1.1f).scaleY(1.1f).setDuration(260).withEndAction(() ->
                    badge.animate().alpha(0f).scaleX(1.5f).scaleY(1.5f).setStartDelay(120).setDuration(300)
                            .withEndAction(() -> stage.removeView(badge)).start()).start();
        }
    }

    private void reload() {
        selecting = false;
        picked.clear();
        all.clear();
        all.addAll(Vault.list(trashMode));
        applyAlbum();
        refreshContent();
    }

    private void applyAlbum() {
        items.clear();
        for (File f : all) {
            if (album == null || trashMode) { items.add(f); continue; }
            VaultCrypto.Meta m = Vault.meta(f);
            if (m != null && m.album.equals(album)) items.add(f);
        }
        picked.retainAll(items);
    }

    private void chipRow() {
        chips.removeAllViews();
        if (trashMode) return;
        chips.addView(chip("Todo", album == null, () -> { album = null; applyAlbum(); refreshContent(); }, null));
        boolean hasLoose = false;
        for (File f : all) { VaultCrypto.Meta m = Vault.meta(f); if (m != null && m.album.isEmpty()) { hasLoose = true; break; } }
        List<String> albums = Vault.albums();
        if (hasLoose && !albums.isEmpty())
            chips.addView(chip("Sin álbum", "".equals(album), () -> { album = ""; applyAlbum(); refreshContent(); }, null));
        for (String a : albums)
            chips.addView(chip(a, a.equals(album), () -> { album = a; applyAlbum(); refreshContent(); }, () -> albumMenu(a)));
        chips.addView(chip("＋ Álbum", false, this::newAlbum, null));
    }

    private View chip(String label, boolean on, Runnable tap, Runnable hold) {
        TextView t = Ui.text(this, label, 14, on ? Color.WHITE : Look.text(), Gravity.CENTER);
        t.setPadding(dp(16), dp(8), dp(16), dp(8));
        t.setBackground(Ui.round(this, on ? Ui.BLUE : Look.card(), 20));
        t.setOnClickListener(v -> tap.run());
        if (hold != null) t.setOnLongClickListener(v -> { hold.run(); return true; });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(dp(4), 0, dp(4), 0);
        t.setLayoutParams(lp);
        return t;
    }

    private void newAlbum() {
        Util.ask(this, "Nuevo álbum privado", "", s -> {
            String n = s.trim();
            if (n.isEmpty()) return;
            Vault.addAlbum(n);
            album = n;
            applyAlbum();
            refreshContent();
        });
    }

    private void albumMenu(String name) {
        new Dlg(this).setTitle(name).setIcon(R.drawable.ic_folder)
                .setItems(new CharSequence[]{"Renombrar álbum", "Eliminar álbum (los archivos se quedan)"}, (d, i) -> {
                    if (i == 0) Util.ask(this, "Renombrar álbum", name, s -> {
                        if (s.trim().isEmpty()) return;
                        Vault.renameAlbum(name, s.trim());
                        if (name.equals(album)) album = s.trim();
                        reload();
                    });
                    else Util.confirm(this, "¿Eliminar el álbum «" + name + "»? Sus archivos pasan a «Sin álbum».", () -> {
                        Vault.deleteAlbum(name);
                        if (name.equals(album)) album = null;
                        reload();
                    });
                }).show();
    }

    private void refreshContent() {
        int videos = 0;
        for (File f : all) if (Vault.isVideo(f)) videos++;
        int photos = all.size() - videos;
        count.setText(photos + (photos == 1 ? " foto" : " fotos") + " · " + videos + (videos == 1 ? " video" : " videos"));
        title.setText(selecting ? picked.size() + (picked.size() == 1 ? " seleccionado" : " seleccionados")
                : trashMode ? "Papelera" : Vault.name(this));
        cancel.setVisibility(selecting ? View.VISIBLE : View.GONE);
        more.setVisibility(selecting ? View.GONE : View.VISIBLE);
        lockNow.setVisibility(selecting ? View.GONE : View.VISIBLE);
        empty.setText(trashMode ? "La papelera de la bóveda está vacía." : all.isEmpty()
                ? "La bóveda está vacía.\n\nToca ⋮ → «Importar» o, en la galería, selecciona fotos o videos (o importa cualquier archivo: documentos, audios, PDF…), "
                + "toca «Más» y elige «Mover a la bóveda». Se cifran al entrar."
                : "No hay archivos en este álbum.");
        empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        chipRow();
        bar.setVisibility(selecting ? View.VISIBLE : View.GONE);
        bar.removeAllViews();
        if (selecting) {
            if (trashMode) {
                action("Restaurar", R.drawable.ic_restore, () -> { Vault.fromTrash(new ArrayList<>(picked)); reload(); });
                action("Eliminar", R.drawable.ic_trash, () -> Util.confirm(this, "¿Eliminar para siempre? No se puede recuperar.", () -> {
                    Vault.destroy(new ArrayList<>(picked));
                    reload();
                }));
            } else {
                action("Sacar", R.drawable.ic_restore, () -> export(true));
                action("Exportar", R.drawable.ic_copy, () -> export(false));
                action("Álbum", R.drawable.ic_folder, this::moveToAlbum);
                if (picked.size() == 1) action("Nombre", R.drawable.ic_edit, this::renameOne);
                action("Eliminar", R.drawable.ic_trash, this::deletePicked);
            }
        }
        adapter.notifyDataSetChanged();
    }

    private void action(String name, int icon, Runnable run) {
        TextView t = Ui.text(this, name, 12, Look.text(), Gravity.CENTER);
        t.setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0);
        t.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(Look.text()));
        t.setPadding(0, dp(8), 0, dp(4));
        t.setAlpha(picked.isEmpty() ? 0.4f : 1f);
        t.setOnClickListener(v -> { if (!picked.isEmpty()) run.run(); });
        bar.addView(t, new LinearLayout.LayoutParams(0, -1, 1));
    }

    private void export(boolean remove) {
        final List<File> files = new ArrayList<>(picked);
        VaultAuth.exportWarn(this, remove, () -> {
            final Vault.Added[] res = new Vault.Added[1];
            Work.run(this, "Desencriptando…", p -> res[0] = Vault.export(this, files, remove, p), err -> {
                Vault.Added r = res[0];
                Library.stale = true;
                String msg = r == null ? "No se pudo exportar" : r.ok + (remove ? " devueltos a su álbum" : " copias exportadas")
                        + (r.failed > 0 ? " · " + r.failed + " fallaron" + (r.error != null ? " (" + r.error + ")" : "") : "");
                Util.toast(this, msg);
                reload();
            });
        });
    }

    private void deletePicked() {
        final List<File> files = new ArrayList<>(picked);
        if (Vault.useTrash(this)) {
            Util.confirm(this, "¿Enviar lo seleccionado a la papelera de la bóveda? Se borra solo a los 30 días.", () -> {
                Vault.toTrash(files);
                reload();
            });
        } else {
            Util.confirm(this, "¿Eliminar para siempre? No se puede recuperar.", () -> {
                Vault.destroy(files);
                reload();
            });
        }
    }

    private void moveToAlbum() {
        List<String> names = new ArrayList<>();
        names.add("Sin álbum");
        names.addAll(Vault.albums());
        names.add("＋ Nuevo álbum…");
        final List<File> files = new ArrayList<>(picked);
        new Dlg(this).setTitle("Mover a un álbum").setIcon(R.drawable.ic_folder)
                .setItems(names.toArray(new CharSequence[0]), (d, i) -> {
                    if (i == names.size() - 1) {
                        Util.ask(this, "Nuevo álbum privado", "", s -> {
                            if (s.trim().isEmpty()) return;
                            Vault.addAlbum(s.trim());
                            for (File f : files) Vault.setAlbum(f, s.trim());
                            reload();
                        });
                    } else {
                        for (File f : files) Vault.setAlbum(f, i == 0 ? "" : names.get(i));
                        reload();
                    }
                }).show();
    }

    private void renameOne() {
        File f = picked.iterator().next();
        Util.ask(this, "Renombrar", Vault.nameOf(f), s -> {
            if (!Vault.rename(f, s)) Util.toast(this, "No se pudo renombrar");
            reload();
        });
    }

    // ---- Menus ----

    private final SideDrawer drawer = new SideDrawer(this);

    private void importPick() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        internal = true;
        startActivityForResult(pick, IMPORT);
    }

    private void drawer() {
        int trash = Vault.list(true).size();
        drawer.open("Bóveda", d -> {
            d.entry(R.drawable.ic_photos, "Todo", album == null && !trashMode, () -> { trashMode = false; album = null; reload(); });
            d.entry(R.drawable.ic_trash, "Papelera" + (trash > 0 ? " (" + trash + ")" : ""), trashMode, () -> { trashMode = true; album = null; reload(); });
            d.section("Crear y añadir");
            d.entry(R.drawable.ic_download, "Importar archivos", false, this::importPick);
            d.entry(R.drawable.ic_add, "Nuevo álbum privado", false, this::newAlbum);
            d.entry(R.drawable.ic_check, "Seleccionar", false, () -> { selecting = true; refreshContent(); });
            d.section("Protección");
            d.entry(R.drawable.ic_lock, "Seguridad", false, this::security);
            d.entry(R.drawable.ic_lock, "Bloquear ahora", false, () -> { Vault.lock(); finish(); });
        });
    }

    private void menu() {
        int trash = Vault.list(true).size();
        String[] names = {"Seleccionar", "Importar archivos", "Nuevo álbum privado",
                trashMode ? "Volver a la bóveda" : "Papelera de la bóveda" + (trash > 0 ? " (" + trash + ")" : ""),
                "Seguridad", "Quitar la bóveda"};
        new Dlg(this).setTitle(Vault.name(this)).setIcon(R.drawable.ic_lock).setItems(names, (d, i) -> {
            if (i == 0) {
                selecting = true;
                refreshContent();
            } else if (i == 1) {
                Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                internal = true;
                startActivityForResult(pick, IMPORT);
            } else if (i == 2) newAlbum();
            else if (i == 3) { trashMode = !trashMode; album = null; reload(); }
            else if (i == 4) security();
            else if (!Vault.list().isEmpty() || trash > 0) Util.toast(this, "Primero saca o elimina los archivos de la bóveda");
            else Util.confirm(this, "¿Quitar la bóveda y su código?", () -> {
                Vault.clear(this);
                finish();
            });
        }).show();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request != IMPORT || result != RESULT_OK || data == null) return;
        final List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        if (uris.isEmpty()) return;
        final String target = album != null && !trashMode ? album : "";
        final Vault.Added[] res = new Vault.Added[1];
        Work.run(this, "Cifrando…", p -> res[0] = Vault.addUris(this, uris, target, p), err -> {
            Vault.Added r = res[0];
            Library.stale = true;
            Util.toast(this, r == null ? "No se pudo importar" : r.ok + " cifrados"
                    + (r.failed > 0 ? " · " + r.failed + " fallaron" + (r.error != null ? " (" + r.error + ")" : "") : "")
                    + (r.notDeleted > 0 ? " · bórralos de su carpeta original: ese origen no permitió borrarlos" : ""));
            reload();
        });
    }

    private void security() {
        boolean bioOn = Vault.bioEnabled(this), bioOk = Vault.bioAvailable(this);
        long d = Vault.lockDelay() / 1000;
        String[] names = {
                "Cambiar código o tipo de bloqueo",
                bioOn ? "Huella: activada (toca para desactivar)" : bioOk ? "Huella: desactivada (toca para activar)" : "Huella: no disponible en este teléfono",
                "Bloquear al salir de la app: " + (d == 0 ? "al instante" : d + " segundos"),
                "Bloquear al apagar la pantalla: " + (Vault.lockOnScreenOff(this) ? "sí" : "no"),
                "Bloquear capturas de pantalla: " + (Vault.secure(this) ? "sí" : "no"),
                "Cómo se protegen tus archivos"};
        new Dlg(this).setTitle("Seguridad").setIcon(R.drawable.ic_lock).setItems(names, (dlg, i) -> {
            if (i == 0) VaultAuth.confirm(this, "Confirma tu código actual", () -> chooseMethod(true));
            else if (i == 1) {
                if (bioOn) { Vault.bioDisable(this); Util.toast(this, "Huella desactivada"); security(); }
                else if (bioOk) Vault.bioEnable(this, (ok, msg) -> { if (msg != null) Util.toast(this, msg); security(); });
                else Util.toast(this, "Este teléfono no tiene biometría fuerte configurada");
            } else if (i == 2) {
                new Dlg(this).setTitle("Bloquear al salir").setSingleChoiceItems(new CharSequence[]{"Al instante", "5 segundos", "30 segundos"},
                        d == 0 ? 0 : d == 5 ? 1 : 2, (x, k) -> { Vault.setLockDelay(k == 0 ? 0 : k == 1 ? 5 : 30); security(); }).show();
            } else if (i == 3) { Vault.setLockOnScreenOff(this, !Vault.lockOnScreenOff(this)); security(); }
            else if (i == 4) {
                boolean on = !Vault.secure(this);
                Vault.setSecure(this, on);
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
                security();
            } else new Dlg(this).setTitle("Cómo se protegen").setIcon(R.drawable.ic_info)
                    .setMessage("• Cada foto o video se cifra con AES-256-GCM y una clave propia; la integridad se verifica al abrirlo.\n"
                            + "• Las claves nunca se guardan en claro: la clave maestra va protegida por tu código y por el Keystore de Android.\n"
                            + "• " + Vault.keyInfo() + ".\n"
                            + "• Los archivos viven en la memoria privada de la app, con nombres al azar. Otras apps no pueden verlos.\n"
                            + "• Se descifran solo en memoria al mirarlos; no se crean copias ni miniaturas en disco.\n"
                            + "• Si olvidas el código y no tienes la huella, no hay forma de recuperar los archivos. No existe puerta trasera.")
                    .setPositiveButton("Entendido", null).show();
        }).setNegativeButton("Cerrar", null).show();
    }

    // ---- Grid ----

    private final class Cells extends BaseAdapter {
        public int getCount() { return items.size(); }
        public Object getItem(int i) { return items.get(i); }
        public long getItemId(int i) { return i; }

        public View getView(int i, View old, ViewGroup parent) {
            FrameLayout cell;
            ImageView image;
            TextView mark, badge;
            if (old instanceof FrameLayout) {
                cell = (FrameLayout) old;
                image = (ImageView) cell.getChildAt(0);
                badge = (TextView) cell.getChildAt(1);
                mark = (TextView) cell.getChildAt(2);
            } else {
                cell = new FrameLayout(VaultActivity.this);
                cell.setBackgroundColor(Look.card());
                image = new ImageView(VaultActivity.this);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                cell.addView(image, -1, -1);
                badge = Ui.text(VaultActivity.this, "▶", 12, Color.WHITE, Gravity.CENTER);
                badge.setBackground(Ui.round(VaultActivity.this, 0x99000000, 10));
                badge.setPadding(dp(7), dp(2), dp(7), dp(2));
                FrameLayout.LayoutParams b = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
                b.setMargins(0, 0, dp(4), dp(4));
                cell.addView(badge, b);
                mark = Ui.text(VaultActivity.this, "", 15, Color.BLACK, Gravity.CENTER);
                FrameLayout.LayoutParams m = new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.TOP | Gravity.START);
                m.setMargins(dp(8), dp(8), 0, 0);
                cell.addView(mark, m);
                TextView label = Ui.text(VaultActivity.this, "", 12, Look.text(), Gravity.CENTER);
                label.setPadding(dp(6), dp(30), dp(6), dp(4));
                cell.addView(label, new FrameLayout.LayoutParams(-1, -1));
            }
            int size = getResources().getDisplayMetrics().widthPixels / 3 - dp(2);
            cell.setLayoutParams(new AbsListView.LayoutParams(size, size));
            File f = items.get(i);
            TextView label = (TextView) cell.getChildAt(3);
            if (Vault.isMedia(f)) {
                label.setVisibility(View.GONE);
                Thumbs.load(image, f, f.lastModified(), 320);
            } else {
                // documents, audio and other files: no picture, just the type and the name
                image.setTag(null);
                image.setImageDrawable(null);
                String n = Vault.nameOf(f);
                int dot = n.lastIndexOf('.');
                String ext = dot >= 0 && dot < n.length() - 1 ? n.substring(dot + 1).toUpperCase(Locale.ROOT) : "?";
                label.setText(ext + "\n" + n);
                label.setMaxLines(4);
                label.setEllipsize(android.text.TextUtils.TruncateAt.END);
                label.setVisibility(View.VISIBLE);
            }
            badge.setVisibility(Vault.isVideo(f) ? View.VISIBLE : View.GONE);
            mark.setVisibility(selecting ? View.VISIBLE : View.GONE);
            boolean on = picked.contains(f);
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            g.setColor(on ? Color.WHITE : 0x22000000);
            g.setStroke(dp(2), Color.WHITE);
            mark.setBackground(g);
            mark.setText(on ? "✓" : "");
            cell.setOnClickListener(v -> tap(f));
            cell.setOnLongClickListener(v -> { selecting = true; tap(f); return true; });
            return cell;
        }
    }

    private void tap(File f) {
        if (selecting || trashMode) {
            selecting = true;
            if (!picked.remove(f)) picked.add(f);
            if (picked.isEmpty() && !trashMode) selecting = false;
            refreshContent();
        } else {
            internal = true;
            if (!Vault.isMedia(f)) { VaultFileActivity.open(this, f); return; }
            List<File> media = new ArrayList<>();
            for (File x : items) if (Vault.isMedia(x)) media.add(x);
            ViewerActivity.sequence = media;
            startActivity(new Intent(this, ViewerActivity.class).putExtra("path", f.getPath()));
        }
    }

    @Override public void onBackPressed() {
        if (drawer.isOpen()) drawer.close();
        else if (selecting) { selecting = false; picked.clear(); refreshContent(); }
        else if (trashMode) { trashMode = false; reload(); }
        else super.onBackPressed();
    }
}
