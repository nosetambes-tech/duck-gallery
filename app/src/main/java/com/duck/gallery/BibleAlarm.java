package com.duck.gallery;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.Calendar;

/** Daily reminders of the Bible: reading plans ("Hoy Lectura") and daily verses ("Verso Diario"). Works offline. */
public class BibleAlarm extends BroadcastReceiver {
    private static PendingIntent pending(Context c, String kind, long id) {
        Intent i = new Intent(c, BibleAlarm.class).putExtra("kind", kind).putExtra("id", id);
        int code = (kind.equals("plan") ? 1000 : 2000) + (int) id;
        return PendingIntent.getBroadcast(c, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static long next(int minutes) {
        Calendar k = Calendar.getInstance();
        k.set(Calendar.HOUR_OF_DAY, minutes / 60);
        k.set(Calendar.MINUTE, minutes % 60);
        k.set(Calendar.SECOND, 0);
        k.set(Calendar.MILLISECOND, 0);
        if (k.getTimeInMillis() <= System.currentTimeMillis() + 1000) k.add(Calendar.DAY_OF_YEAR, 1);
        return k.getTimeInMillis();
    }

    static void set(Context c, String kind, long id, int minutes) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next(minutes), pending(c, kind, id));
    }

    static void cancel(Context c, String kind, long id) {
        ((AlarmManager) c.getSystemService(Context.ALARM_SERVICE)).cancel(pending(c, kind, id));
    }

    /** Sets again every alarm that is on (after a restart of the phone or a change of settings). */
    static void rescheduleAll(Context c) {
        BibleData db = BibleData.get(c);
        for (int p = 1; p <= 3; p++) {
            int[] st = db.planState(p);
            if (st != null && st[2] != 0) set(c, "plan", p, st[3]); else cancel(c, "plan", p);
        }
        for (BibleData.Daily d : db.dailies()) {
            if (d.notify) set(c, "daily", d.id, d.time); else cancel(c, "daily", d.id);
        }
    }

    @Override public void onReceive(Context c, Intent in) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(in.getAction())) { rescheduleAll(c); return; }
        String kind = in.getStringExtra("kind");
        long id = in.getLongExtra("id", 0);
        if (kind == null) return;
        BibleData db = BibleData.get(c);
        String title = null, body = null;
        Intent open = new Intent(c, BibleActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        try {
            if (kind.equals("plan")) {
                int[] st = db.planState((int) id);
                if (st == null || st[2] == 0) return;
                int[][][] days = BiblePlans.days(c, (int) id, st[0]);
                long day = BibleUi.today() - st[1] + 1;
                if (day < 1 || day > days.length) { set(c, kind, id, st[3]); return; }
                StringBuilder sb = new StringBuilder();
                for (int[] ch : days[(int) day - 1]) sb.append(sb.length() > 0 ? ", " : "").append(Bible.NAMES[ch[0]]).append(' ').append(ch[1]);
                title = "Hoy Lectura: " + sb;
                body = BiblePlans.NAMES[(int) id - 1] + " · " + BiblePlans.MODES[st[0] - 1];
                open.putExtra("plan", (int) id);
                set(c, kind, id, st[3]);
            } else {
                BibleData.Daily d = db.daily(id);
                if (d == null || !d.notify) return;
                String[] v = BibleDaily.pick(c, d);
                int[] r = BibleDaily.parse(v == null ? "" : d.verse);
                if (r == null) return;
                title = "Verso Diario: " + Bible.NAMES[r[0]] + " " + r[1] + ":" + r[2];
                body = v[1];
                open.putExtra("book", r[0]).putExtra("chapter", r[1]).putExtra("verse", r[2]);
                set(c, kind, id, d.time);
            }
        } catch (Exception e) {
            return;
        }
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("bible_daily", "Biblia: lectura y verso diario", NotificationManager.IMPORTANCE_DEFAULT));
        int code = (kind.equals("plan") ? 1000 : 2000) + (int) id;
        PendingIntent pi = PendingIntent.getActivity(c, code, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(c, "bible_daily").setSmallIcon(R.drawable.ic_book).setContentTitle(title)
                .setContentText(body).setStyle(new Notification.BigTextStyle().bigText(body)).setContentIntent(pi).setAutoCancel(true).build();
        nm.notify(code, n);
    }
}
