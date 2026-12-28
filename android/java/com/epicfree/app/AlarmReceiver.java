package com.epicfree.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 定时闹钟触发：排下一次，并（如果开启了自动领取）拉起后台领取服务。
 * ACTION_RETRY 是中断续跑看门狗：上次自动领取没跑完（例如从最近任务划掉被杀）时继续处理剩余项目。
 */
public class AlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Context app = context.getApplicationContext();
        String action = intent == null ? null : intent.getAction();
        if (Scheduler.ACTION_RETRY.equals(action)) {
            handleRetry(app);
            return;
        }
        Scheduler.scheduleNext(app);
        if (ClaimService.isRunning() || RunState.isForegroundClaimRunning() || ClaimActivity.isActive()) return;
        // 开着「自动领取」就去后台自动领；没开也跑一趟，只检查列表并在有新免费游戏时发通知提醒
        if (Prefs.isAuto(app)) {
            Prefs.beginAutoRun(app, Prefs.getCurrentAccountId(app), 0);
            Scheduler.scheduleRetry(app, Scheduler.RETRY_DELAY_MS);
            Prefs.log(app, "定时检查：开始检查免费游戏…");
        } else {
            Scheduler.stopResume(app, null);
            Prefs.log(app, "定时检查：检查是否有新的免费游戏…");
        }
        startClaimService(app, false);
    }

    private void handleRetry(Context app) {
        if (ClaimService.isRunning() || RunState.isForegroundClaimRunning() || ClaimActivity.isActive()) {
            Scheduler.scheduleRetry(app, Scheduler.RETRY_DELAY_MS);
            return;
        }
        if (!Prefs.isAutoRunPending(app)) {
            Scheduler.cancelRetry(app);
            return;
        }
        if (!Prefs.isAuto(app)) {
            Scheduler.stopResume(app, "续跑已取消：自动领取已关闭");
            return;
        }
        if (Prefs.getLogin(app) != 1) {
            Scheduler.stopResume(app, "自动续跑已停止：还没有登录 Epic 账号");
            Notifier.result(app, "Epic 自动领取未完成", "中断续跑已停止：还没登录 Epic 账号（或登录已过期），请打开 App 重新登录。", false);
            return;
        }
        String pendingAcc = Prefs.getAutoRunAccount(app);
        String curAcc = Prefs.getCurrentAccountId(app);
        if (pendingAcc.length() > 0 && !pendingAcc.equals(curAcc)) {
            Scheduler.stopResume(app, "自动续跑已取消：当前账号已切换");
            return;
        }
        int retry = Prefs.getAutoRunRetryCount(app);
        if (retry >= Scheduler.MAX_RETRIES) {
            String msg = "已连续自动续跑 " + Scheduler.MAX_RETRIES + " 次仍未完成，已停止重试（等下一个定时检查）";
            Scheduler.stopResume(app, "自动续跑停止：" + msg);
            Notifier.result(app, "Epic 自动领取未完成", msg + "，请打开 App 查看日志或手动领取。", false);
            return;
        }
        retry++;
        Prefs.setAutoRunRetryCount(app, retry);
        Scheduler.scheduleRetry(app, Scheduler.RETRY_DELAY_MS);
        Prefs.log(app, "自动续跑（第 " + retry + " 次）：上次自动领取未完成，继续在后台处理剩余项目…");
        startClaimService(app, true);
    }

    private void startClaimService(Context app, boolean retry) {
        try {
            Intent i = new Intent(app, ClaimService.class);
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i);
            else app.startService(i);
        } catch (Exception e) {
            Prefs.log(app, (retry ? "后台续跑" : "后台任务") + "被系统拦截：" + e.getClass().getSimpleName());
            Notifier.result(app, "Epic 自动领取未执行", "系统拦截了后台启动，请打开 App 点「一键领取」", false);
        }
    }
}