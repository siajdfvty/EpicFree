package com.epicfree.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.webkit.CookieManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 主页面：账号状态、自动领取开关、本期免费游戏、日志。 */
public class MainActivity extends Activity {
    private static final int REQ_NOTIF = 100;

    private TextView tvLoginStatus, tvNextAlarm, tvBattery, tvOverlay, tvLastRun, tvGamesUpdated, tvLog;
    private TextView btnClaim, btnLogin, btnClear, btnClearLog, btnTestNotif, btnHistory;
    private Switch swAuto;
    private LinearLayout listGames;
    private ScrollView svLog;
    private boolean settingUi = false;
    private List<Game> games = new ArrayList<>();

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        Notifier.ensureChannels(this);

        tvLoginStatus = findViewById(R.id.tvLoginStatus);
        tvNextAlarm = findViewById(R.id.tvNextAlarm);
        tvBattery = findViewById(R.id.tvBattery);
        tvOverlay = findViewById(R.id.tvOverlay);
        tvLastRun = findViewById(R.id.tvLastRun);
        tvGamesUpdated = findViewById(R.id.tvGamesUpdated);
        tvLog = findViewById(R.id.tvLog);
        btnClaim = findViewById(R.id.btnClaim);
        btnLogin = findViewById(R.id.btnLogin);
        btnClear = findViewById(R.id.btnClear);
        btnClearLog = findViewById(R.id.btnClearLog);
        btnTestNotif = findViewById(R.id.btnTestNotif);
        btnHistory = findViewById(R.id.btnHistory);
        swAuto = findViewById(R.id.swAuto);
        listGames = findViewById(R.id.listGames);
        svLog = findViewById(R.id.svLog);

        swAuto.setOnCheckedChangeListener((b, checked) -> {
            if (settingUi) return;
            Prefs.setAuto(this, checked);
            if (checked) {
                askNotificationPermission();
                Scheduler.scheduleNext(this);
                Prefs.log(this, "已开启自动领取（每天 00:07 / 12:07 检查）");
                if (Prefs.getLogin(this) != 1) toast("已开启；提示：还没有检测到登录，请先点「登录 Epic」");
                else toast("已开启自动领取：每天 00:07、12:07 自动检查");
            } else {
                Prefs.log(this, "已关闭自动领取");
                toast("已关闭自动领取");
            }
            refreshUi();
        });

