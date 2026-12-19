package com.duck.gallery;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.io.File;
import java.util.*;
import java.util.function.Consumer;

/** The vault: choose how to unlock it, unlock it, and see what is inside. It locks itself when you leave. */
public class VaultActivity extends Activity {
    private static final int RED = 0xFFFF6B6B, GREY = 0xFF999999;

    private android.content.BroadcastReceiver screenOff;
    private FrameLayout stage;
    private boolean internal, unlocked, selecting;
    private int fails;
    private final List<File> items = new ArrayList<>();
    private final Set<File> picked = new LinkedHashSet<>();

    // content screen
    private BaseAdapter adapter;
    private TextView title, cancel, empty;
    private View more;
    private LinearLayout bar;

    @Override protected void onCreate(Bundle state) {
        Look.apply(this);
        super.onCreate(state);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        Vault.relock = false;
        stage = new FrameLayout(this);
        stage.setFitsSystemWindows(true);
        setContentView(stage);
        screenOff = new android.content.BroadcastReceiver() {
            @Override public void onReceive(android.content.Context c, Intent i) {
                if (unlocked && Vault.lockOnScreenOff(VaultActivity.this)) finish();
            }
        };
        registerReceiver(screenOff, new android.content.IntentFilter(Intent.ACTION_SCREEN_OFF));
        if (Vault.has(this)) unlock(null);
        else if (getIntent().hasExtra("method")) enter(getIntent().getIntExtra("method", Vault.WORDS), false, null);
        else chooseMethod(false);
    }

    @Override protected void onResume() {
        super.onResume();
        internal = false;
        if (Vault.relock || (unlocked && Vault.expired())) {
            Vault.relock = false;
            finish();
            return;
        }
        Vault.back();
        if (unlocked && adapter != null) {
            items.clear();
            items.addAll(Vault.list());
            picked.retainAll(items);
            refreshContent();
        }
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (screenOff != null) { try { unregisterReceiver(screenOff); } catch (RuntimeException ignored) { } }
    }

    @Override protected void onStop() {
        super.onStop();
        if (!internal && !isFinishing()) Vault.left(); // leaving the app locks the vault after a few seconds
    }

    private int dp(float v) { return Ui.dp(this, v); }

    // ---- Setting up ----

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
        h.setTypeface(Typeface.DEFAULT_BOLD);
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
        unlocked = false;
        LinearLayout col = page(changing ? "Nuevo código" : "Crea tu bóveda", "Elige cómo quieres desbloquearla", false);
        col.addView(Ui.card(this, R.drawable.ic_letters, Ui.BLUE, "Palabras",
                "Una contraseña con letras o palabras", () -> enter(Vault.WORDS, changing, null)), -1, -2);
        col.addView(Ui.card(this, R.drawable.ic_hash, 0xFF9C5BE8, "Números",
                "Un PIN numérico", () -> enter(Vault.NUMBERS, changing, null)), -1, -2);
        col.addView(Ui.card(this, R.drawable.ic_dialpad, 0xFF10A8A0, "Patrón",
                "Une puntos como en Android", () -> enter(Vault.PATTERN, changing, null)), -1, -2);
        TextView note = Ui.text(this, "Los archivos quedan ocultos de la galería y de otras apps de fotos, "
                + "pero no se cifran. Si olvidas el código no hay forma de recuperarlo desde la app.",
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
        col.addView(input(method, s -> {
            if (valid(method, s)) confirm(method, s, changing);
            else enter(method, changing, method == Vault.PATTERN ? "Une al menos 4 puntos" : "Es demasiado corto");
        }));
    }

    private void confirm(int method, String first, boolean changing) {
        LinearLayout col = page("Repítelo", "Para estar seguros de que lo recuerdas", false);
        col.addView(input(method, s -> {
            if (s.equals(first)) {
                Vault.set(this, method, s);
                Util.toast(this, changing ? "Código cambiado" : "Bóveda creada");
                showContent();
            } else enter(method, changing, "No coinciden, inténtalo de nuevo");
        }));
    }

    // ---- Unlocking ----

