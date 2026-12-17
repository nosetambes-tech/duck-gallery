package com.duck.gallery;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Plays music in the background with a notification, lock-screen controls and headset buttons.
 * One MediaPlayer for the whole life of the service, so the equalizer stays attached.
 */
public class MusicService extends Service {
    static final class Song {
        long id, albumId, duration;
        Uri uri;
        String path, title = "", artist = "", album = "";
        long date;
    }

    interface Listener { void changed(); }

    static final String A_START = "start", A_TOGGLE = "toggle", A_NEXT = "next", A_PREV = "prev", A_STOP = "stop";
    private static final String CHANNEL = "music";
    private static final int ID = 77;

    static MusicService inst;
    static Listener listener;
    private static List<Song> pendingList;
    private static int pendingIndex;
    private static final Handler ui = new Handler(Looper.getMainLooper());

    private MediaPlayer mp;
    private MediaSession session;
    private AudioManager audio;
    private AudioFocusRequest focus;
    private PowerManager.WakeLock wake;
    private Equalizer eq;
    private BassBoost bass;
    private SharedPreferences prefs;

    private final List<Song> list = new ArrayList<>();
    private List<Integer> order = new ArrayList<>();
    private int pos = -1;
    private boolean prepared, shuffle;
    private int repeat; // 0 off, 1 all, 2 one
    private float speed = 1f;
    private boolean resumeAfterFocus, sleepAfterSong;
    private long sleepAt;
    private Bitmap art;
    private final Random random = new Random();
    private final Runnable sleeper = this::sleepNow;

    // ---- Entry points ----

    static void play(Context c, List<Song> songs, int index) {
        if (songs.isEmpty()) return;
        if (inst != null) { inst.setQueue(songs, index); return; }
        pendingList = new ArrayList<>(songs);
        pendingIndex = index;
        Intent i = new Intent(c, MusicService.class).setAction(A_START);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    private static void changed() {
        if (listener != null) ui.post(() -> { if (listener != null) listener.changed(); });
    }

    // ---- State for the screens ----

    Song current() { return pos >= 0 && pos < order.size() ? list.get(order.get(pos)) : null; }
    boolean playing() { return mp != null && prepared && mp.isPlaying(); }
    int position() { try { return prepared ? mp.getCurrentPosition() : 0; } catch (RuntimeException e) { return 0; } }
    int duration() { try { return prepared ? mp.getDuration() : 0; } catch (RuntimeException e) { return 0; } }
    boolean shuffle() { return shuffle; }
    int repeat() { return repeat; }
    float speed() { return speed; }
    long sleepAt() { return sleepAt; }
    boolean sleepAfterSong() { return sleepAfterSong; }
    int audioSession() { return mp == null ? 0 : mp.getAudioSessionId(); }
    Bitmap art() { return art; }

    List<Song> upcoming() {
        List<Song> out = new ArrayList<>();
        for (int i = 0; i < order.size(); i++) out.add(list.get(order.get(i)));
        return out;
    }

    int queuePos() { return pos; }

    // ---- Lifecycle ----

    @Override public void onCreate() {
        super.onCreate();
        inst = this;
        prefs = getSharedPreferences("music", MODE_PRIVATE);
        shuffle = prefs.getBoolean("shuffle", false);
        repeat = prefs.getInt("repeat", 0);
        speed = prefs.getFloat("speed", 1f);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        mp = new MediaPlayer();
        mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
        mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        mp.setOnPreparedListener(p -> {
            prepared = true;
            start();
        });
        mp.setOnCompletionListener(p -> {
            if (sleepAfterSong) { sleepAfterSong = false; pause(); changed(); return; }
            if (repeat == 2) { mp.seekTo(0); start(); } else advance(true);
        });
        mp.setOnErrorListener((p, what, extra) -> {
            prepared = false;
            ui.postDelayed(() -> advance(true), 300); // a broken file: go on with the next one
            return true;
        });
        initEffects();
        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        session = new MediaSession(this, "Archivitos");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { resume(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { next(); }
            @Override public void onSkipToPrevious() { prev(); }
            @Override public void onSeekTo(long p) { seek((int) p); }
            @Override public void onStop() { stopAll(); }
        });
        session.setActive(true);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Música", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        String a = i == null ? null : i.getAction();
        if (A_START.equals(a) && pendingList != null) {
            startForegroundCompat();
            List<Song> l = pendingList;
            pendingList = null;
            setQueue(l, pendingIndex);
        } else if (A_TOGGLE.equals(a)) { if (playing()) pause(); else resume(); }
        else if (A_NEXT.equals(a)) next();
        else if (A_PREV.equals(a)) prev();
        else if (A_STOP.equals(a)) stopAll();
        else if (current() == null) stopSelf();
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onDestroy() {
        ui.removeCallbacks(sleeper);
        try { unregisterReceiver(noisy); } catch (RuntimeException ignored) { }
        releaseEffects();
        if (session != null) { session.setActive(false); session.release(); }
        if (mp != null) { try { mp.release(); } catch (RuntimeException ignored) { } }
        abandonFocus();
        if (inst == this) inst = null;
        changed();
        super.onDestroy();
    }

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { if (playing()) pause(); }
    };

    // ---- Queue and transport ----

    void setQueue(List<Song> songs, int index) {
        list.clear();
        list.addAll(songs);
        buildOrder(index);
        load(true);
    }

    private void buildOrder(int firstSong) {
        order = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) order.add(i);
        if (shuffle) {
            Collections.shuffle(order, random);
            order.remove(Integer.valueOf(firstSong));
            order.add(0, firstSong);
            pos = 0;
        } else pos = Math.max(0, Math.min(firstSong, list.size() - 1));
    }

