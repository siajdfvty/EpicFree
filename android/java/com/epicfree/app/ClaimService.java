package com.epicfree.app;

import android.app.Notification;
import android.app.Service;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.graphics.PixelFormat;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.WebView;

import java.util.ArrayList;
import java.util.List;

/**
 * 后台自动领取（定时触发的前台服务）：
 * 1. 拉取免费游戏列表 -> 过滤出「正在免费且未领取」的条目
 * 2. 用不可见的 WebView 跑 ClaimEngine
 * 3. 需要人工验证时发通知，点通知进入 ClaimActivity 让用户操作
 */
public class ClaimService extends Service implements ClaimEngine.Listener {
    private static boolean RUNNING = false;

    public static boolean isRunning() { return RUNNING; }

    private final Handler H = new Handler(Looper.getMainLooper());
    private WebView web;
    private WebView probeWeb;
    private ExtrasProbe probe;
    private ClaimEngine engine;
    private PowerManager.WakeLock wake;
    private boolean engineStarted = false;
    private boolean handedOff = false;
    private WindowManager wm;
    private boolean overlayAttached = false;

    @Override public void onCreate() {
        super.onCreate();
        Notifier.ensureChannels(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (RUNNING) {
            try { startForeground(Notifier.ID_PROGRESS, Notifier.progress(this, "正在自动领取…")); } catch (Exception ignored) {}
            return START_NOT_STICKY;
        }
        RUNNING = true;
        try {
            startForeground(Notifier.ID_PROGRESS, Notifier.progress(this, "正在检查 Epic 免费游戏…"));
        } catch (Exception e) {
            Prefs.log(this, "前台服务启动失败：" + e.getClass().getSimpleName());
            RUNNING = false;
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "epicfree:claim");
                wake.setReferenceCounted(false);
                wake.acquire(15 * 60 * 1000L);
            }
        } catch (Exception ignored) {}
        new Thread(new Runnable() {
            @Override public void run() { loadGames(); }
        }, "epicfree-load").start();
        return START_NOT_STICKY;
    }

    private void loadGames() {
        final boolean checkOnly = !Prefs.isAuto(this);   // 没开「自动领取」：只检查并提醒有新免费游戏
        if (Prefs.getLogin(this) != 1) {
            Prefs.log(this, "定时检查：还没有登录 Epic 账号，跳过（请回 App 登录后再试）");
            if (!checkOnly) {
                Notifier.result(this, "Epic 自动领取未执行", "还没登录 Epic 账号（或登录已过期），请打开 App 点「登录 Epic / 打开商店」重新登录。", false);
            }
            H.post(new Runnable() { @Override public void run() { finishService(); } });
            return;
        }
        List<Game> pc = null;
        String pcErr = null;
        try {
            pc = EpicApi.fetchFreeGames(20000);
        } catch (Exception e) {
            pcErr = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        }
        final List<Game> fPc = pc;
        final String fErr = pcErr;
        H.post(new Runnable() { @Override public void run() { startProbe(checkOnly, fPc, fErr); } });
    }

    /** 后台同样要拿到「安卓手游 + 其他限免」：用一个不在界面上的 WebView 去商店页同源探测。 */
    private void startProbe(final boolean checkOnly, final List<Game> pc, final String pcErr) {
        if (!RUNNING) return;
        try {
            probeWeb = new WebView(getApplicationContext());
            probeWeb.setLayoutParams(new ViewGroup.LayoutParams(1080, 1920));
            probe = new ExtrasProbe(this, probeWeb, new ExtrasProbe.Callback() {
                @Override public void onResult(List<Game> list) { processGames(checkOnly, pc, list, pcErr); }
            });
            probe.start();
        } catch (Throwable t) {
            processGames(checkOnly, pc, null, pcErr);
        }
    }

    private void processGames(final boolean checkOnly, final List<Game> pc, final List<Game> extras, final String pcErr) {
        if (!RUNNING) return;
        try { if (probe != null) probe.cancel(); } catch (Exception ignored) {}
        probe = null;
        try { if (probeWeb != null) { probeWeb.destroy(); probeWeb = null; } } catch (Exception ignored) {}
        try {
            List<Game> all = Game.merge(pc, extras, Game.listFromJson(Prefs.getGamesJson(this)));
            if (all.isEmpty()) {
                Prefs.log(this, "定时检查：获取免费列表失败（" + (pcErr == null ? "没有数据" : pcErr) + "）");
                finishService();
                return;
            }
            Prefs.setGamesJson(this, Game.listToJson(all));
            if (checkOnly) {
                Notifier.announceNewGames(this, all);
                List<Game> left = Game.filterTodo(this, all);
                Prefs.log(this, left.isEmpty() ? "定时检查：当前没有新的免费游戏" : "定时检查：有 " + left.size() + " 个免费游戏/限免还没领，已发通知提醒");
                finishService();
                return;
            }
            Notifier.markKnown(this, all);
            final List<Game> todo = Game.filterTodo(this, all);
            if (todo.isEmpty()) {
                Prefs.log(this, "定时检查：本期免费游戏均已领取，无需操作");
                finishService();
                return;
            }
            startEngine(todo);
        } catch (Exception e) {
            final String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            Prefs.log(this, "定时检查：处理免费列表失败（" + msg + "）");
            finishService();
        }
    }

    private void startEngine(List<Game> todo) {
        if (!RUNNING || engineStarted) return;
        engineStarted = true;
        try {
            web = new WebView(getApplicationContext());
            try { web.resumeTimers(); } catch (Exception ignored) {}
            // 有「悬浮窗」权限就挂到一个几乎全透明的悬浮窗上：页面会正常布局、能被注入真实触摸（自动点验证框）
            if (!attachOverlay(web)) web.setLayoutParams(new ViewGroup.LayoutParams(1080, 1920));
            engine = new ClaimEngine(this, web, todo, this, 90_000L);
            engine.start();
        } catch (Throwable t) {
            Prefs.log(this, "后台 WebView 启动失败：" + t);
            detachOverlay();
            finishService();
        }
    }

    private boolean attachOverlay(WebView w) {
        try {
            if (!Settings.canDrawOverlays(this)) return false;
            WindowManager m = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (m == null) return false;
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
            lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
            lp.format = PixelFormat.TRANSLUCENT;
            lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
            lp.width = dm.widthPixels;
            lp.height = dm.heightPixels;
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.alpha = 0.01f;
            m.addView(w, lp);
            wm = m;
            overlayAttached = true;
            return true;
        } catch (Throwable t) {
            overlayAttached = false;
            wm = null;
            return false;
        }
    }

    private void detachOverlay() {
        try {
            if (overlayAttached && wm != null && web != null) wm.removeView(web);
        } catch (Exception ignored) {}
        overlayAttached = false;
    }

    private void finishService() {
        try { if (engine != null) engine.stop(); } catch (Exception ignored) {}
        try { if (probe != null) probe.cancel(); } catch (Exception ignored) {}
        probe = null;
        try { if (probeWeb != null) { probeWeb.destroy(); probeWeb = null; } } catch (Exception ignored) {}
        detachOverlay();
        try { if (web != null) { web.destroy(); web = null; } } catch (Exception ignored) {}
        try { stopForeground(true); } catch (Exception ignored) {}
        releaseWake();
        RUNNING = false;
        stopSelf();
    }

    private void releaseWake() {
        try {
            if (wake != null && wake.isHeld()) wake.release();
        } catch (Exception ignored) {}
        wake = null;
    }

    @Override public void onDestroy() {
        try { if (engine != null) engine.stop(); } catch (Exception ignored) {}
        try { if (probe != null) probe.cancel(); } catch (Exception ignored) {}
        detachOverlay();
        releaseWake();
        RUNNING = false;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    // ---------------- ClaimEngine.Listener ----------------

    @Override public void onLog(String line) {
        Prefs.log(this, line);
    }

    @Override public void onProgress(String text) {
        Notifier.updateProgress(this, text);
    }

    @Override public void onGameUpdate(Game g) {}

    @Override public void onUserAction(String kind, String msg) {
        if (handedOff) return;
        handedOff = true;
        String text;
        if ("captcha".equals(kind)) text = "出现人机验证：正在自动尝试勾选；若没通过，点此通知打开页面手动完成";
        else if ("gate".equals(kind)) text = "Epic 要求确认年龄/内容，点击本通知打开页面点「继续」";
        else text = "遇到安全验证：正在自动尝试；若卡住，点此通知打开页面点一下验证框";
        Notifier.actionNeeded(this, text);
        Prefs.log(this, "需要你手动操作：" + text + "；后台流程已暂停，转交 App 页面处理");
        // 停掉后台的隐形页面，避免和用户打开的可见页面同时操作
        try { if (engine != null) engine.stop(); } catch (Exception ignored) {}
        H.postDelayed(new Runnable() { @Override public void run() { finishService(); } }, 800);
    }

    @Override public void onFinished(String summary, int claimed, int existed, int failed) {
        Notifier.cancelAction(this);
        Prefs.log(this, "定时检查结束：" + summary);
        Prefs.setLastRun(this, summary);
        if (claimed > 0 || existed > 0) {
            Notifier.result(this, "Epic 喜加一：" + summary, "本次：" + summary, false);
        } else if (failed > 0) {
            Notifier.result(this, "Epic 自动领取未完成", summary + "，点击打开 App 查看日志", true);
        }
        H.postDelayed(new Runnable() { @Override public void run() { finishService(); } }, 1500);
    }
}