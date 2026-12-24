package com.epicfree.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** 定时闹钟触发：排下一次，并（如果开启了自动领取）拉起后台领取服务。 */
public class AlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Context app = context.getApplicationContext();
        Scheduler.scheduleNext(app);
        if (ClaimService.isRunning()) return;
        // 开着「自动领取」就去自动领；没开也跑一趟，只检查列表并在有新免费游戏时发通知提醒
        Prefs.log(app, Prefs.isAuto(app) ? "定时检查：开始检查免费游戏…" : "定时检查：检查是否有新的免费游戏…");
        try {
            Intent i = new Intent(app, ClaimService.class);
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i);
            else app.startService(i);
        } catch (Exception e) {
            Prefs.log(app, "后台任务被系统拦截：" + e.getClass().getSimpleName());
            Notifier.result(app, "Epic 自动领取未执行", "系统拦截了后台启动，请打开 App 点「一键领取」", false);
        }
    }
}