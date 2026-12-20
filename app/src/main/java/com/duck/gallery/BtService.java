package com.duck.gallery;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Keeps Bluetooth transfers alive while the app is in the background and shows their progress. */
public class BtService extends Service {
    private static final String CH = "bt_progress", CH_ASK = "bt_ask";
    private static final int ID = 2001, ASK = 2002;
    private static final String CANCEL = "cancel", STOP = "stop";
    private static long lastNote;

    static void start(Context c) {
        try { c.startForegroundService(new Intent(c, BtService.class)); } catch (RuntimeException ignored) { }
    }

    static void stopIfIdle(Context c) {
        if (!BtHub.listening && BtHub.active == null) c.stopService(new Intent(c, BtService.class));
    }

    /** Updates the notification, at most about once a second. */
    static void refresh(Context c) {
        long now = System.currentTimeMillis();
        if (now - lastNote < 900 && BtHub.active != null) return;
        lastNote = now;
        try { ((NotificationManager) c.getSystemService(NOTIFICATION_SERVICE)).notify(ID, build(c)); } catch (RuntimeException ignored) { }
    }

    private static void channels(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CH, "Transferencias Bluetooth", NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(CH_ASK, "Solicitudes por Bluetooth", NotificationManager.IMPORTANCE_HIGH));
    }

    private static PendingIntent open(Context c) {
        return PendingIntent.getActivity(c, 0, new Intent(c, BluetoothActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static Notification build(Context c) {
        channels(c);
        Notification.Builder b = new Notification.Builder(c, CH).setSmallIcon(R.drawable.ic_bluetooth).setOngoing(true)
                .setOnlyAlertOnce(true).setContentIntent(open(c));
        BtProto.Control a = BtHub.active;
        if (a != null) {
            boolean send = BtHub.sending;
            int pct = a.total > 0 ? (int) (a.done * 100 / a.total) : 0;
            b.setContentTitle((send ? "Enviando a " : "Recibiendo de ") + (a.peer.isEmpty() ? "otro celular" : a.peer));
            b.setContentText(a.count > 0 ? "Archivo " + a.index + " de " + a.count + " · " + pct + " %" : "Conectando…");
            b.setProgress(100, pct, a.total <= 0);
            b.addAction(new Notification.Action.Builder(null, "Cancelar", PendingIntent.getService(c, 1,
                    new Intent(c, BtService.class).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE)).build());
        } else {
            b.setContentTitle("Esperando archivos por Bluetooth");
            b.setContentText("Este celular puede recibir archivos de Archivitos");
            b.addAction(new Notification.Action.Builder(null, "Detener", PendingIntent.getService(c, 2,
                    new Intent(c, BtService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)).build());
        }
        return b.build();
    }

    /** Tells the person, even from another app, that someone wants to send files. */
    static void ask(Context c, BtHub.Incoming in) {
        try {
            channels(c);
            Notification n = new Notification.Builder(c, CH_ASK).setSmallIcon(R.drawable.ic_bluetooth)
                    .setContentTitle(in.sender + " quiere enviarte archivos")
                    .setContentText(in.items.size() + (in.items.size() == 1 ? " archivo" : " archivos") + " · " + BtHub.size(in.total) + " · toca para responder")
                    .setContentIntent(open(c)).setAutoCancel(true).build();
            ((NotificationManager) c.getSystemService(NOTIFICATION_SERVICE)).notify(ASK, n);
        } catch (RuntimeException ignored) { }
    }

    static void clearAsk(Context c) {
        try { ((NotificationManager) c.getSystemService(NOTIFICATION_SERVICE)).cancel(ASK); } catch (RuntimeException ignored) { }
    }

    @Override public int onStartCommand(Intent in, int flags, int id) {
        BtHub.init(this);
        String act = in == null ? null : in.getAction();
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, build(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            else startForeground(ID, build(this));
        } catch (RuntimeException e) { stopSelf(); return START_NOT_STICKY; }
        if (CANCEL.equals(act)) BtHub.cancel();
        else if (STOP.equals(act)) BtHub.stopListening();
        if (BtHub.active == null && !BtHub.listening) stopSelf();
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
