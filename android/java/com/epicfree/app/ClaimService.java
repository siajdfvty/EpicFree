package com.epicfree.app;

import android.app.Notification;
import android.app.Service;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.view.ViewGroup;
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
    public static boolean isRunning() { return RunState.isRunning(); }

    /** 供「运行中」观察页面读取的实时状态（不启动第二个领取引擎）。 */
    public static String liveProgress() { return RunState.progress(); }

    public static List<Game> liveGames() { return RunState.games(); }

    public static List<String> liveLogs() { return RunState.logs(); }

    /** 从观察页面点「停止后台领取」：只停后台服务并取消续跑，不影响调用线程。 */
    public static void stopRunningFromUi() {
        final ClaimService s = RunState.service();
        if (s == null) return;
        s.H.post(new Runnable() {
            @Override public void run() {
                if (!RunState.isRunning()) return;
                Prefs.log(s, "已手动停止后台自动领取，已取消中断续跑");
                RunState.setProgress("已手动停止后台自动领取");
                s.finishService();
            }
        });
    }

    private final Handler H = new Handler(Looper.getMainLooper());
    private WebView web;
    private WebView probeWeb;
    private WebView syncWeb;
    private LibrarySync libSync;
    private ExtrasProbe probe;
    private ClaimEngine engine;
    private PowerManager.WakeLock wake;
    private boolean engineStarted = false;
    private boolean handedOff = false;

    @Override public void onCreate() {
        super.onCreate();
        RunState.setService(this);
        Notifier.ensureChannels(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (RunState.isRunning()) {
            try { startForeground(Notifier.ID_PROGRESS, Notifier.progress(this, "正在自动领取…")); } catch (Exception e) { Util.warn("ClaimService", e); }
            return START_NOT_STICKY;
        }
        if (RunState.isForegroundClaimRunning()) {
            // 前台领取页的引擎仍在跑（例如按 Home 后退到后台）：后台任务本次让路，续跑闹钟会稍后再试
            try { startForeground(Notifier.ID_PROGRESS, Notifier.progress(this, "前台领取进行中，后台任务已让路")); } catch (Exception e) { Util.warn("ClaimService", e); }
            try { stopForeground(STOP_FOREGROUND_REMOVE); } catch (Exception e) { Util.warn("ClaimService", e); }
            stopSelf();
            return START_NOT_STICKY;
        }
        RunState.setRunning(true);
        RunState.reset("正在检查 Epic 免费游戏…");
        try {
            startForeground(Notifier.ID_PROGRESS, Notifier.progress(this, "正在检查 Epic 免费游戏…"));
        } catch (Exception e) {
            Prefs.log(this, "前台服务启动失败：" + e.getClass().getSimpleName());
            RunState.setRunning(false);
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "epicfree:claim");
                wake.setReferenceCounted(false);
                wake.acquire(60 * 60 * 1000L);
            }
        } catch (Exception e) { Util.warn("ClaimService", e); }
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
        if (!RunState.isRunning()) return;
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
        if (!RunState.isRunning()) return;
        try { if (probe != null) probe.cancel(); } catch (Exception e) { Util.warn("ClaimService", e); }
        probe = null;
        try { if (probeWeb != null) { probeWeb.destroy(); probeWeb = null; } } catch (Exception e) { Util.warn("ClaimService", e); }
        try {
            List<Game> all = Prefs.mergeAndSaveGames(this, pc, extras);
            if (all.isEmpty()) {
                Prefs.log(this, "定时检查：获取免费列表失败（" + (pcErr == null ? "没有数据" : pcErr) + "）");
                finishService(!checkOnly);
                return;
            }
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
                boolean logged = Prefs.getLogin(this) == 1;
                int curCount = 0, skipCount = 0;
                for (Game g : all) {
                    if (!g.isCurrent()) continue;
                    curCount++;
                    if (Prefs.isSkipped(this, g.id) || (logged && g.hardRegionBlocked())) skipCount++;
                }
                String msg;
                if (curCount > 0 && skipCount == curCount) msg = "定时检查：本期免费内容均已设为不领取，无需操作";
                else if (skipCount > 0) msg = "定时检查：本期免费内容均已处理（已领取或已设为不领取），无需操作";
                else msg = "定时检查：本期免费游戏均已领取，无需操作";
                Prefs.log(this, msg);
                finishService();
                return;
            }
            Prefs.log(this, "定时领取：后台自动领取中（不打开前台页面，通知栏可看进度）");
            startEngine(todo);
        } catch (Exception e) {
            final String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            Prefs.log(this, "定时检查：处理免费列表失败（" + msg + "）");
            finishService(!checkOnly);
        }
    }

    private void startEngine(List<Game> todo) {
        if (!RunState.isRunning() || engineStarted) return;
        engineStarted = true;
        // 观察页面按队列里的 Game 对象实时看状态；ClaimEngine 内部也是同一批对象
        RunState.setGames(todo);
        try {
            web = new WebView(getApplicationContext());
            try { web.resumeTimers(); } catch (Exception e) { Util.warn("ClaimService", e); }
            web.setLayoutParams(new ViewGroup.LayoutParams(1080, 1920));
            engine = new ClaimEngine(this, web, todo, this, 90_000L);
            engine.start();
        } catch (Throwable t) {
            Prefs.log(this, "后台 WebView 启动失败：" + t);
            finishService(Prefs.isAuto(this));
        }
    }

    private void finishService() { finishService(false); }

    /** keepResume=true 时保留「自动领取未完成」标记和续跑闹钟（用于临时失败/等待下一次续跑）。 */
    private void finishService(boolean keepResume) {
        try { if (libSync != null) libSync.cancel(); } catch (Exception e) { Util.warn("ClaimService", e); }
        libSync = null;
        try { if (syncWeb != null) { syncWeb.destroy(); syncWeb = null; } } catch (Exception e) { Util.warn("ClaimService", e); }
        try { if (engine != null) engine.stop(); } catch (Exception e) { Util.warn("ClaimService", e); }
        try { if (probe != null) probe.cancel(); } catch (Exception e) { Util.warn("ClaimService", e); }
        probe = null;
        try { if (probeWeb != null) { probeWeb.destroy(); probeWeb = null; } } catch (Exception e) { Util.warn("ClaimService", e); }
        try { if (web != null) { web.destroy(); web = null; } } catch (Exception e) { Util.warn("ClaimService", e); }
        try { stopForeground(STOP_FOREGROUND_REMOVE); } catch (Exception e) { Util.warn("ClaimService", e); }
        releaseWake();
        if (!keepResume) Scheduler.stopResume(this, null);
        RunState.setRunning(false);
        stopSelf();
    }

    private void releaseWake() {
        try {
            if (wake != null && wake.isHeld()) wake.release();
        } catch (Exception e) { Util.warn("ClaimService", e); }
        wake = null;
    }

    @Override public void onDestroy() {
        try { if (libSync != null) libSync.cancel(); } catch (Exception e) { Util.warn("ClaimService", e); }
        libSync = null;
        try { if (syncWeb != null) { syncWeb.destroy(); syncWeb = null; } } catch (Exception e) { Util.warn("ClaimService", e); }
        try { if (engine != null) engine.stop(); } catch (Exception e) { Util.warn("ClaimService", e); }
        try { if (probe != null) probe.cancel(); } catch (Exception e) { Util.warn("ClaimService", e); }
        try { if (probeWeb != null) { probeWeb.destroy(); probeWeb = null; } } catch (Exception e) { Util.warn("ClaimService", e); }
        try { if (web != null) { web.destroy(); web = null; } } catch (Exception e) { Util.warn("ClaimService", e); }
        releaseWake();
        RunState.setRunning(false);
        if (RunState.service() == this) RunState.setService(null);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    // ---------------- ClaimEngine.Listener ----------------

    @Override public void onLog(String line) {
        Prefs.log(this, line);
        RunState.appendLog(line);
    }

    @Override public void onProgress(String text) {
        RunState.setProgress(text);
        Notifier.updateProgress(this, text);
    }

    @Override public void onGameUpdate(Game g) {}
    @Override public void onHold(Game g, String text) {}

    @Override public void onUserActionCleared() {}

    @Override public void onUserAction(String kind, String msg) {
        if (handedOff) return;
        // 人机验证 / 安全验证 / 年龄内容确认全部改为手动：后台不自动点验证框，直接发通知并转交用户处理
        handOffToUser(kind == null ? "" : kind);
    }

    /** 遇到需要用户手动处理的验证或门槛：发通知并暂停后台，让用户进页面手动完成。 */
    private void handOffToUser(String kind) {
        if (handedOff || !RunState.isRunning()) return;
        handedOff = true;
        String text;
        if ("captcha".equals(kind)) text = "出现人机验证，后台流程已暂停；点此打开页面手动完成验证";
        else if ("gate".equals(kind)) text = "Epic 要求确认年龄/内容，点击本通知打开页面点「继续」";
        else text = "出现安全验证，后台流程已暂停；点此打开页面手动完成验证";
        Notifier.actionNeeded(this, text);
        Prefs.log(this, "需要你手动操作：" + text);
        RunState.setProgress("需要人工验证，后台流程已暂停");
        Scheduler.stopResume(this, null);
        // 停掉后台的隐形页面，避免和用户打开的可见页面同时操作
        try { if (engine != null) engine.stop(); } catch (Exception e) { Util.warn("ClaimService", e); }
        H.postDelayed(new Runnable() { @Override public void run() { finishService(); } }, 800);
    }

    @Override public void onFinished(final String summary, final int claimed, final int existed, final int failed, final int pending) {
        Notifier.cancelAction(this);
        Scheduler.stopResume(this, null);
        Prefs.log(this, "定时检查结束：" + summary);
        Prefs.setLastRun(this, summary);
        final List<Game> queue = engine != null ? new ArrayList<>(engine.getQueue()) : new ArrayList<>();
        // 先存一份结果详情，避免同步 Epic 库期间服务被结束或用户提前离开导致没有记录
        Results.save(this, summary, null, queue);
        boolean hasResult = claimed > 0 || existed > 0 || failed > 0 || pending > 0;
        if (hasResult) Notifier.resultForRun(this, summary, claimed, existed, failed, pending, null);
        if (hasResult && Prefs.getLogin(this) == 1) {
            try {
                Notifier.updateProgress(this, "领取结束，正在同步 Epic 库…");
                syncWeb = new WebView(getApplicationContext());
                syncWeb.setLayoutParams(new ViewGroup.LayoutParams(1, 1));
                libSync = new LibrarySync(this, syncWeb);
                libSync.start(queue, (ok, count, matched, err) -> {
                    libSync = null;
                    String extra = ok ? ("已同步 Epic 库" + (matched > 0 ? "，确认已入库 " + matched + " 项" : ""))
                            : ("Epic 库同步失败：" + err);
                    Prefs.log(this, "定时领取同步：" + extra);
                    Results.save(ClaimService.this, summary, extra, queue);
                    Notifier.resultForRun(this, summary, claimed, existed, failed, pending, extra);
                    H.postDelayed(new Runnable() { @Override public void run() { finishService(); } }, 1500);
                });
                return;
            } catch (Throwable t) {
                Prefs.log(this, "定时领取同步启动失败：" + t.getClass().getSimpleName());
            }
        }
        Results.save(this, summary, null, queue);
        if (!hasResult) Notifier.resultForRun(this, summary, claimed, existed, failed, pending, null);
        H.postDelayed(new Runnable() { @Override public void run() { finishService(); } }, 1500);
    }
}