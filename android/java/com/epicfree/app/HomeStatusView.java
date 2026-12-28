package com.epicfree.app;

import android.os.PowerManager;
import android.view.View;
import android.widget.ScrollView;
import android.widget.TextView;

/** 主页状态区（账号/下次检查/电池优化/自启动/上次运行/日志）的渲染。 */
final class HomeStatusView {
    private final TextView tvLoginStatus, tvNextAlarm, tvBattery, tvAutoStart, tvLastRun, tvLog;
    private final ScrollView svLog;

    HomeStatusView(MainActivity a) {
        tvLoginStatus = a.findViewById(R.id.tvLoginStatus);
        tvNextAlarm = a.findViewById(R.id.tvNextAlarm);
        tvBattery = a.findViewById(R.id.tvBattery);
        tvAutoStart = a.findViewById(R.id.tvAutoStart);
        tvLastRun = a.findViewById(R.id.tvLastRun);
        tvLog = a.findViewById(R.id.tvLog);
        svLog = a.findViewById(R.id.svLog);
        try { tvLog.setFocusable(false); tvLog.setFocusableInTouchMode(false); tvLog.clearFocus(); } catch (Exception e) { Util.warn("HomeStatusView", e); }
    }

    void render(MainActivity a) {
        int login = Prefs.getLogin(a);
        if (login == 1) {
            String name = Prefs.getCurrentAccountName(a);
            if (name.length() == 0) name = Prefs.getLoginName(a);
            tvLoginStatus.setText("已登录" + (name.length() > 0 ? "：" + name : " ✓"));
            tvLoginStatus.setTextColor(a.getColor(R.color.green));
        } else {
            tvLoginStatus.setText(login == 0 ? "未登录 · 请点下方「登录 Epic」" : "未登录（首次使用请先登录）");
            tvLoginStatus.setTextColor(a.getColor(R.color.orange));
        }

        long next = Scheduler.nextTrigger(System.currentTimeMillis());
        if (Prefs.isAuto(a)) {
            tvNextAlarm.setText("下次自动检查：" + MainActivity.fmtFriendly(next) + "（每天 00:07 / 12:07）");
        } else {
            tvNextAlarm.setText("自动领取未开启 · 每天 00:07 / 12:07 仍会检查，有新免费游戏时通知你");
        }

        boolean ignoring = false;
        try {
            PowerManager pm = (PowerManager) a.getSystemService(android.content.Context.POWER_SERVICE);
            ignoring = pm != null && pm.isIgnoringBatteryOptimizations(a.getPackageName());
        } catch (Exception e) { Util.warn("HomeStatusView", e); }
        if (ignoring) {
            tvBattery.setText("电池优化：已忽略 ✓ 后台可正常运行");
            tvBattery.setTextColor(a.getColor(R.color.green));
        } else {
            tvBattery.setText("电池优化：未忽略（可能影响后台自动领取）· 点此设置");
            tvBattery.setTextColor(a.getColor(R.color.orange));
        }

        int autoStart = AutoStartHelper.check(a);
        if (autoStart == AutoStartHelper.ALLOWED) {
            tvAutoStart.setText("自启动：已允许 ✓ 到点自动领取更稳");
            tvAutoStart.setTextColor(a.getColor(R.color.green));
        } else if (autoStart == AutoStartHelper.DENIED) {
            tvAutoStart.setText("自启动：未允许（可能影响自动领取）· 点此设置");
            tvAutoStart.setTextColor(a.getColor(R.color.orange));
        } else {
            tvAutoStart.setText("自启动：请确认已允许（可能影响自动领取）· 点此设置");
            tvAutoStart.setTextColor(a.getColor(R.color.orange));
        }

        long la = Prefs.getLastRunAt(a);
        if (la > 0) {
            tvLastRun.setText("上次运行：" + MainActivity.fmtTime(la, "MM-dd HH:mm") + " · " + Prefs.getLastRunSummary(a) + " · 查看详情 →");
            tvLastRun.setTextColor(a.getColor(R.color.accent));
        } else {
            tvLastRun.setText("上次运行：还没有运行记录");
            tvLastRun.setTextColor(a.getColor(R.color.sub));
        }

        String log = Prefs.getLog(a);
        tvLog.setText(log.length() == 0 ? "（暂无日志）" : log);
        svLog.post(() -> svLog.fullScroll(View.FOCUS_DOWN));
    }
}