package com.epicfree.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;

import java.util.Calendar;

/**
 * 定时检查：每天 00:07 与 12:07（Epic 免费游戏在北京时间 00:00 更替）。
 * 另有一个「中断续跑」看门狗闹钟：自动领取被划掉/杀掉后，每 10 分钟检查一次，未完成就继续，
 * 完成后取消；最多自动续跑 6 次，避免异常情况下无限重试。
 */
public final class Scheduler {
    public static final String ACTION_ALARM = "com.epicfree.app.ALARM";
    public static final String ACTION_RETRY = "com.epicfree.app.RETRY";
    public static final long RETRY_DELAY_MS = 10L * 60 * 1000;
    public static final int MAX_RETRIES = 6;
    private static final int REQ_ALARM = 100;
    private static final int REQ_RETRY = 101;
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
                // 只跳过已经过去的时间点，不能加 5 秒缓冲：否则在 00:06:56~00:07:00 回到主页重排闹钟时，
                // 会把马上要响的 00:07（或 12:07）直接推到 12 小时后
                if (t > now) return t;
            }
        }
        return now + 12L * 3600 * 1000;
    }

    private static PendingIntent pending(Context app, String action, int reqCode, int extraFlags) {
        Intent i = new Intent(app, AlarmReceiver.class).setAction(action);
        int flags = extraFlags;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(app, reqCode, i, flags);
    }

    private static void setExactOrIdle(AlarmManager am, int type, long triggerAt, PendingIntent pi) {
        boolean exact;
        if (Build.VERSION.SDK_INT >= 31) {
            exact = false;
            try { exact = am.canScheduleExactAlarms(); } catch (Exception e) { Util.warn("Scheduler", e); }
        } else {
            exact = true;
        }
        try {
            if (exact) am.setExactAndAllowWhileIdle(type, triggerAt, pi);
            else am.setAndAllowWhileIdle(type, triggerAt, pi);
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(type, triggerAt, pi);
        }
    }

    public static void scheduleNext(Context ctx) {
        Context app = ctx.getApplicationContext();
        AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long t = nextTrigger(System.currentTimeMillis());
        PendingIntent pi = pending(app, ACTION_ALARM, REQ_ALARM, PendingIntent.FLAG_UPDATE_CURRENT);
        setExactOrIdle(am, AlarmManager.RTC_WAKEUP, t, pi);
        Prefs.setNextAlarm(app, t);
    }

    /** 安排一次中断续跑检查；用 ELAPSED_REALTIME_WAKEUP，手动改系统时间不会误触发或延后它。 */
    public static void scheduleRetry(Context ctx, long delayMs) {
        Context app = ctx.getApplicationContext();
        AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long trigger = SystemClock.elapsedRealtime() + Math.max(1000L, delayMs);
        PendingIntent pi = pending(app, ACTION_RETRY, REQ_RETRY, PendingIntent.FLAG_UPDATE_CURRENT);
        setExactOrIdle(am, AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pi);
    }

    public static void cancelRetry(Context ctx) {
        Context app = ctx.getApplicationContext();
        AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        try {
            PendingIntent pi = pending(app, ACTION_RETRY, REQ_RETRY, PendingIntent.FLAG_NO_CREATE);
            if (pi != null) {
                am.cancel(pi);
                pi.cancel();
            }
        } catch (Exception e) { Util.warn("Scheduler", e); }
    }

    /** 清除「自动领取未完成」标记并取消续跑闹钟；有标记且给了日志文案时记一条日志。 */
    public static void stopResume(Context ctx, String logLine) {
        Context app = ctx.getApplicationContext();
        boolean had = Prefs.isAutoRunPending(app);
        Prefs.clearAutoRunPending(app);
        cancelRetry(app);
        if (had && logLine != null && logLine.length() > 0) Prefs.log(app, logLine);
    }
}