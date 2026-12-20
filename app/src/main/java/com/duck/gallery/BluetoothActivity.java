package com.duck.gallery;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.*;

/** Send and receive files with another phone over Bluetooth. */
public class BluetoothActivity extends Activity implements BtHub.Listener {
    private static final int REQ_PERM = 77, REQ_ENABLE = 78, REQ_VISIBLE = 79, REQ_MEDIA = 41, REQ_FILES = 42, REQ_TREE = 43, REQ_GALLERY = 44;
    private static final int GREEN = 0xFF43A047, RED = 0xFFE0434B, GREY = 0xFF999999;

    static final class Pick {
        String label;
        long size;
        boolean folder;
        final List<BtProto.Item> items = new ArrayList<>();
    }

    private static final class Dev {
        BluetoothDevice d;
        String name, addr;
        boolean bonded;
    }

    private BluetoothAdapter adapter;
    private LinearLayout body;
    private int mode;                       // 0 send, 1 receive
    private final List<Pick> picks = new ArrayList<>();
    private final Map<String, Dev> devs = new LinkedHashMap<>();
    private final Set<String> connected = new HashSet<>();
    private String target;                  // address of the chosen device
    private boolean scanning;
    private Runnable afterPerm, afterOn;
    private Dialog askDlg;
    private String lastKey = "";
    private AnimatorSet pulse;
    private boolean registered;

    // transfer card
    private TextView tvTitle, tvFile, tvPct, tvSizes, tvSpeed;
    private LinearLayout barBox;
    private View barFill, barRest;

    private int dp(float v) { return Ui.dp(this, v); }

