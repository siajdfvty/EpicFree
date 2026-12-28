package com.epicfree.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机 / 更新后重新排定时闹钟；如果上次自动领取没完成，重启后也尽快续跑。 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Context app = context.getApplicationContext();
        Scheduler.scheduleNext(app);
        if (Prefs.isAuto(app) && Prefs.isAutoRunPending(app)) {
            Scheduler.scheduleRetry(app, 60_000L);
        }
    }
}