        btnClaim.setOnClickListener(v -> onClaimClick());
        btnLogin.setOnClickListener(v -> openLogin());
        btnClear.setOnClickListener(v -> confirmClearLogin());
        btnClearLog.setOnClickListener(v -> { Prefs.clearLog(this); refreshUi(); });
        tvBattery.setOnClickListener(v -> onBatteryClick());
        tvOverlay.setOnClickListener(v -> onOverlayClick());
        btnTestNotif.setOnClickListener(v -> onTestNotif());
        btnHistory.setOnClickListener(v -> startActivity(new Intent(this, HistoryActivity.class)));
        askNotificationPermission();
    }

    @Override protected void onResume() {
        super.onResume();
        Scheduler.scheduleNext(this);
        refreshUi();
        refreshGames(false);
    }

    // ---------------- 动作 ----------------

    private void openLogin() {
        Intent i = new Intent(this, StoreWebActivity.class);
        i.putExtra(StoreWebActivity.EXTRA_URL, Web.LOGIN_URL);
        startActivity(i);
    }

    private void confirmClearLogin() {
        new AlertDialog.Builder(this)
                .setTitle("清除登录数据")
                .setMessage("将清除 App 内保存的 Epic 登录 Cookie 和登录状态（不会删已领取记录）。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清除", (d, w) -> {
                    CookieManager cm = CookieManager.getInstance();
                    cm.removeAllCookies(success -> runOnUiThread(() -> {
                        try { cm.flush(); } catch (Exception ignored) {}
                        Prefs.setLogin(this, false, "");
                        Prefs.log(this, "已清除登录数据");
                        refreshUi();
                        toast("已清除登录数据");
                    }));
                }).show();
    }

    private void onBatteryClick() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean ignoring = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        if (ignoring) { toast("已忽略电池优化，后台自动领取可正常运行"); return; }
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); } catch (Exception ignored) {}
        }
    }

    private void askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                try { requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF); } catch (Exception ignored) {}
            }
        }
    }

    private void onOverlayClick() {
        boolean ok = false;
        try { ok = Settings.canDrawOverlays(this); } catch (Exception ignored) {}
        if (ok) { toast("已开启悬浮窗权限：后台自动领取时可自动勾选人机验证复选框"); return; }
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            try { startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)); } catch (Exception ignored) {}
        }
    }

    private void onTestNotif() {
        Notifier.ensureChannels(this);
        Notifier.result(this, "Epic 喜加一 · 测试通知", "通知正常：领到游戏、有新免费游戏、需要你验证时都会在这里提醒你。", false);
        Prefs.log(this, "已发送测试通知");
        boolean ok = true;
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            ok = false;
            askNotificationPermission();
        }
        refreshUi();
        toast(ok ? "已发送测试通知，请下拉通知栏查看" : "还没给通知权限：在弹窗里点「允许」，再点一次测试");
    }

    private void onClaimClick() {
        askNotificationPermission();
        final List<Game> todo = Game.filterTodo(this, games);
        if (!todo.isEmpty()) { startClaim(todo); return; }
        btnClaim.setEnabled(false);
        btnClaim.setText("正在获取免费游戏列表…");
        new Thread(() -> {
            try {
                List<Game> list = EpicApi.fetchFreeGames(20000);
                Prefs.setGamesJson(this, Game.listToJson(list));
                final List<Game> t = Game.filterTodo(this, list);
                runOnUiThread(() -> {
                    btnClaim.setEnabled(true);
                    btnClaim.setText("一键领取本期免费游戏");
                    renderGames(list);
                    if (t.isEmpty()) toast("本期免费游戏都已领取过，或当前没有免费游戏");
                    else startClaim(t);
                });
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                runOnUiThread(() -> {
                    btnClaim.setEnabled(true);
                    btnClaim.setText("一键领取本期免费游戏");
                    toast("获取列表失败：" + msg);
                });
            }
        }, "epicfree-list").start();
    }

    private void startClaim(List<Game> todo) {
        Intent i = new Intent(this, ClaimActivity.class);
        i.putExtra(ClaimActivity.EXTRA_GAMES, Game.listToJson(todo));
        startActivity(i);
    }

    // ---------------- 刷 UI ----------------

    private void refreshUi() {
        settingUi = true;
        swAuto.setChecked(Prefs.isAuto(this));
        settingUi = false;

        int login = Prefs.getLogin(this);
        if (login == 1) {
            String name = Prefs.getLoginName(this);
            tvLoginStatus.setText("已登录" + (name.length() > 0 ? "：" + name : " ✓"));
            tvLoginStatus.setTextColor(getColor(R.color.green));
        } else {
            tvLoginStatus.setText(login == 0 ? "未登录 · 请点下方「登录 Epic」" : "未登录（首次使用请先登录）");
            tvLoginStatus.setTextColor(getColor(R.color.orange));
        }

        long next = Scheduler.nextTrigger(System.currentTimeMillis());
        if (Prefs.isAuto(this)) {
            tvNextAlarm.setText("下次自动检查：" + fmtFriendly(next) + "（每天 00:07 / 12:07）");
        } else {
            tvNextAlarm.setText("自动领取未开启 · 每天 00:07 / 12:07 仍会检查，有新免费游戏时通知你");
        }

        boolean ignoring = false;
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            ignoring = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception ignored) {}
        if (ignoring) {
            tvBattery.setText("电池优化：已忽略 ✓ 后台可正常运行");
            tvBattery.setTextColor(getColor(R.color.green));
        } else {
            tvBattery.setText("电池优化：未忽略（可能影响后台自动领取）· 点此设置");
            tvBattery.setTextColor(getColor(R.color.orange));
        }

        boolean overlay = false;
        try { overlay = Settings.canDrawOverlays(this); } catch (Exception ignored) {}
        if (overlay) {
            tvOverlay.setText("悬浮窗权限：已开启 ✓ 后台运行时能自动勾选人机验证");
            tvOverlay.setTextColor(getColor(R.color.green));
        } else {
            tvOverlay.setText("悬浮窗权限：未开启 · 点此授权（后台自动过人机验证用，不影响手动领取）");
            tvOverlay.setTextColor(getColor(R.color.orange));
        }

        long la = Prefs.getLastRunAt(this);
        if (la > 0) tvLastRun.setText("上次运行：" + fmtTime(la, "MM-dd HH:mm") + " · " + Prefs.getLastRunSummary(this));
        else tvLastRun.setText("上次运行：还没有运行记录");

        String log = Prefs.getLog(this);
        tvLog.setText(log.length() == 0 ? "（暂无日志）" : log);
        svLog.post(() -> svLog.fullScroll(View.FOCUS_DOWN));
    }

    private void refreshGames(boolean force) {
        long at = Prefs.getGamesAt(this);
        List<Game> cached = Game.listFromJson(Prefs.getGamesJson(this));
        if (at > 0) renderGames(cached);
        if (!force && at > 0 && System.currentTimeMillis() - at < 120_000L) return;
        new Thread(() -> {
            try {
                List<Game> list = EpicApi.fetchFreeGames(20000);
                Prefs.setGamesJson(this, Game.listToJson(list));
                runOnUiThread(() -> {
                    renderGames(list);
                    Notifier.announceNewGames(this, list);
                });
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                runOnUiThread(() -> tvGamesUpdated.setText("列表获取失败：" + msg + (at > 0 ? "（显示的是缓存）" : "")));
            }
        }, "epicfree-list").start();
    }

    private void renderGames(List<Game> list) {
        games = list == null ? new ArrayList<>() : list;
        listGames.removeAllViews();
        LayoutInflater inf = LayoutInflater.from(this);
        long now = System.currentTimeMillis();
        boolean any = false;
        for (Game g : games) {
            boolean cur = g.isCurrent();
            boolean soon = g.upcoming && g.startMs > now && g.startMs - now <= 8L * 24 * 3600 * 1000;
            if (!cur && !soon) continue;
            any = true;
            View row = inf.inflate(R.layout.item_game, listGames, false);
            ImageLoader.load(this, (ImageView) row.findViewById(R.id.ivGameIcon), g.image);
            ((TextView) row.findViewById(R.id.tvGameTitle)).setText(g.title);
            String sub;
            if (g.upcoming) {
                sub = "即将开始 · " + fmtTime(g.startMs, "MM-dd HH:mm") + " 起免费";
            } else {
                sub = "截止 " + fmtTime(g.endMs, "MM-dd HH:mm") + (g.originalPrice > 0 ? " · 原价 " + fmtPrice(g) : "");
            }
            ((TextView) row.findViewById(R.id.tvGameSub)).setText(sub);
            TextView chip = row.findViewById(R.id.tvGameChip);
            String st = Prefs.claimedStatus(this, g.id);
            int bg, fg;   // 颜色资源 id（浅色 / 深色模式各有一套，见 values-night/colors.xml）
            String label;
            if (g.upcoming) { label = "即将开始"; bg = R.color.chip_soon_bg; fg = R.color.chip_soon_fg; }
            else if ("claimed".equals(st)) { label = "已领取"; bg = R.color.chip_ok_bg; fg = R.color.chip_ok_fg; }
            else if ("existed".equals(st)) { label = "已在库中"; bg = R.color.chip_ok_bg; fg = R.color.chip_ok_fg; }
            else if (cur) { label = "可领取"; bg = R.color.chip_wait_bg; fg = R.color.chip_wait_fg; }
            else { label = "已结束"; bg = R.color.chip_off_bg; fg = R.color.chip_off_fg; }
            chip.setText(label);
            chip.setTextColor(getColor(fg));
            if (chip.getBackground() instanceof GradientDrawable) {
                ((GradientDrawable) chip.getBackground().mutate()).setColor(getColor(bg));
            }
            listGames.addView(row);
        }
        if (!any) {
            TextView tv = new TextView(this);
            tv.setText("本期暂无免费游戏（Epic 通常在北京时间周五 00:00 前后更新）");
            tv.setTextColor(getColor(R.color.sub));
            tv.setTextSize(14);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, dp(20), 0, dp(20));
            listGames.addView(tv);
        }
        long at = Prefs.getGamesAt(this);
        tvGamesUpdated.setText(at > 0 ? "更新于 " + fmtTime(at, "MM-dd HH:mm") + " · 每天 00:07 / 12:07 自动检查" : "");
    }

    // ---------------- 工具 ----------------

    public static String fmtTime(long ms, String pattern) {
        return new SimpleDateFormat(pattern, Locale.CHINA).format(new Date(ms));
    }

    public static String fmtFriendly(long ms) {
        Calendar today = Calendar.getInstance();
        Calendar target = Calendar.getInstance();
        target.setTimeInMillis(ms);
        if (today.get(Calendar.YEAR) == target.get(Calendar.YEAR) && today.get(Calendar.DAY_OF_YEAR) == target.get(Calendar.DAY_OF_YEAR)) {
            return "今天 " + fmtTime(ms, "HH:mm");
        }
        today.add(Calendar.DAY_OF_YEAR, 1);
        if (today.get(Calendar.YEAR) == target.get(Calendar.YEAR) && today.get(Calendar.DAY_OF_YEAR) == target.get(Calendar.DAY_OF_YEAR)) {
            return "明天 " + fmtTime(ms, "HH:mm");
        }
        return fmtTime(ms, "MM-dd HH:mm");
    }

    public static String fmtPrice(Game g) {
        String cur = g.currency == null ? "" : g.currency;
        String sym;
        if ("CNY".equalsIgnoreCase(cur)) sym = "¥";
        else if ("USD".equalsIgnoreCase(cur)) sym = "$";
        else if ("EUR".equalsIgnoreCase(cur)) sym = "€";
        else sym = cur + " ";
        if (Math.abs(g.originalPrice - Math.rint(g.originalPrice)) < 0.005) return sym + String.format(Locale.US, "%.0f", g.originalPrice);
        return sym + String.format(Locale.US, "%.2f", g.originalPrice);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}