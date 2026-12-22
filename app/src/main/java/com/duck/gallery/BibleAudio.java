package com.duck.gallery;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import java.util.*;

/** Reads the chapter aloud, verse by verse, with the voices installed on the phone (no internet needed if the voice is offline). */
final class BibleAudio {
    interface Listener {
        void onVerse(int index);
        void onState();
        void onEnd();
    }

    private final Context ctx;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextToSpeech tts;
    private boolean ready, failed;
    private Runnable whenReady;
    private Listener listener;
    private String[] verses = new String[0];
    private int index;
    boolean playing;

    BibleAudio(Context c, Listener l) {
        ctx = c.getApplicationContext();
        listener = l;
        tts = new TextToSpeech(ctx, status -> ui.post(() -> {
            if (status != TextToSpeech.SUCCESS) { failed = true; Util.toast(ctx, "No hay voz instalada en el teléfono"); return; }
            ready = true;
            apply();
            if (whenReady != null) { Runnable r = whenReady; whenReady = null; r.run(); }
        }));
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) {
                int i = Integer.parseInt(id.substring(1));
                ui.post(() -> { index = i; listener.onVerse(i); });
            }

            @Override public void onDone(String id) {
                int i = Integer.parseInt(id.substring(1));
                if (i >= verses.length - 1) ui.post(() -> { playing = false; listener.onState(); listener.onEnd(); });
            }

            @Override public void onError(String id) {
                ui.post(() -> { playing = false; listener.onState(); });
            }
        });
    }

    /** Languages the installed voices offer in Spanish. */
    static List<Locale> spanishLocales(TextToSpeech t) {
        List<Locale> out = new ArrayList<>();
        try {
            Set<Locale> all = t.getAvailableLanguages();
            if (all != null) for (Locale l : all) if (l.getLanguage().equals("es")) out.add(l);
        } catch (Exception ignored) { }
        Collections.sort(out, (x, y) -> x.toLanguageTag().compareTo(y.toLanguageTag()));
        return out;
    }

    List<Locale> locales() { return ready ? spanishLocales(tts) : new ArrayList<>(); }

    /** Applies language, pitch and speed saved in the settings. */
    void apply() {
        if (!ready) return;
        android.content.SharedPreferences p = BibleUi.prefs(ctx);
        String tag = p.getString("tts_lang", "");
        Locale l = tag.isEmpty() ? new Locale("es") : Locale.forLanguageTag(tag);
        int r = tts.setLanguage(l);
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) tts.setLanguage(new Locale("es"));
        tts.setPitch(p.getInt("tts_pitch", 10) / 10f);
        tts.setSpeechRate(p.getInt("tts_rate", 10) / 10f);
    }

    void play(String[] v, int from) {
        if (failed) { Util.toast(ctx, "No hay voz instalada en el teléfono"); return; }
        verses = v;
        index = Math.max(0, Math.min(from, v.length - 1));
        Runnable go = () -> {
            apply();
            tts.stop();
            playing = true;
            for (int i = index; i < verses.length; i++) {
                if (verses[i].isEmpty()) continue;
                tts.speak(verses[i], TextToSpeech.QUEUE_ADD, null, "v" + i);
            }
            listener.onState();
        };
        if (ready) go.run(); else whenReady = go;
    }

    void pause() {
        if (!ready) return;
        tts.stop();
        playing = false;
        listener.onState();
    }

    void resume() { if (verses.length > 0) play(verses, index); }

    void stop() {
        whenReady = null;
        if (ready) tts.stop();
        playing = false;
        listener.onState();
    }

    boolean active() { return playing; }

    void shutdown() {
        listener = new Listener() {
            public void onVerse(int i) { }
            public void onState() { }
            public void onEnd() { }
        };
        try { tts.stop(); tts.shutdown(); } catch (Exception ignored) { }
    }
}
