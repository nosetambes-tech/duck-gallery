package com.duck.gallery;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Reminders for notes: schedules an alarm and shows a notification that opens the note. */
public class NoteAlarm extends BroadcastReceiver {
    private static PendingIntent pending(Context c, String id, String title) {
        Intent i = new Intent(c, NoteAlarm.class).putExtra("id", id).putExtra("title", title);
        return PendingIntent.getBroadcast(c, id.hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void set(Context c, String id, String title, long at) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(c, id, title));
    }

    static void cancel(Context c, String id) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        am.cancel(pending(c, id, ""));
    }

    @Override public void onReceive(Context c, Intent in) {
        String id = in.getStringExtra("id"), title = in.getStringExtra("title");
        if (id == null) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("notes", "Recordatorios de notas", NotificationManager.IMPORTANCE_HIGH));
        PendingIntent open = PendingIntent.getActivity(c, id.hashCode(),
                new Intent(c, NotesActivity.class).putExtra("open", id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(c, "notes").setSmallIcon(R.drawable.ic_note)
                .setContentTitle(title == null || title.isEmpty() ? "Recordatorio de nota" : title)
                .setContentText("Toca para abrir la nota").setContentIntent(open).setAutoCancel(true).build();
        nm.notify(id.hashCode(), n);
    }
}