    // ------------------------------------------------------------------ lifecycle

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        BtHub.init(this);
        adapter = BluetoothAdapter.getDefaultAdapter();
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFitsSystemWindows(true);
        page.setBackgroundColor(Look.background());
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(4), dp(8), dp(4), 0);
        head.addView(Ui.icon(this, R.drawable.ic_back, this::finish), dp(48), dp(48));
        TextView t = Ui.text(this, "Bluetooth", 24, Look.text(), Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        head.addView(Ui.icon(this, R.drawable.ic_history, () -> startActivity(new Intent(this, BtHistoryActivity.class))), dp(48), dp(48));
        page.addView(head);
        ScrollView sv = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(8), dp(16), dp(32));
        sv.addView(body, -1, -2);
        page.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(page);
        handle(getIntent());
        build();
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); handle(i); build(); }

    private void handle(Intent i) {
        String[] paths = i == null ? null : i.getStringArrayExtra("paths");
        if (paths == null) return;
        i.removeExtra("paths");
        mode = 0;
        List<File> fs = new ArrayList<>();
        for (String p : paths) fs.add(new File(p));
        addFiles(fs);
    }

    @Override protected void onResume() {
        super.onResume();
        BtHub.ui = this;
        if (!registered) {
            IntentFilter f = new IntentFilter();
            f.addAction(BluetoothDevice.ACTION_FOUND);
            f.addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED);
            f.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
            f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
            f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
            f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
            f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
            registerReceiver(radio, f);
            registered = true;
        }
        loadBonded();
        build();
    }

    @Override protected void onPause() {
        super.onPause();
        if (BtHub.ui == this) BtHub.ui = null;
        if (registered) { try { unregisterReceiver(radio); } catch (RuntimeException ignored) { } registered = false; }
        stopPulse();
        try { if (adapter != null && scanning && BtHub.granted(this)) adapter.cancelDiscovery(); } catch (RuntimeException ignored) { }
        scanning = false;
        if (askDlg != null) { askDlg.dismiss(); askDlg = null; }
    }

    // ------------------------------------------------------------------ radio events

    private final BroadcastReceiver radio = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent in) {
            String a = in.getAction();
            BluetoothDevice d = in.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (BluetoothDevice.ACTION_FOUND.equals(a) && d != null) { remember(d); lastKey = ""; build(); }
            else if (BluetoothAdapter.ACTION_DISCOVERY_STARTED.equals(a)) { scanning = true; lastKey = ""; build(); }
            else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(a)) { scanning = false; lastKey = ""; build(); }
            else if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(a) && d != null) { remember(d); lastKey = ""; build(); }
            else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(a) && d != null) { connected.add(d.getAddress()); lastKey = ""; build(); }
            else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(a) && d != null) { connected.remove(d.getAddress()); lastKey = ""; build(); }
            else if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(a)) { loadBonded(); lastKey = ""; build(); }
        }
    };

    private void remember(BluetoothDevice d) {
        Dev v = devs.get(d.getAddress());
        if (v == null) { v = new Dev(); devs.put(d.getAddress(), v); }
        v.d = d;
        v.addr = d.getAddress();
        try {
            String n = d.getName();
            if (n != null && !n.isEmpty()) v.name = n;
            v.bonded = d.getBondState() == BluetoothDevice.BOND_BONDED;
        } catch (SecurityException ignored) { }
        if (v.name == null) v.name = v.addr;
    }

    private void loadBonded() {
        if (adapter == null || !adapter.isEnabled() || !BtHub.granted(this)) return;
        try { for (BluetoothDevice d : adapter.getBondedDevices()) remember(d); } catch (SecurityException ignored) { }
    }

    @Override public void changed() {
        String key = (BtHub.active != null) + "|" + BtHub.sending + "|" + BtHub.listening + "|" + (BtHub.pending != null) + "|" + BtHub.result;
        if (!key.equals(lastKey) || tvPct == null) build(); else updateTransfer();
        askIfNeeded();
    }

    // ------------------------------------------------------------------ permissions and radio helpers

    private void withPerms(Runnable r) {
        if (adapter == null) { Util.toast(this, "Este teléfono no tiene Bluetooth"); return; }
        if (BtHub.granted(this)) { r.run(); return; }
        afterPerm = r;
        requestPermissions(BtHub.wanted(), REQ_PERM);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (code != REQ_PERM) return;
        Runnable r = afterPerm;
        afterPerm = null;
        if (BtHub.granted(this)) { loadBonded(); if (r != null) r.run(); }
        else Util.toast(this, "Sin el permiso de Bluetooth no puedo buscar ni conectar dispositivos");
    }

    private void withOn(Runnable r) {
        withPerms(() -> {
            if (adapter.isEnabled()) { r.run(); return; }
            afterOn = r;
            try { startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE); }
            catch (RuntimeException e) { Util.toast(this, "No se pudo encender el Bluetooth"); }
        });
    }

    // ------------------------------------------------------------------ building the screen

    private LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(Ui.round(this, Look.card(), 24));
        l.setPadding(dp(18), dp(18), dp(18), dp(18));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(16);
        l.setLayoutParams(lp);
        return l;
    }

    private TextView head(String s) {
        TextView t = Ui.text(this, s, 16, Look.text(), Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView small(String s) { return Ui.text(this, s, 13, GREY, Gravity.START); }

    private TextView button(String s, int icon, boolean main, Runnable run) {
        TextView t = Ui.text(this, s, 15, main ? Color.WHITE : Look.text(), Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setBackground(Ui.round(this, main ? Ui.BLUE : Look.popup(), 26));
        t.setPadding(dp(16), dp(12), dp(16), dp(12));
        if (icon != 0) {
            android.graphics.drawable.Drawable d = getDrawable(icon).mutate();
            d.setTint(main ? Color.WHITE : Look.text());
            d.setBounds(0, 0, dp(20), dp(20));
            t.setCompoundDrawables(d, null, null, null);
            t.setCompoundDrawablePadding(dp(8));
        }
        t.setOnClickListener(v -> run.run());
        return t;
    }

    private View tile(String s, int icon, Runnable run) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        l.setPadding(dp(6), dp(16), dp(6), dp(14));
        l.setBackground(Ui.round(this, Look.popup(), 20));
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(Ui.BLUE);
        l.addView(i, dp(28), dp(28));
        TextView t = Ui.text(this, s, 14, Look.text(), Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setSingleLine(true);
        t.setPadding(0, dp(8), 0, 0);
        l.addView(t);
        l.setOnClickListener(v -> run.run());
        return l;
    }

    private void build() {
        if (body == null) return;
        stopPulse();
        lastKey = (BtHub.active != null) + "|" + BtHub.sending + "|" + BtHub.listening + "|" + (BtHub.pending != null) + "|" + BtHub.result;
        tvPct = null;
        body.removeAllViews();
        body.addView(statusCard());
        if (BtHub.active != null || !BtHub.result.isEmpty()) body.addView(transferCard());
        LinearLayout modes = new LinearLayout(this);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-1, -2);
        ml.bottomMargin = dp(16);
        modes.addView(modeButton("Enviar archivos", R.drawable.ic_send, 0), new LinearLayout.LayoutParams(0, -2, 1));
        View gap = new View(this);
        modes.addView(gap, dp(10), 1);
        modes.addView(modeButton("Recibir archivos", R.drawable.ic_download, 1), new LinearLayout.LayoutParams(0, -2, 1));
        body.addView(modes, ml);
        if (mode == 0) sendPanel(); else receivePanel();
        if (BtHub.active != null) updateTransfer();
        askIfNeeded();
    }

    private View modeButton(String s, int icon, int m) {
        boolean on = mode == m;
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        l.setPadding(dp(8), dp(16), dp(8), dp(14));
        l.setBackground(Ui.round(this, on ? Ui.BLUE : Look.card(), 24));
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(on ? Color.WHITE : Look.text());
        l.addView(i, dp(28), dp(28));
        TextView t = Ui.text(this, s, 15, on ? Color.WHITE : Look.text(), Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(8), 0, 0);
        l.addView(t);
        l.setOnClickListener(v -> { mode = m; build(); });
        return l;
    }

    private View statusCard() {
        LinearLayout c = card();
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout ic = new FrameLayout(this);
        View ring = new View(this);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(Ui.BLUE);
        ring.setBackground(g);
        ring.setAlpha(0f);
        ic.addView(ring, new FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER));
        ImageView i = new ImageView(this);
        i.setImageResource(R.drawable.ic_bluetooth);
        i.setColorFilter(Color.WHITE);
        i.setPadding(dp(14), dp(14), dp(14), dp(14));
        i.setBackground(Ui.round(this, adapter != null && adapter.isEnabled() ? Ui.BLUE : 0xFF8E8E93, 28));
        ic.addView(i, new FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER));
        row.addView(ic, dp(76), dp(76));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(12), 0, 0, 0);
        String title, sub;
        boolean anim = false;
        BtProto.Control a = BtHub.active;
        if (adapter == null) { title = "Sin Bluetooth"; sub = "Este teléfono no tiene Bluetooth"; }
        else if (!adapter.isEnabled()) { title = "Bluetooth apagado"; sub = "Enciéndelo para enviar o recibir"; }
        else if (a != null) { title = BtHub.sending ? "Enviando archivos" : "Recibiendo archivos"; sub = (a.peer.isEmpty() ? "Conectando…" : (BtHub.sending ? "a " : "de ") + a.peer); anim = true; }
        else if (BtHub.listening) { title = "Esperando archivos"; sub = "Este celular puede recibir de otro con Archivitos"; anim = true; }
        else if (scanning) { title = "Buscando dispositivos"; sub = "Cerca de ti"; anim = true; }
        else { title = "Listo"; sub = "Envía o recibe archivos con otro celular"; }
        TextView tt = Ui.text(this, title, 19, Look.text(), Gravity.START);
        tt.setTypeface(Typeface.DEFAULT_BOLD);
        words.addView(tt);
        words.addView(small(sub));
        row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        c.addView(row);
        if (adapter != null && !adapter.isEnabled()) {
            View b = button("Encender Bluetooth", 0, true, () -> withOn(this::build));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(10);
            c.addView(b, lp);
        }
        if (anim) startPulse(ring);
        return c;
    }

    private void startPulse(View ring) {
        ObjectAnimator x = ObjectAnimator.ofFloat(ring, "scaleX", 1f, 1.45f), y = ObjectAnimator.ofFloat(ring, "scaleY", 1f, 1.45f),
                al = ObjectAnimator.ofFloat(ring, "alpha", 0.45f, 0f);
        for (ObjectAnimator o : new ObjectAnimator[]{x, y, al}) o.setRepeatCount(ObjectAnimator.INFINITE);
        pulse = new AnimatorSet();
        pulse.playTogether(x, y, al);
        pulse.setDuration(1400);
        pulse.start();
    }

    private void stopPulse() { if (pulse != null) { pulse.cancel(); pulse = null; } }

    // ------------------------------------------------------------------ transfer card

    private View transferCard() {
        LinearLayout c = card();
        BtProto.Control a = BtHub.active;
        tvTitle = head(a != null ? (BtHub.sending ? "Enviando" : "Recibiendo") : (BtHub.resultOk ? "Listo" : "Terminó"));
        c.addView(tvTitle);
        if (a == null) {
            TextView r = Ui.text(this, BtHub.result, 15, BtHub.resultOk ? GREEN : RED, Gravity.START);
            r.setPadding(0, dp(6), 0, dp(10));
            c.addView(r);
            c.addView(button("Cerrar", 0, false, BtHub::dismissResult));
            tvPct = null;
            return c;
        }
        tvFile = Ui.text(this, "", 14, Look.text(), Gravity.START);
        tvFile.setMaxLines(1);
        tvFile.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        tvFile.setPadding(0, dp(4), 0, dp(10));
        c.addView(tvFile);
        barBox = new LinearLayout(this);
        barBox.setBackground(Ui.round(this, Look.popup(), 8));
        barBox.setClipToOutline(true);
        barFill = new View(this);
        barFill.setBackground(Ui.round(this, Ui.BLUE, 8));
        barRest = new View(this);
        barBox.addView(barFill, new LinearLayout.LayoutParams(0, -1, 0.001f));
        barBox.addView(barRest, new LinearLayout.LayoutParams(0, -1, 1f));
        c.addView(barBox, new LinearLayout.LayoutParams(-1, dp(10)));
        tvPct = Ui.text(this, "", 22, Ui.BLUE, Gravity.START);
        tvPct.setTypeface(Typeface.DEFAULT_BOLD);
        tvPct.setPadding(0, dp(8), 0, 0);
        c.addView(tvPct);
        tvSizes = small("");
        c.addView(tvSizes);
        tvSpeed = small("");
        tvSpeed.setPadding(0, dp(2), 0, dp(10));
        c.addView(tvSpeed);
        c.addView(button("Cancelar transferencia", R.drawable.ic_close, false, BtHub::cancel));
        return c;
    }

    private void updateTransfer() {
        BtProto.Control a = BtHub.active;
        if (a == null || tvPct == null) return;
        long total = a.total, done = Math.min(a.done, total);
        float f = total > 0 ? (float) done / total : 0f;
        tvFile.setText(a.count > 0 ? "Archivo " + a.index + " de " + a.count + " · " + a.current : "Preparando…");
        ((LinearLayout.LayoutParams) barFill.getLayoutParams()).weight = Math.max(0.001f, f);
        ((LinearLayout.LayoutParams) barRest.getLayoutParams()).weight = Math.max(0.001f, 1f - f);
        barBox.requestLayout();
        tvPct.setText(Math.round(f * 100) + " %");
        long left = Math.max(0, total - done);
        tvSizes.setText(total > 0 ? BtHub.size(done) + " de " + BtHub.size(total) + " · faltan " + BtHub.size(left) : "Esperando la respuesta del otro celular…");
        double sp = BtHub.speed;
        tvSpeed.setText(sp > 1 ? BtHub.size((long) sp) + "/s · quedan " + BtHub.eta((long) (left / sp)) : "Calculando velocidad…");
    }

    // ------------------------------------------------------------------ send panel

    private void sendPanel() {
        LinearLayout files = card();
        files.addView(head("Archivos a enviar"));
        long total = 0;
        int n = 0;
        for (Pick p : picks) { total += p.size; n += p.items.size(); }
        TextView sum = small(picks.isEmpty() ? "Aún no elegiste nada" : n + (n == 1 ? " archivo" : " archivos") + " · " + BtHub.size(total));
        sum.setPadding(0, dp(4), 0, dp(14));
        files.addView(sum);
        LinearLayout add = new LinearLayout(this);
        add.addView(tile("Galería", R.drawable.ic_photos, () -> startActivityForResult(new Intent(this, PickActivity.class)
                .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), REQ_GALLERY)), new LinearLayout.LayoutParams(0, -2, 1));
        add.addView(new View(this), dp(10), 1);
        add.addView(tile("Archivos", R.drawable.ic_doc, () -> pick(REQ_FILES)), new LinearLayout.LayoutParams(0, -2, 1));
        add.addView(new View(this), dp(10), 1);
        add.addView(tile("Carpeta", R.drawable.ic_folder, () -> MovePicker.pick(this, "Elige una carpeta para enviar", dir -> addFiles(Collections.singletonList(dir)))),
                new LinearLayout.LayoutParams(0, -2, 1));
        files.addView(add);
        for (int i = 0; i < picks.size(); i++) {
            if (i == 6) { TextView more = small("…y " + (picks.size() - 6) + " más"); more.setPadding(0, dp(8), 0, 0); files.addView(more); break; }
            final Pick p = picks.get(i);
            LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(0, dp(8), 0, 0);
            ImageView ic = new ImageView(this);
            ic.setImageResource(p.folder ? R.drawable.ic_folder : R.drawable.ic_doc);
            ic.setColorFilter(Ui.BLUE);
            r.addView(ic, dp(24), dp(24));
            LinearLayout w = new LinearLayout(this);
            w.setOrientation(LinearLayout.VERTICAL);
            w.setPadding(dp(10), 0, dp(6), 0);
            TextView nm = Ui.text(this, p.label, 15, Look.text(), Gravity.START);
            nm.setMaxLines(1);
            nm.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            w.addView(nm);
            w.addView(small(BtHub.size(p.size) + (p.folder ? " · " + p.items.size() + " archivos" : "")));
            r.addView(w, new LinearLayout.LayoutParams(0, -2, 1));
            r.addView(Ui.icon(this, R.drawable.ic_close, () -> { picks.remove(p); build(); }), dp(40), dp(40));
            files.addView(r);
        }
        body.addView(files);

        LinearLayout dv = card();
        LinearLayout hr = new LinearLayout(this);
        hr.setGravity(Gravity.CENTER_VERTICAL);
        hr.addView(head("Dispositivos"), new LinearLayout.LayoutParams(0, -2, 1));
        dv.addView(hr);
        TextView scanBtn = button(scanning ? "Detener búsqueda" : "Buscar dispositivos", scanning ? R.drawable.ic_close : R.drawable.ic_search, false, this::scan);
        LinearLayout.LayoutParams sbl = new LinearLayout.LayoutParams(-1, -2);
        sbl.topMargin = dp(12);
        dv.addView(scanBtn, sbl);
        List<Dev> bonded = new ArrayList<>(), near = new ArrayList<>();
        for (Dev d : devs.values()) (d.bonded ? bonded : near).add(d);
        if (bonded.isEmpty() && near.isEmpty()) {
            TextView e = small(adapter != null && adapter.isEnabled() ? "Toca “Buscar dispositivos”. El otro celular debe tener Archivitos con “Recibir archivos” activado." : "Enciende el Bluetooth para ver dispositivos.");
            e.setPadding(0, dp(14), 0, dp(2));
            dv.addView(e);
        }
        if (!bonded.isEmpty()) { dv.addView(section("Vinculados")); for (Dev d : bonded) dv.addView(devRow(d)); }
        if (!near.isEmpty()) { dv.addView(section("Cercanos")); for (Dev d : near) dv.addView(devRow(d)); }
        body.addView(dv);

        boolean can = target != null && !picks.isEmpty() && BtHub.active == null;
        Dev t = target == null ? null : devs.get(target);
        View sendGap = new View(this);
        body.addView(sendGap, 1, dp(2));
        TextView send = button(t == null ? "Elige un dispositivo" : "Enviar a " + t.name, R.drawable.ic_send, can, this::send);
        send.setAlpha(can ? 1f : 0.5f);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.bottomMargin = dp(10);
        body.addView(send, sl);
        TextView sys = Ui.text(this, "Enviar a otro tipo de celular (Bluetooth del sistema)", 13, Ui.BLUE, Gravity.CENTER);
        sys.setPadding(dp(8), dp(10), dp(8), dp(10));
        sys.setOnClickListener(v -> sysShare());
        body.addView(sys);
    }

    private View section(String s) {
        TextView t = small(s);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(14), 0, dp(4));
        return t;
    }

    private View devRow(Dev d) {
        boolean sel = d.addr.equals(target);
        BtProto.Control a = BtHub.active;
        boolean live = a != null && BtHub.sending && sel;
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(10), dp(8), dp(6), dp(8));
        if (sel) r.setBackground(Ui.round(this, Look.active(), 18));
        ImageView ic = new ImageView(this);
        ic.setImageResource(R.drawable.ic_bluetooth);
        ic.setColorFilter(Color.WHITE);
        ic.setPadding(dp(8), dp(8), dp(8), dp(8));
        ic.setBackground(Ui.round(this, live || connected.contains(d.addr) ? GREEN : d.bonded ? Ui.BLUE : 0xFF8E8E93, 20));
        r.addView(ic, dp(40), dp(40));
        LinearLayout w = new LinearLayout(this);
        w.setOrientation(LinearLayout.VERTICAL);
        w.setPadding(dp(12), 0, dp(6), 0);
        TextView nm = Ui.text(this, d.name, 16, Look.text(), Gravity.START);
        nm.setMaxLines(1);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        w.addView(nm);
        String st = live ? "Conectado · enviando" : connected.contains(d.addr) ? "Conectado" : sel ? "Seleccionado" : d.bonded ? "Vinculado" : "Cercano";
        TextView s = small(st + " · " + d.addr);
        if (live || connected.contains(d.addr)) s.setTextColor(GREEN);
        w.addView(s);
        r.addView(w, new LinearLayout.LayoutParams(0, -2, 1));
        if (!d.bonded) {
            TextView bond = Ui.text(this, "Vincular", 14, Ui.BLUE, Gravity.CENTER);
            bond.setTypeface(Typeface.DEFAULT_BOLD);
            bond.setPadding(dp(10), dp(8), dp(10), dp(8));
            bond.setOnClickListener(v -> withPerms(() -> {
                try { if (!d.d.createBond()) Util.toast(this, "No se pudo iniciar la vinculación"); }
                catch (SecurityException e) { Util.toast(this, "Falta el permiso de Bluetooth"); }
            }));
            r.addView(bond);
        } else if (sel) {
            ImageView ok = new ImageView(this);
            ok.setImageResource(R.drawable.ic_check);
            ok.setColorFilter(Ui.BLUE);
            r.addView(ok, dp(24), dp(24));
        }
        r.setOnClickListener(v -> { target = d.addr.equals(target) ? null : d.addr; build(); });
        r.setOnLongClickListener(v -> {
            new Ui.Menu(this).title(d.name)
                    .add("Ajustes de Bluetooth (conectar, desconectar u olvidar)", R.drawable.ic_settings, () -> {
                        try { startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); } catch (RuntimeException e) { Util.toast(this, "No se pudo abrir"); }
                    }).show();
            return true;
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(6);
        r.setLayoutParams(lp);
        return r;
    }

    private void scan() {
        withOn(() -> {
            try {
                if (scanning) { adapter.cancelDiscovery(); scanning = false; build(); return; }
                loadBonded();
                if (!adapter.startDiscovery()) Util.toast(this, Build.VERSION.SDK_INT <= 30
                        ? "No se pudo buscar. En Android 11 o menor, activa la ubicación del teléfono." : "No se pudo buscar dispositivos");
                else { scanning = true; build(); }
            } catch (SecurityException e) { Util.toast(this, "Falta el permiso de Bluetooth"); }
        });
    }

    // ------------------------------------------------------------------ receive panel

    private void receivePanel() {
        LinearLayout c = card();
        c.addView(head("Recibir de otro celular"));
        TextView how = small("1. Pulsa “Activar recepción”.\n2. Pulsa “Hacer visible” para que el otro celular te encuentre.\n3. En el otro celular abre Archivitos → Bluetooth → Enviar y elígeme.\n4. Aquí te preguntaré si aceptas los archivos antes de recibirlos.");
        how.setPadding(0, dp(8), 0, dp(16));
        c.addView(how);
        boolean on = BtHub.listening;
        c.addView(button(on ? "Detener recepción" : "Activar recepción", on ? R.drawable.ic_stop : R.drawable.ic_download, !on, () -> {
            if (BtHub.listening) BtHub.stopListening();
            else withOn(() -> BtHub.startListening(this));
        }));
        View gap = new View(this);
        c.addView(gap, 1, dp(8));
        c.addView(button("Hacer visible por 5 minutos", R.drawable.ic_info, false, () -> withOn(() -> {
            try { startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                    .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300), REQ_VISIBLE); }
            catch (RuntimeException e) { Util.toast(this, "No se pudo hacer visible"); }
        })));
        body.addView(c);
        LinearLayout f = card();
        f.addView(head("Archivos recibidos"));
        TextView where = small("Se guardan en Archivitos/Bluetooth, con sus carpetas y verificados con SHA-256. Lo que ya tienes igual no se vuelve a guardar. Si se corta, al reenviar continúa donde quedó.");
        where.setPadding(0, dp(8), 0, dp(16));
        f.addView(where);
        LinearLayout r = new LinearLayout(this);
        r.addView(button("Abrir carpeta", R.drawable.ic_folder, false, () -> {
            File dir = BtHub.inbox();
            dir.mkdirs();
            startActivity(new Intent(this, ArchiveActivity.class).putExtra("open", dir.getPath()));
        }), new LinearLayout.LayoutParams(0, -2, 1));
        r.addView(new View(this), dp(8), 1);
        r.addView(button("Historial", R.drawable.ic_history, false, () -> startActivity(new Intent(this, BtHistoryActivity.class))), new LinearLayout.LayoutParams(0, -2, 1));
        f.addView(r);
        body.addView(f);
    }

    private void askIfNeeded() {
        BtHub.Incoming in = BtHub.pending;
        if (in == null || askDlg != null || isFinishing()) return;
        StringBuilder sb = new StringBuilder();
        sb.append(in.items.size()).append(in.items.size() == 1 ? " archivo" : " archivos").append(" · ").append(BtHub.size(in.total)).append("\n");
        int n = 0;
        for (BtProto.Item i : in.items) {
            if (n++ == 6) { sb.append("…y ").append(in.items.size() - 6).append(" más\n"); break; }
            sb.append("• ").append(i.rel).append(" (").append(BtHub.size(i.size)).append(")").append(i.duplicate ? " · ya lo tienes" : i.unsafe ? " · nombre no permitido" : "").append("\n");
        }
        if (in.dup > 0 || in.unsafe > 0) sb.append("\nSe omitirán: ").append(in.dup).append(" repetidos y ").append(in.unsafe).append(" con nombre no permitido.");
        sb.append("\nSe guardarán en Archivitos/Bluetooth.");
        Dialog d = new Dlg(this).setTitle(in.sender + " quiere enviarte").setIcon(R.drawable.ic_bluetooth).setMessage(sb.toString())
                .setCancelable(false)
                .setPositiveButton("Aceptar", (x, w) -> { askDlg = null; in.decide(true); })
                .setNegativeButton("Rechazar", (x, w) -> { askDlg = null; in.decide(false); }).show();
        askDlg = d;
    }

    // ------------------------------------------------------------------ choosing files

    private void pick(int req) {
        Intent i;
        if (req == REQ_TREE) i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        else {
            i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            if (req == REQ_MEDIA) i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
        }
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivityForResult(i, req); } catch (RuntimeException e) { Util.toast(this, "No se pudo abrir el selector"); }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_ENABLE) {
            Runnable r = afterOn;
            afterOn = null;
            if (res == RESULT_OK) { loadBonded(); if (r != null) r.run(); else build(); }
            else Util.toast(this, "El Bluetooth sigue apagado");
            return;
        }
        if (req == REQ_VISIBLE) { build(); return; }
        if (req == REQ_GALLERY) {
            String[] ps = res == RESULT_OK && data != null ? data.getStringArrayExtra("paths") : null;
            if (ps != null) { List<File> fs = new ArrayList<>(); for (String p : ps) fs.add(new File(p)); addFiles(fs); }
            return;
        }
        if (res != RESULT_OK || data == null) return;
        final List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        if (uris.isEmpty()) return;
        final boolean tree = req == REQ_TREE;
        new Thread(() -> {
            List<Pick> got = new ArrayList<>();
            int[] skipped = {0};
            for (Uri u : uris) {
                if (tree) { Pick p = tree(u, skipped); if (p != null) got.add(p); }
                else { Pick p = uriPick(u); if (p != null) got.add(p); else skipped[0]++; }
            }
            runOnUiThread(() -> {
                picks.addAll(got);
                if (skipped[0] > 0) Util.toast(this, skipped[0] + " no se pudieron leer");
                build();
            });
        }).start();
    }

    private Pick uriPick(Uri u) {
        String name = null;
        long size = -1;
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                name = c.getString(0);
                if (!c.isNull(1)) size = c.getLong(1);
            }
        } catch (RuntimeException ignored) { }
        if (size < 0) {
            try (ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(u, "r")) { if (fd != null) size = fd.getStatSize(); }
            catch (Exception ignored) { }
        }
        if (size < 0) return null;
        if (name == null || name.isEmpty()) name = "archivo";
        name = name.replace('/', '_');
        Pick p = new Pick();
        p.label = name;
        p.size = size;
        BtProto.Item it = new BtProto.Item(name, size, () -> {
            InputStream in = getContentResolver().openInputStream(u);
            if (in == null) throw new java.io.IOException("No se pudo leer el archivo");
            return in;
        });
        it.ref = u;
        p.items.add(it);
        return p;
    }

    private Pick tree(Uri treeUri, int[] skipped) {
        String rootId = DocumentsContract.getTreeDocumentId(treeUri);
        String name = rootId.contains(":") ? rootId.substring(rootId.lastIndexOf(':') + 1) : rootId;
        if (name.contains("/")) name = name.substring(name.lastIndexOf('/') + 1);
        if (name.isEmpty()) name = "Carpeta";
        Pick p = new Pick();
        p.label = name;
        p.folder = true;
        walkTree(treeUri, rootId, name, p, 0, skipped);
        for (BtProto.Item i : p.items) p.size += i.size;
        return p.items.isEmpty() ? null : p;
    }

    private void walkTree(Uri tree, String docId, String rel, Pick p, int depth, int[] skipped) {
        if (depth > 10 || p.items.size() > 5000) return;
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        try (Cursor c = getContentResolver().query(kids, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE}, null, null, null)) {
            if (c == null) return;
            while (c.moveToNext()) {
                String id = c.getString(0), nm = c.getString(1) == null ? "archivo" : c.getString(1).replace('/', '_'), mime = c.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) { walkTree(tree, id, rel + "/" + nm, p, depth + 1, skipped); continue; }
                long size = c.isNull(3) ? -1 : c.getLong(3);
                Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, id);
                if (size < 0) { skipped[0]++; continue; }
                BtProto.Item it = new BtProto.Item(rel + "/" + nm, size, () -> {
                    InputStream in = getContentResolver().openInputStream(doc);
                    if (in == null) throw new java.io.IOException("No se pudo leer el archivo");
                    return in;
                });
                it.ref = doc;
                p.items.add(it);
            }
        } catch (RuntimeException ignored) { }
    }

    private void addFiles(List<File> files) {
        new Thread(() -> {
            List<Pick> got = new ArrayList<>();
            for (File f : files) {
                if (!f.exists()) continue;
                Pick p = new Pick();
                p.label = f.getName();
                p.folder = f.isDirectory();
                walkFile(f, f.getName(), p, 0);
                for (BtProto.Item i : p.items) p.size += i.size;
                if (!p.items.isEmpty()) got.add(p);
            }
            runOnUiThread(() -> { picks.addAll(got); build(); });
        }).start();
    }

    private static void walkFile(File f, String rel, Pick p, int depth) {
        if (f.isDirectory()) {
            File[] all = f.listFiles();
            if (all == null || depth > 10) return;
            Arrays.sort(all);
            for (File c : all) if (p.items.size() < 5000) walkFile(c, rel + "/" + c.getName(), p, depth + 1);
        } else if (f.isFile()) {
            BtProto.Item it = new BtProto.Item(rel, f.length(), () -> new FileInputStream(f));
            it.ref = f;
            p.items.add(it);
        }
    }

    // ------------------------------------------------------------------ sending

    private List<BtProto.Item> flatten() {
        List<BtProto.Item> out = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (Pick p : picks) for (BtProto.Item i : p.items) {
            String rel = i.rel;
            int k = 1;
            while (!used.add(rel)) {
                int dot = i.rel.lastIndexOf('.'), slash = i.rel.lastIndexOf('/');
                rel = dot > slash + 1 ? i.rel.substring(0, dot) + " (" + k + ")" + i.rel.substring(dot) : i.rel + " (" + k + ")";
                k++;
            }
            BtProto.Item c = new BtProto.Item(rel, i.size, i.src);
            c.ref = i.ref;
            out.add(c);
        }
        return out;
    }

    private void send() {
        if (target == null || picks.isEmpty()) { Util.toast(this, "Elige archivos y un dispositivo"); return; }
        final Dev dev = devs.get(target);
        if (dev == null) return;
        withOn(() -> {
            final List<BtProto.Item> items = flatten();
            new Thread(() -> {
                List<BtProto.Item> ok = new ArrayList<>();
                for (BtProto.Item i : items) {
                    try (InputStream in = i.src.open()) { ok.add(i); } catch (Exception e) { /* unreadable: left out */ }
                }
                int lost = items.size() - ok.size();
                runOnUiThread(() -> {
                    if (ok.isEmpty()) { Util.toast(this, "No se pudo leer ninguno de los archivos"); return; }
                    if (lost > 0) Util.toast(this, lost + " archivos no se pudieron leer y se omitieron");
                    if (!BtHub.send(this, dev.d, ok)) Util.toast(this, "Ya hay una transferencia en curso");
                    else { picks.clear(); build(); }
                });
            }).start();
        });
    }

    /** Hands the files to the phone's own Bluetooth sender, which works with any kind of phone. */
    private void sysShare() {
        List<BtProto.Item> items = flatten();
        if (items.isEmpty()) { Util.toast(this, "Primero elige qué enviar"); return; }
        ArrayList<Uri> uris = new ArrayList<>();
        for (BtProto.Item i : items) {
            if (i.ref instanceof Uri) uris.add((Uri) i.ref);
            else if (i.ref instanceof File) uris.add(ArchiveProvider.uri((File) i.ref));
        }
        if (uris.isEmpty()) return;
        Intent s = uris.size() == 1 ? new Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.get(0))
                : new Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        s.setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        ClipData cd = ClipData.newRawUri("", uris.get(0));
        for (int i = 1; i < uris.size(); i++) cd.addItem(new ClipData.Item(uris.get(i)));
        s.setClipData(cd);
        for (ResolveInfo r : getPackageManager().queryIntentActivities(s, 0)) {
            ActivityInfo ai = r.activityInfo;
            if (ai != null && ai.packageName.toLowerCase(Locale.ROOT).contains("bluetooth")) {
                Intent direct = new Intent(s).setClassName(ai.packageName, ai.name);
                try { startActivity(direct); return; } catch (RuntimeException ignored) { }
            }
        }
        Util.toast(this, "No encontré el envío por Bluetooth del sistema; elígelo en la lista");
        try { startActivity(Intent.createChooser(s, "Enviar por Bluetooth")); } catch (RuntimeException e) { Util.toast(this, "No se pudo abrir"); }
    }
}
