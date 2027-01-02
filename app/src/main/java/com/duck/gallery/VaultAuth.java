package com.duck.gallery;

import android.app.Activity;
import android.app.Dialog;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

/** Asks for the vault code (or fingerprint) in a small window, from any screen. */
final class VaultAuth {
    private VaultAuth() { }

    /** Runs `ok` with the vault open: immediately if it already is, otherwise after the code. */
    static void unlockThen(Activity a, Runnable ok) {
        if (Vault.isUnlocked()) { ok.run(); return; }
        ask(a, "Desbloquear la bóveda", ok);
    }

    /** Asks again even if the vault is open (before exporting or removing files). */
    static void confirm(Activity a, String why, Runnable ok) {
        if (!Vault.isUnlocked()) { ask(a, why, ok); return; }
        ask(a, why, ok);
    }

    /** Before a file leaves the protected storage: explains what happens, then asks for the code again. */
    static void exportWarn(Activity a, boolean remove, Runnable ok) {
        Util.confirm(a, remove
                ? "El archivo saldrá de la bóveda y quedará SIN CIFRAR en tu galería, fuera del almacenamiento protegido: otras apps podrán leerlo. ¿Continuar?"
                : "La copia exportada quedará SIN CIFRAR en tu galería, fuera del almacenamiento protegido: otras apps podrán leerla. El original sigue cifrado en la bóveda. ¿Continuar?",
                () -> confirm(a, remove ? "Confirma para sacar de la bóveda" : "Confirma para exportar una copia", ok));
    }

    private static void ask(Activity a, String title, Runnable ok) {
        final int method = Vault.method(a);
        final Dialog[] box = new Dialog[1];
        final boolean wasOpen = Vault.isUnlocked();
        View input = SecretInput.create(a, method, code -> {
            if (box[0] != null) box[0].dismiss();
            Util.toast(a, "Comprobando…");
            new Thread(() -> {
                boolean good;
                int r = 0;
                if (wasOpen) good = Vault.verify(a, code);
                else { r = Vault.unlock(a, code); good = r == Vault.OK; }
                final int result = r;
                a.runOnUiThread(() -> {
                    if (a.isDestroyed()) return;
                    if (good) ok.run();
                    else {
                        Util.toast(a, result == Vault.WAIT ? "Demasiados intentos. Espera un momento."
                                : result == Vault.LOST ? "La clave del teléfono se perdió: esta bóveda no se puede abrir"
                                : "Código incorrecto");
                    }
                });
            }).start();
        });
        FrameLayout holder = new FrameLayout(a);
        holder.addView(input, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        Dlg d = new Dlg(a).setTitle(title).setIcon(R.drawable.ic_lock)
                .setMessage("Escribe tu " + (method == Vault.WORDS ? "contraseña" : method == Vault.NUMBERS ? "PIN" : "patrón"))
                .setView(holder).setCancelable(false)
                .setNegativeButton("Cancelar", null);
        if (Vault.bioEnabled(a)) d.setNeutralButton("Huella", (x, w) -> Vault.bioUnlock(a, (good, msg) -> {
            if (msg != null) Util.toast(a, msg);
            if (good) ok.run();
        }));
        box[0] = d.show();
    }
}