    private void unlock(String error) {
        unlocked = false;
        int method = Vault.method(this);
        long wait = Vault.waitMs(this);
        String ask = method == Vault.WORDS ? "Escribe tu contraseña"
                : method == Vault.NUMBERS ? "Escribe tu PIN" : "Dibuja tu patrón";
        if (wait > 0) {
            page("Bóveda", "Demasiados intentos. Espera " + (wait / 1000 + 1) + " s", true);
            stage.postDelayed(() -> { if (!isDestroyed() && !unlocked) unlock(null); }, Math.min(wait, 1000) + 50);
            return;
        }
        LinearLayout col = page("Bóveda", error != null ? error : ask, error != null);
        col.addView(input(method, s -> {
            if (Vault.check(this, s)) {
                fails = 0;
                showContent();
            } else if (++fails >= 5) {
                fails = 0;
                Vault.lockFor(this, 30_000);
                unlock(null);
            } else unlock("Código incorrecto (" + fails + " de 5)");
        }));
    }

    // ---- The three ways to type a code ----

    private View input(int method, Consumer<String> done) {
        if (method == Vault.WORDS) return wordsInput(done);
        if (method == Vault.NUMBERS) return pinInput(done);
        return patternInput(done);
    }

    private View wordsInput(Consumer<String> done) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        e.setSingleLine(true);
        e.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        e.setTextColor(Look.text());
        e.setGravity(Gravity.CENTER);
        e.setTextSize(20);
        e.setPadding(dp(8), dp(10), dp(8), dp(10));
        e.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
        box.addView(e, new LinearLayout.LayoutParams(Math.min(dp(280), getResources().getDisplayMetrics().widthPixels - dp(80)), -2));
        Runnable go = () -> { if (e.length() > 0) done.accept(e.getText().toString()); };
        e.setOnEditorActionListener((v, id, ev) -> { go.run(); return true; });
        TextView button = Ui.pill(this, "Continuar", go);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(24);
        box.addView(button, lp);
        e.postDelayed(() -> {
            e.requestFocus();
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(e, 0);
        }, 250);
        return box;
    }

    private View pinInput(Consumer<String> done) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        StringBuilder pin = new StringBuilder();
        TextView dots = Ui.text(this, " ", 30, Look.text(), Gravity.CENTER);
        dots.setLetterSpacing(0.3f);
        box.addView(dots, new LinearLayout.LayoutParams(-1, dp(56)));
        String[] keys = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "✓"};
        for (int r = 0; r < 4; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER);
            for (int c = 0; c < 3; c++) {
                String k = keys[r * 3 + c];
                TextView key = Ui.text(this, k, 24, k.equals("✓") ? Color.WHITE : Look.text(), Gravity.CENTER);
                key.setBackground(Ui.round(this, k.equals("✓") ? Ui.BLUE : Look.card(), 36));
                key.setOnClickListener(v -> {
                    if (k.equals("⌫")) {
                        if (pin.length() > 0) pin.deleteCharAt(pin.length() - 1);
                    } else if (k.equals("✓")) {
                        if (pin.length() > 0) done.accept(pin.toString());
                    } else if (pin.length() < 12) pin.append(k);
                    StringBuilder shown = new StringBuilder();
                    for (int i = 0; i < pin.length(); i++) shown.append('●');
                    dots.setText(shown.length() == 0 ? " " : shown);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(72), dp(72));
                lp.setMargins(dp(8), dp(6), dp(8), dp(6));
                row.addView(key, lp);
            }
            box.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        return box;
    }

    private View patternInput(Consumer<String> done) {
        PatternView pv = new PatternView(this);
        pv.setOnDone(code -> pv.postDelayed(() -> { if (!isDestroyed()) done.accept(code); }, 200));
        return pv;
    }

    // ---- Inside the vault ----

    private void showContent() {
        unlocked = true;
        selecting = false;
        picked.clear();
        items.clear();
        items.addAll(Vault.list());
        stage.removeAllViews();

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(8), dp(4), dp(8), dp(4));
        head.addView(Ui.icon(this, R.drawable.ic_back, this::finish), dp(52), dp(52));
        title = Ui.text(this, "Bóveda", 22, Look.text(), Gravity.START);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        cancel = Ui.text(this, "Cancelar", 17, Look.text(), Gravity.CENTER);
        cancel.setTypeface(Typeface.DEFAULT_BOLD);
        cancel.setPadding(dp(16), dp(10), dp(16), dp(10));
        cancel.setOnClickListener(v -> { selecting = false; picked.clear(); refreshContent(); });
        head.addView(cancel);
        more = Ui.icon(this, R.drawable.ic_more, this::menu);
        head.addView(more, dp(52), dp(52));
        col.addView(head);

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

        empty = Ui.text(this, "La bóveda está vacía.\n\nEn la galería, selecciona fotos o videos, "
                + "toca «Más» y elige «Mover a la bóveda».", 15, GREY, Gravity.CENTER);
        empty.setPadding(dp(40), 0, dp(40), 0);
        stage.addView(empty, new FrameLayout.LayoutParams(-1, -1));

        bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        bar.setBackground(Ui.round(this, Look.bar(), 36));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, dp(68), Gravity.BOTTOM);
        lp.setMargins(dp(12), 0, dp(12), dp(10));
        stage.addView(bar, lp);
        refreshContent();
    }

    private void refreshContent() {
        title.setText(selecting ? picked.size() + (picked.size() == 1 ? " seleccionado" : " seleccionados") : Vault.name(this));
        cancel.setVisibility(selecting ? View.VISIBLE : View.GONE);
        more.setVisibility(selecting ? View.GONE : View.VISIBLE);
        empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        bar.setVisibility(selecting ? View.VISIBLE : View.GONE);
        bar.removeAllViews();
        if (selecting) {
            action("Sacar", R.drawable.ic_restore, () -> {
                Vault.restore(this, picked);
                Util.toast(this, "Devueltos a su álbum");
                reload();
            });
            action("Eliminar", R.drawable.ic_trash, () -> {
                if (Vault.useTrash(this)) {
                    Util.confirm(this, "¿Enviar lo seleccionado a la papelera?", () -> {
                        Store.trash(this, new ArrayList<>(picked));
                        Library.stale = true;
                        reload();
                    });
                } else {
                    Util.confirm(this, "¿Eliminar para siempre? No se puede recuperar.", () -> {
                        Vault.destroy(picked);
                        reload();
                    });
                }
            });
        }
        adapter.notifyDataSetChanged();
    }

    private void reload() {
        selecting = false;
        picked.clear();
        items.clear();
        items.addAll(Vault.list());
        refreshContent();
    }

    private void action(String name, int icon, Runnable run) {
        TextView t = Ui.text(this, name, 13, Look.text(), Gravity.CENTER);
        t.setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0);
        t.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(Look.text()));
        t.setPadding(0, dp(8), 0, dp(4));
        t.setAlpha(picked.isEmpty() ? 0.4f : 1f);
        t.setOnClickListener(v -> { if (!picked.isEmpty()) run.run(); });
        bar.addView(t, new LinearLayout.LayoutParams(0, -1, 1));
    }

    private void menu() {
        String[] names = {"Seleccionar", "Cambiar código", "Quitar la bóveda"};
        new Dlg(this).setItems(names, (d, i) -> {
            if (i == 0) {
                selecting = true;
                refreshContent();
            } else if (i == 1) chooseMethod(true);
            else if (!items.isEmpty()) Util.toast(this, "Primero saca los archivos de la bóveda");
            else Util.confirm(this, "¿Quitar la bóveda y su código?", () -> {
                Vault.clear(this);
                finish();
            });
        }).show();
    }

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
            }
            int size = getResources().getDisplayMetrics().widthPixels / 3 - dp(2);
            cell.setLayoutParams(new AbsListView.LayoutParams(size, size));
            File f = items.get(i);
            Thumbs.load(image, f, f.lastModified(), 320);
            badge.setVisibility(Util.isVideo(f) ? View.VISIBLE : View.GONE);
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
        if (selecting) {
            if (!picked.remove(f)) picked.add(f);
            refreshContent();
        } else {
            ViewerActivity.sequence = new ArrayList<>(items);
            internal = true;
            startActivity(new Intent(this, ViewerActivity.class).putExtra("path", f.getPath()));
        }
    }

    @Override public void onBackPressed() {
        if (selecting) { selecting = false; picked.clear(); refreshContent(); }
        else super.onBackPressed();
    }
}
