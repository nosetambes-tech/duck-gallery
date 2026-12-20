package com.duck.gallery;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Sends files to another phone over Bluetooth using the system Bluetooth transfer, and helps to receive them. */
public class BluetoothActivity extends Activity {
    private static final int PICK = 41;
    private boolean started;

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        getTheme().applyStyle(android.R.style.Theme_Translucent_NoTitleBar, true);
        super.onCreate(b);
        if (b != null) started = b.getBoolean("started");
        if (!started) { started = true; menu(); }
    }

    @Override protected void onSaveInstanceState(Bundle o) { super.onSaveInstanceState(o); o.putBoolean("started", started); }

    private void menu() {
        new Dlg(this).setTitle("Bluetooth").setIcon(R.drawable.ic_bluetooth)
                .setItems(new String[]{"Enviar archivos a otro celular", "Recibir archivos", "Ver archivos recibidos", "Ajustes de Bluetooth"}, (d, i) -> {
                    if (i == 0) send();
                    else if (i == 1) receive();
                    else if (i == 2) received();
                    else { open(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); finish(); }
                })
                .show().setOnCancelListener(d -> finish());
    }

    private void open(Intent i) {
        try { startActivity(i); } catch (RuntimeException e) { Util.toast(this, "Este teléfono no permite abrir eso"); }
    }

    private boolean hasBluetooth() {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null) { Util.toast(this, "Este teléfono no tiene Bluetooth"); finish(); return false; }
        return true;
    }

    private void send() {
        if (!hasBluetooth()) return;
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(pick, PICK);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req != PICK || res != RESULT_OK || data == null) { finish(); return; }
        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        if (uris.isEmpty()) { finish(); return; }
        Intent s = uris.size() == 1 ? new Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.get(0))
                : new Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, new ArrayList<>(uris));
        s.setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        ClipData cd = ClipData.newRawUri("", uris.get(0));
        for (int i = 1; i < uris.size(); i++) cd.addItem(new ClipData.Item(uris.get(i)));
        s.setClipData(cd);
        // Prefer the system Bluetooth sender so the person goes straight to choosing the other phone.
        for (ResolveInfo r : getPackageManager().queryIntentActivities(s, 0)) {
            ActivityInfo ai = r.activityInfo;
            if (ai != null && ai.packageName.toLowerCase().contains("bluetooth")) {
                s.setClassName(ai.packageName, ai.name);
                try { startActivity(s); finish(); return; } catch (RuntimeException e) { s.setComponent(null); }
            }
        }
        Util.toast(this, "No encontré el envío por Bluetooth; elígelo en la lista");
        open(Intent.createChooser(s, "Enviar por Bluetooth"));
        finish();
    }

    private void receive() {
        if (!hasBluetooth()) return;
        new Dlg(this).setTitle("Recibir por Bluetooth")
                .setMessage("1. Activa la visibilidad (botón de abajo).\n2. En el otro celular elige este teléfono y envía los archivos.\n3. Acepta la recepción cuando aparezca el aviso.\n\nLos archivos llegan a la carpeta Download/Bluetooth.")
                .setPositiveButton("Hacer visible", (d, w) -> {
                    open(new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300));
                    finish();
                })
                .setNegativeButton("Cancelar", (d, w) -> finish())
                .show().setOnCancelListener(d -> finish());
    }

    private void received() {
        File[] cands = {new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Bluetooth"),
                new File(Environment.getExternalStorageDirectory(), "Bluetooth")};
        for (File f : cands) {
            if (f.isDirectory()) {
                startActivity(new Intent(this, ArchiveActivity.class).putExtra("open", f.getPath()));
                finish();
                return;
            }
        }
        Util.toast(this, "Aún no has recibido archivos por Bluetooth");
        finish();
    }
}
