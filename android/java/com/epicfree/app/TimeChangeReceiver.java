package com.epicfree.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 系统时间 / 时区被修改后，立刻按新时钟重排下一次定时检查（否则旧闹钟会落在错误日期）。 */
public class TimeChangeReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        handle(context, intent);
    }

    /** 清单静态接收器 + EpicApp 动态接收器共用：算出的下一次触发时间有变化才重排并记日志，避免两边都回调时重复记两条。 */
    public static void handle(Context context, Intent intent) {
        Context app = context.getApplicationContext();
        long next = Scheduler.nextTrigger(System.currentTimeMillis());
        boolean changed = next != Prefs.getNextAlarm(app);
        Scheduler.scheduleNext(app);
        if (!changed) return;
        String action = intent == null ? "" : String.valueOf(intent.getAction());
        if (Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
            Prefs.log(app, "系统时区已变更，已按新时间重新安排下次自动检查");
        } else {
            Prefs.log(app, "系统时间已调整，已按新时间重新安排下次自动检查");
        }
    }
}