    void addNext(Song s) {
        if (current() == null) { List<Song> l = new ArrayList<>(); l.add(s); setQueue(l, 0); return; }
        list.add(s);
        order.add(pos + 1, list.size() - 1);
        changed();
    }

    void addLast(Song s) {
        if (current() == null) { addNext(s); return; }
        list.add(s);
        order.add(list.size() - 1);
        changed();
    }

    void removeAt(int queueIndex) {
        if (queueIndex < 0 || queueIndex >= order.size() || queueIndex == pos) return;
        order.remove(queueIndex);
        if (queueIndex < pos) pos--;
        changed();
    }

    void jump(int queueIndex) {
        if (queueIndex < 0 || queueIndex >= order.size()) return;
        pos = queueIndex;
        load(true);
    }

    void setShuffle(boolean on) {
        Song now = current();
        shuffle = on;
        prefs.edit().putBoolean("shuffle", on).apply();
        if (now != null) {
            int idx = order.get(pos);
            order = new ArrayList<>();
            for (int i = 0; i < list.size(); i++) order.add(i);
            if (on) {
                Collections.shuffle(order, random);
                order.remove(Integer.valueOf(idx));
                order.add(0, idx);
                pos = 0;
            } else pos = idx;
        }
        changed();
    }

    void cycleRepeat() {
        repeat = (repeat + 1) % 3;
        prefs.edit().putInt("repeat", repeat).apply();
        changed();
    }

    private void load(boolean play) {
        Song s = current();
        if (s == null) return;
        prepared = false;
        art = null;
        try {
            mp.reset();
            mp.setDataSource(this, s.uri);
            mp.prepareAsync();
        } catch (Exception e) {
            ui.postDelayed(() -> advance(true), 300);
        }
        new Thread(() -> {
            Bitmap b = embeddedArt(s, 512);
            ui.post(() -> { if (current() == s) { art = b; notifyState(); changed(); } });
        }).start();
        notifyState();
        changed();
    }

    private void advance(boolean auto) {
        if (order.isEmpty()) return;
        if (pos + 1 < order.size()) pos++;
        else if (repeat == 1 || !auto) {
            if (shuffle) Collections.shuffle(order, random);
            pos = 0;
        } else { pause(); mp.seekTo(0); changed(); return; }
        load(true);
    }

    void next() { advance(false); }

    void prev() {
        if (position() > 3000 || pos == 0) { seek(0); return; }
        pos--;
        load(true);
    }

    private void start() {
        if (!requestFocus()) { notifyState(); changed(); return; }
        mp.start();
        applySpeed();
        notifyState();
        changed();
    }

    void resume() {
        if (current() == null) return;
        if (!prepared) { load(true); return; }
        start();
    }

    void pause() {
        if (prepared && mp.isPlaying()) mp.pause();
        resumeAfterFocus = false;
        notifyState();
        changed();
    }

    void seek(int ms) {
        if (prepared) mp.seekTo(ms);
        notifyState();
    }

    void setSpeed(float s) {
        speed = s;
        prefs.edit().putFloat("speed", s).apply();
        if (playing()) applySpeed();
        changed();
    }

    private void applySpeed() {
        try {
            if (Build.VERSION.SDK_INT >= 23) mp.setPlaybackParams(new PlaybackParams().setSpeed(speed).setPitch(1f));
        } catch (RuntimeException ignored) { }
    }

    void stopAll() {
        pause();
        stopForeground(true);
        stopSelf();
    }

    // ---- Sleep timer ----

    void sleepIn(int minutes) {
        ui.removeCallbacks(sleeper);
        sleepAfterSong = false;
        sleepAt = minutes > 0 ? System.currentTimeMillis() + minutes * 60_000L : 0;
        if (minutes > 0) ui.postDelayed(sleeper, minutes * 60_000L);
        changed();
    }

    void sleepAfterThisSong() {
        ui.removeCallbacks(sleeper);
        sleepAt = 0;
        sleepAfterSong = true;
        changed();
    }

