package com.duck.gallery;

import android.app.Activity;
import android.graphics.Color;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Consumer;

/** The three ways to type a code (words, numbers, pattern), shared by the vault-style screens. */
final class SecretInput {
    private SecretInput() { }

    static String methodName(int m) {
        return m == Vault.WORDS ? "Palabras" : m == Vault.NUMBERS ? "Números" : "Patrón";
    }

    static boolean longEnough(int method, String s) {
        return method == Vault.PATTERN ? s.length() >= 4 : s.length() >= 4;
    }

    static View create(Activity a, int method, Consumer<String> done) {
        if (method == Vault.WORDS) return words(a, done);
        if (method == Vault.NUMBERS) return pin(a, done);
        return pattern(a, done);
    }

    private static View words(Activity a, Consumer<String> done) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        EditText e = new EditText(a);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        e.setSingleLine(true);
        e.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        e.setTextColor(Look.text());
        e.setGravity(Gravity.CENTER);
        e.setTextSize(20);
        e.setPadding(Ui.dp(a, 8), Ui.dp(a, 10), Ui.dp(a, 8), Ui.dp(a, 10));
        e.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
        box.addView(e, new LinearLayout.LayoutParams(
                Math.min(Ui.dp(a, 280), a.getResources().getDisplayMetrics().widthPixels - Ui.dp(a, 100)), -2));
        Runnable go = () -> { if (e.length() > 0) done.accept(e.getText().toString()); };
        e.setOnEditorActionListener((v, id, ev) -> { go.run(); return true; });
        TextView button = Ui.pill(a, "Continuar", go);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = Ui.dp(a, 20);
        box.addView(button, lp);
        e.postDelayed(() -> {
            e.requestFocus();
            ((InputMethodManager) a.getSystemService(Activity.INPUT_METHOD_SERVICE)).showSoftInput(e, 0);
        }, 250);
        return box;
    }

    private static View pin(Activity a, Consumer<String> done) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        StringBuilder pin = new StringBuilder();
        TextView dots = Ui.text(a, " ", 28, Look.text(), Gravity.CENTER);
        dots.setLetterSpacing(0.3f);
        box.addView(dots, new LinearLayout.LayoutParams(-1, Ui.dp(a, 48)));
        String[] keys = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "✓"};
        for (int r = 0; r < 4; r++) {
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER);
            for (int c = 0; c < 3; c++) {
                String k = keys[r * 3 + c];
                TextView key = Ui.text(a, k, 22, k.equals("✓") ? Color.WHITE : Look.text(), Gravity.CENTER);
                key.setBackground(Ui.round(a, k.equals("✓") ? Ui.BLUE : Look.card(), 30));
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
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(a, 62), Ui.dp(a, 62));
                lp.setMargins(Ui.dp(a, 7), Ui.dp(a, 4), Ui.dp(a, 7), Ui.dp(a, 4));
                row.addView(key, lp);
            }
            box.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        return box;
    }

    private static View pattern(Activity a, Consumer<String> done) {
        PatternView pv = new PatternView(a);
        pv.setOnDone(code -> pv.postDelayed(() -> { if (!a.isDestroyed()) done.accept(code); }, 200));
        LinearLayout box = new LinearLayout(a);
        box.setGravity(Gravity.CENTER);
        int side = Math.min(Ui.dp(a, 280), a.getResources().getDisplayMetrics().widthPixels - Ui.dp(a, 100));
        box.addView(pv, new LinearLayout.LayoutParams(side, side));
        return box;
    }
}
