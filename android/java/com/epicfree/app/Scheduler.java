package com.epicfree.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.util.Calendar;

/** 定时检查：每天 00:07 与 12:07（Epic 免费游戏在北京时间 00:00 更替）。 */
public final class Scheduler {
    public static final String ACTION_ALARM = "com.epicfree.app.ALARM";
    private static final int[] HOURS = {0, 12};
    private static final int[] MINS = {7, 7};

    private Scheduler() {}

    public static long nextTrigger(long now) {
        for (int dayOffset = 0; dayOffset <= 2; dayOffset++) {
            for (int i = 0; i < HOURS.length; i++) {
                Calendar c = Calendar.getInstance();
                c.setTimeInMillis(now);
                c.add(Calendar.DAY_OF_YEAR, dayOffset);
                c.set(Calendar.HOUR_OF_DAY, HOURS[i]);
                c.set(Calendar.MINUTE, MINS[i]);
                c.set(Calendar.SECOND, 0);
                c.set(Calendar.MILLISECOND, 0);
                long t = c.getTimeInMillis();
                if (t > now + 5000) return t;
            }
        }
        return now + 12L * 3600 * 1000;
    }

    public static void scheduleNext(Context ctx) {
        Context app = ctx.getApplicationContext();
        AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long t = nextTrigger(System.currentTimeMillis());
        Intent i = new Intent(app, AlarmReceiver.class).setAction(ACTION_ALARM);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getBroadcast(app, 100, i, flags);
        boolean exact;
        if (Build.VERSION.SDK_INT >= 31) {
            exact = false;
            try { exact = am.canScheduleExactAlarms(); } catch (Exception ignored) {}
        } else {
            exact = true;
        }
        try {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
        }
        Prefs.setNextAlarm(app, t);
    }
}