    private void sleepNow() {
        sleepAt = 0;
        pause();
        changed();
    }

    // ---- Audio focus ----

    private boolean requestFocus() {
        AudioManager.OnAudioFocusChangeListener l = change -> {
            if (change == AudioManager.AUDIOFOCUS_LOSS) { pause(); }
            else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) { if (playing()) { resumeAfterFocus = true; mp.pause(); notifyState(); changed(); } }
            else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) { if (playing()) mp.setVolume(0.25f, 0.25f); }
            else if (change == AudioManager.AUDIOFOCUS_GAIN) {
                mp.setVolume(1f, 1f);
                if (resumeAfterFocus) { resumeAfterFocus = false; mp.start(); applySpeed(); notifyState(); changed(); }
            }
        };
        if (focus == null) focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setOnAudioFocusChangeListener(l, ui).build();
        return audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void abandonFocus() {
        if (focus != null && audio != null) audio.abandonAudioFocusRequest(focus);
    }

    // ---- Equalizer ----

    private void initEffects() {
        try {
            eq = new Equalizer(0, mp.getAudioSessionId());
            eq.setEnabled(prefs.getBoolean("eqOn", false));
            for (short b = 0; b < eq.getNumberOfBands(); b++) {
                int saved = prefs.getInt("band" + b, Integer.MIN_VALUE);
                if (saved != Integer.MIN_VALUE) eq.setBandLevel(b, (short) saved);
            }
        } catch (RuntimeException e) { eq = null; }
        try {
            bass = new BassBoost(0, mp.getAudioSessionId());
            bass.setEnabled(prefs.getBoolean("eqOn", false));
            if (bass.getStrengthSupported()) bass.setStrength((short) prefs.getInt("bass", 0));
        } catch (RuntimeException e) { bass = null; }
    }

    private void releaseEffects() {
        if (eq != null) eq.release();
        if (bass != null) bass.release();
    }

    Equalizer equalizer() { return eq; }
    BassBoost bassBoost() { return bass; }

    void eqEnabled(boolean on) {
        prefs.edit().putBoolean("eqOn", on).apply();
        try { if (eq != null) eq.setEnabled(on); if (bass != null) bass.setEnabled(on); } catch (RuntimeException ignored) { }
    }

    void eqBand(short band, short level) {
        try { if (eq != null) eq.setBandLevel(band, level); } catch (RuntimeException ignored) { }
        prefs.edit().putInt("band" + band, level).apply();
    }

    void bassStrength(short s) {
        try { if (bass != null && bass.getStrengthSupported()) bass.setStrength(s); } catch (RuntimeException ignored) { }
        prefs.edit().putInt("bass", s).apply();
    }

    // ---- Notification and session ----

    static Bitmap embeddedArt(Song s, int side) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            if (s.path != null) r.setDataSource(s.path); else return null;
            byte[] pic = r.getEmbeddedPicture();
            if (pic == null) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
            int sample = 1;
            while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= side) sample *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
        } catch (Exception e) {
            return null;
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    private PendingIntent act(String action, int code) {
        return PendingIntent.getService(this, code, new Intent(this, MusicService.class).setAction(action),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification.Action action(int icon, String label, String action, int code) {
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), label, act(action, code)).build();
    }

    private Notification build() {
        Song s = current();
        boolean on = playing();
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_music)
                .setContentTitle(s == null ? "Archivitos" : s.title)
                .setContentText(s == null ? "" : s.artist)
                .setLargeIcon(art)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setOngoing(on)
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MusicActivity.class)
                        .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .addAction(action(R.drawable.ic_prev, "Anterior", A_PREV, 1))
                .addAction(action(on ? R.drawable.ic_pause : R.drawable.ic_play, on ? "Pausa" : "Reproducir", A_TOGGLE, 2))
                .addAction(action(R.drawable.ic_next, "Siguiente", A_NEXT, 3))
                .addAction(action(R.drawable.ic_close, "Cerrar", A_STOP, 4))
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2));
        return b.build();
    }

    private void startForegroundCompat() {
        Notification n = build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(ID, n);
    }

    private void notifyState() {
        Song s = current();
        if (session == null) return;
        MediaMetadata.Builder md = new MediaMetadata.Builder();
        if (s != null) {
            md.putString(MediaMetadata.METADATA_KEY_TITLE, s.title).putString(MediaMetadata.METADATA_KEY_ARTIST, s.artist)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, s.album).putLong(MediaMetadata.METADATA_KEY_DURATION, s.duration);
            if (art != null) md.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
        }
        session.setMetadata(md.build());
        boolean on = playing();
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP)
                .setState(on ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, position(), on ? speed : 0f).build());
        try {
            if (on) startForegroundCompat();
            else {
                stopForeground(false);
                ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(ID, build());
            }
        } catch (RuntimeException ignored) { }
    }
}
