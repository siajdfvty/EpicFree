package com.epicfree.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 主页面：账号状态、自动领取开关、本期免费游戏、日志。 */
public class MainActivity extends Activity {
    private static final int REQ_NOTIF = 100;

    private TextView btnClaim, btnLogin, btnSwitch, btnClear, btnClearLog, btnTestNotif, btnHistory, btnRefreshGames;
    private Switch swAuto;
    private ScrollView svMain;
    private WebView probeWeb;
    private ExtrasProbe probe;
    private WebView autoSyncWeb;
    private LibrarySync autoLibSync;
    private HomeGameList gameList;
    private HomeStatusView statusView;
    String autoSyncAttemptedAccount = "";   // 本次启动已为哪个账号尝试过首次库存同步，失败不循环重试
    private int loadSeq = 0;
    private boolean loadingList = false;
    private boolean settingUi = false;
    private static final long LIST_CACHE_TTL_MS = 10 * 60_000L;   // 免费列表缓存 10 分钟，避免每次回主页都重新跑隐藏探测
    private boolean childLaunched = false;   // 从本页打开商店/领取/历史页再返回时，不强制回到顶部
    String lastLoginSig = null;      // 上一次回到主页时的登录账号标识，用于识别登录/切换账号成功
    private boolean timeUiRegistered = false;
    // 页面在前台时系统时间/时区变了，立刻刷新「下次自动检查」文案（重排闹钟由 EpicApp / TimeChangeReceiver 负责）
    private final BroadcastReceiver timeUiReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            refreshUi();
        }
    };

    private interface LoadCb { void onLoaded(List<Game> list, String err); }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        Notifier.ensureChannels(this);

        gameList = new HomeGameList(this);
        statusView = new HomeStatusView(this);

        btnClaim = findViewById(R.id.btnClaim);
        btnLogin = findViewById(R.id.btnLogin);
        btnSwitch = findViewById(R.id.btnSwitch);
        btnClear = findViewById(R.id.btnClear);
        btnClearLog = findViewById(R.id.btnClearLog);
        btnTestNotif = findViewById(R.id.btnTestNotif);
        btnHistory = findViewById(R.id.btnHistory);
        btnRefreshGames = findViewById(R.id.btnRefreshGames);
        btnRefreshGames.setOnClickListener(v -> refreshGames(true));
        swAuto = findViewById(R.id.swAuto);
        svMain = findViewById(R.id.svMain);
        // 主页探测 WebView 改成需要刷新时才创建，避免打开主页就初始化一个完整 WebView
        scrollToTop();

        // 点「上次运行」查看领了哪些、跳过了哪些及原因
        findViewById(R.id.tvLastRun).setOnClickListener(v -> {
            String lr = Prefs.getLastResult(this);
            if ((lr == null || lr.length() == 0) && Prefs.getLastRunAt(this) > 0) {
                // 兼容升级前没存详情的旧记录：用已保存的各条目结果 / 当前免费列表重建一份
                Results.save(this, Prefs.getLastRunSummary(this), "", null);
                lr = Prefs.getLastResult(this);
            }
            if (lr == null || lr.length() == 0) { toast("还没有可查看的领取记录，先领取一次再点这里"); return; }
            childLaunched = true;
            startActivity(new Intent(this, ResultActivity.class));
        });

        swAuto.setOnCheckedChangeListener((b, checked) -> {
            if (settingUi) return;
            Prefs.setAuto(this, checked);
            if (checked) {
                askNotificationPermission();
                Scheduler.scheduleNext(this);
                Prefs.log(this, "已开启自动领取（每天 00:07 / 12:07 后台检查；被中断后每 10 分钟自动续跑，最多 6 次）");
                if (Prefs.getLogin(this) != 1) toast("已开启；提示：还没有检测到登录，请先点「登录 Epic」");
                else toast("已开启自动领取：每天 00:07、12:07 后台自动检查");
            } else {
                Scheduler.stopResume(this, null);
                Prefs.log(this, "已关闭自动领取");
                toast("已关闭自动领取");
            }
            refreshUi();
        });

        btnClaim.setOnClickListener(v -> onClaimClick());
        btnLogin.setOnClickListener(v -> openLogin());
        btnSwitch.setOnClickListener(v -> showSwitchDialog());
        btnClear.setOnClickListener(v -> confirmClearLogin());
        btnClearLog.setOnClickListener(v -> { Prefs.clearLog(this); refreshUi(); });
        findViewById(R.id.tvBattery).setOnClickListener(v -> onBatteryClick());
        findViewById(R.id.tvAutoStart).setOnClickListener(v -> onAutoStartClick());
        btnTestNotif.setOnClickListener(v -> onTestNotif());
        btnHistory.setOnClickListener(v -> { stopProbeAndRecycle(); childLaunched = true; startActivity(new Intent(this, HistoryActivity.class)); });
        askNotificationPermission();
        lastLoginSig = loginSignature();
        // 已登录时顺手刷新一次当前账号快照，确保 /id 账号中心会话也保存下来（旧版快照没有这一段）
        if (Prefs.getLogin(this) == 1) {
            try { CookieStore.snapshotCurrentAccount(this); } catch (Exception e) { Util.warn("MainActivity", e); }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (!childLaunched) scrollToTop();
        childLaunched = false;
        Scheduler.scheduleNext(this);
        if (!timeUiRegistered) {
            try {
                IntentFilter tf = new IntentFilter();
                tf.addAction(Intent.ACTION_TIME_CHANGED);
                tf.addAction(Intent.ACTION_TIMEZONE_CHANGED);
                if (Build.VERSION.SDK_INT >= 33) registerReceiver(timeUiReceiver, tf, Context.RECEIVER_NOT_EXPORTED);
                else registerReceiver(timeUiReceiver, tf);
                timeUiRegistered = true;
            } catch (Exception e) { Util.warn("MainActivity", e); }
        }
        refreshUi();
        String sig = loginSignature();
        boolean wasLogged = lastLoginSig != null && lastLoginSig.startsWith("1|");
        boolean nowLogged = Prefs.getLogin(this) == 1;
        boolean accountChanged = lastLoginSig != null && !sig.equals(lastLoginSig);
        lastLoginSig = sig;
        if (accountChanged && nowLogged) {
            // 刚在商店/登录页完成登录，或切换账号后自动登录成功并回到主页：强制刷新本期免费内容
            refreshGames(true, wasLogged ? "切换账号后自动刷新本期免费内容" : "登录后自动刷新本期免费内容");
        } else {
            refreshGames(false, null);
        }
        maybeStartAutoLibrarySync();
    }

    @Override protected void onPause() {
        if (timeUiRegistered) {
            try { unregisterReceiver(timeUiReceiver); } catch (Exception e) { Util.warn("MainActivity", e); }
            timeUiRegistered = false;
        }
        super.onPause();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        scrollToTop();
        refreshUi();
    }

    private void scrollToTop() {
        if (svMain == null) return;
        svMain.post(() -> { if (svMain != null) svMain.scrollTo(0, 0); });
        svMain.postDelayed(() -> { if (svMain != null && !isFinishing()) svMain.scrollTo(0, 0); }, 180);
    }

    // ---------------- 动作 ----------------

    /** 停止并销毁主页当前隐藏探测页；进入领取 / 商店 / 历史等页面之前调用，减少同时运行的 WebView。 */
    void stopProbeAndRecycle() {
        stopAutoLibrarySync();
        try { if (probe != null) { probe.cancelAndDeliver(); probe = null; } } catch (Exception e) { Util.warn("MainActivity", e); }
        try { if (probeWeb != null) { probeWeb.stopLoading(); probeWeb.destroy(); } } catch (Exception e) { Util.warn("MainActivity", e); }
        probeWeb = null;
    }

    private void stopAutoLibrarySync() {
        boolean cancelled = false;
        try {
            if (autoLibSync != null) {
                autoLibSync.cancel();
                autoLibSync = null;
                cancelled = true;
            }
        } catch (Exception e) { Util.warn("MainActivity", e); }
        // 同步被中途取消（如用户马上点了游戏/历史页）不算「本次启动已尝试过」，回到主页后要能重新自动同步
        if (cancelled) autoSyncAttemptedAccount = "";
        recycleAutoSyncWeb();
    }

    private void recycleAutoSyncWeb() {
        try {
            if (autoSyncWeb != null) {
                autoSyncWeb.stopLoading();
                autoSyncWeb.destroy();
            }
        } catch (Exception e) { Util.warn("MainActivity", e); }
        autoSyncWeb = null;
    }

    /**
     * 首次登录 / 切换账号后，如果这个账号从没同步过 Epic 库（ownedAt == 0），
     * 后台自动读一次订单历史，识别出以前已经拥有的游戏，避免全显示「尚未领取」。
     * 每个账号在本次启动只自动尝试一次；失败只记日志，保留历史限免页的手动同步入口。
     */
    private void maybeStartAutoLibrarySync() {
        if (isFinishing() || isDestroyed()) return;
        if (childLaunched || loadingList) return;
        if (autoLibSync != null || autoSyncWeb != null) return;
        if (Prefs.getLogin(this) != 1) return;
        if (Prefs.getOwnedAt(this) > 0) return;
        if (ClaimActivity.isActive() || RunState.isForegroundClaimRunning() || ClaimService.isRunning() || Prefs.isAutoRunPending(this)) return;
        final String accountId = Prefs.getCurrentAccountId(this);
        if (accountId == null || accountId.length() == 0) return;
        if (accountId.equals(autoSyncAttemptedAccount)) return;
        autoSyncAttemptedAccount = accountId;
        Prefs.log(this, "首次登录该账号：正在后台同步 Epic 库，识别已拥有的游戏…");
        try {
            autoSyncWeb = new WebView(this);
            autoSyncWeb.setLayoutParams(new android.view.ViewGroup.LayoutParams(1080, 1920));
            final List<Game> focus = new ArrayList<>(gameList.games());
            autoLibSync = new LibrarySync(this, autoSyncWeb);
            autoLibSync.start(focus, (ok, count, matched, err) -> {
                autoLibSync = null;
                recycleAutoSyncWeb();
                if (isFinishing() || isDestroyed()) return;
                if (ok) {
                    String extra = "已自动同步 Epic 库：订单记录 " + count + " 条" + (matched > 0 ? "，识别已入库 " + matched + " 项" : "");
                    Prefs.log(this, extra);
                    refreshUi();
                    if (!gameList.games().isEmpty()) gameList.render(new ArrayList<>(gameList.games()));
                    if (matched > 0) toast("已识别 " + matched + " 项已入库");
                    else if (count > 0) toast("已识别 Epic 库存（" + count + " 条订单）");
                } else {
                    Prefs.log(this, "自动同步 Epic 库失败：" + err + "（可在历史限免页手动同步）");
                }
            });
        } catch (Throwable t) {
            autoLibSync = null;
            recycleAutoSyncWeb();
            Prefs.log(this, "自动同步 Epic 库失败：" + t.getClass().getSimpleName());
        }
    }

    /** 点游戏行：用应用内浏览器打开该游戏的商店页面（商品页失效/跳库时回退到商店搜索页）。 */
    void openGameInApp(Game g) {
        String title = g.title == null ? "" : g.title;
        String search = Web.searchUrl(title);
        String url = g.url;
        if ((url == null || url.length() == 0) && g.directUrl != null && g.directUrl.length() > 0) url = g.directUrl;
        if (url == null || !url.startsWith("http")) url = search;
        Prefs.log(this, "应用内浏览器打开：" + title);
        stopProbeAndRecycle();
        childLaunched = true;
        Intent i = new Intent(this, StoreWebActivity.class);
        i.putExtra(StoreWebActivity.EXTRA_URL, url);
        i.putExtra(StoreWebActivity.EXTRA_FALLBACK_URL, search);
        i.putExtra(StoreWebActivity.EXTRA_TITLE, title);
        startActivity(i);
    }

    void openLogin() {
        stopProbeAndRecycle();
        childLaunched = true;
        Intent i = new Intent(this, StoreWebActivity.class);
        // 已登录时这个入口就是「打开商店」：直接去商店免费页，不再打开 /id/login 登录表单
        boolean logged = Prefs.getLogin(this) == 1;
        i.putExtra(StoreWebActivity.EXTRA_URL, logged ? Web.STORE_FREE_URL : Web.LOGIN_URL);
        startActivity(i);
    }

    /** 清掉 App 内所有 Epic Cookie / 网页本地数据，然后执行 after（在主线程）。 */
    void clearCookiesThen(Runnable after) {
        stopProbeAndRecycle();
        autoSyncAttemptedAccount = "";
        CookieManager cm = CookieManager.getInstance();
        cm.removeAllCookies(success -> runOnUiThread(() -> {
            try { cm.flush(); } catch (Exception e) { Util.warn("MainActivity", e); }
            try { WebStorage.getInstance().deleteAllData(); } catch (Exception e) { Util.warn("MainActivity", e); }
            Web.presetCookies();
            after.run();
        }));
    }

    private void doLogout() {
        CookieStore.snapshotCurrentAccount(this);   // 先存一份当前账号的 Cookie 快照，下次切回可尝试自动登录
        clearCookiesThen(() -> {
            Scheduler.stopResume(this, null);
            Prefs.logout(this, true);
            Prefs.log(this, "已退出登录（账号记录与登录快照保留，可在「切换账号」里切回）");
            autoSyncAttemptedAccount = "";
            lastLoginSig = loginSignature();
            refreshUi();
            refreshGames(true, "退出登录后自动刷新本期免费内容");
            toast("已退出登录");
        });
    }

    private void confirmClearLogin() {
        new AlertDialog.Builder(this)
                .setTitle("退出登录")
                .setMessage("将退出当前账号并清除 App 内保存的 Epic 登录 Cookie。\n\n各账号的领取记录会保留；当前账号的登录快照也会保留，之后在「切换账号」里选回它可尝试自动登录（失效则回退登录页）。想换号登录请用「切换账号」。")
                .setNegativeButton("取消", null)
                .setPositiveButton("退出", (d, w) -> doLogout()).show();
    }

    /** 切换账号：对话框与流程已拆到 AccountDialogs，这里保留入口。 */
    private void showSwitchDialog() {
        AccountDialogs.showSwitchDialog(this);
    }

    // ---------------- 动作 ----------------

    void onBatteryClick() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean ignoring = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        if (ignoring) { toast("已忽略电池优化，后台自动领取可正常运行"); return; }
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); } catch (Exception ex) { Util.warn("MainActivity", ex); }
        }
    }

    private void onAutoStartClick() {
        int state = AutoStartHelper.check(this);
        if (state == AutoStartHelper.ALLOWED) {
            toast("自启动已允许，到点自动领取可正常运行");
            return;
        }
        Prefs.log(this, "打开系统自启动权限设置");
        boolean ok = AutoStartHelper.openSettings(this);
        if (!ok) toast("无法打开自启动设置，请到系统设置 → 应用管理 → Epic 喜加一 → 权限里手动打开自启动");
    }

    private void askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                try { requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF); } catch (Exception e) { Util.warn("MainActivity", e); }
            }
        }
    }

    private void onTestNotif() {
        Notifier.ensureChannels(this);
        boolean granted = Build.VERSION.SDK_INT < 33
                || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED;
        if (!granted) {
            askNotificationPermission();
            toast("还没给通知权限：在弹窗里点「允许」，再点一次测试");
            return;
        }
        Notifier.result(this, "Epic 喜加一 · 测试通知", "通知正常：领到游戏、有新免费游戏、需要你验证时都会在这里提醒你。", false);
        Prefs.log(this, "已发送测试通知");
        refreshUi();
        toast("已发送测试通知，请下拉通知栏查看");
    }

    private void onClaimClick() {
        if (ClaimService.isRunning()) {
            toast("后台自动领取正在运行，请等它结束或点通知查看进度");
            return;
        }
        if (RunState.isForegroundClaimRunning()) {
            toast("领取任务正在进行中，请等待完成");
            return;
        }
        askNotificationPermission();
        if (Prefs.getLogin(this) != 1) {
            toast("还没登录 Epic 账号，请先登录再领取");
            openLogin();
            return;
        }
        long at = Prefs.getGamesAt(this);
        if (at > 0 && System.currentTimeMillis() - at < LIST_CACHE_TTL_MS) {
            final List<Game> todoNow = Game.filterTodo(this, gameList.games());
            if (!todoNow.isEmpty()) { startClaim(todoNow); return; }
        }
        btnClaim.setEnabled(false);
        btnClaim.setText("正在获取免费游戏列表…");
        loadAllGames((list, err) -> {
            btnClaim.setEnabled(true);
            if (list == null) {
                resetClaimButton();
                toast("获取列表失败：" + (err == null ? "网络异常" : err));
                return;
            }
            gameList.render(list);
            final List<Game> t = Game.filterTodo(this, list);
            if (t.isEmpty()) toastNoTodo(list);
            else startClaim(t);
        });
    }

    private boolean allCurrentSkipped(List<Game> list) {
        boolean any = false;
        if (list == null) return false;
        boolean logged = Prefs.getLogin(this) == 1;
        for (Game g : list) {
            if (!g.isCurrent()) continue;
            any = true;
            if (!Prefs.isSkipped(this, g.id) && !(logged && g.hardRegionBlocked())) return false;
        }
        return any;
    }

    private void toastNoTodo(List<Game> list) {
        if (allCurrentSkipped(list)) toast("你已把本期免费内容都设为「不领取」，点条目上红色「不领取」可恢复为「领取」");
        else toast("本期免费内容都已入库/领取，或当前没有免费内容");
    }

    void resetClaimButton() {
        int todoCount = gameList.todoCount();
        btnClaim.setText(todoCount > 0 ? "一键领取已选内容（" + todoCount + " 个）" : "一键领取本期免费游戏");
    }

    /**
     * 同时拉「电脑游戏接口（后台线程）」和「手游 + 其他限免（隐藏 WebView 探测）」，两边都回来（或失败）后合并回调。
     * 任何一边失败都会沿用缓存里对应类别的数据；错过的回调按 loadSeq 丢弃。
     */
    private void loadAllGames(final LoadCb cb) {
        final int seq = ++loadSeq;
        loadingList = true;
        if (btnRefreshGames != null) {
            btnRefreshGames.setEnabled(false);
            btnRefreshGames.setText("刷新中…");
        }
        final Object lock = new Object();
        final java.util.concurrent.atomic.AtomicReference<List<Game>> pcRes = new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicReference<String> pcErr = new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicReference<List<Game>> exRes = new java.util.concurrent.atomic.AtomicReference<>();
        final boolean[] pcDone = {false}, exDone = {false}, delivered = {false};

        final Runnable tryDeliver = () -> {
            List<Game> result = null;
            String errMsg = null;
            synchronized (lock) {
                if (seq != loadSeq || delivered[0] || !pcDone[0] || !exDone[0]) return;
                delivered[0] = true;
                // 读缓存 → 合并 → 写回在同一把锁里完成，避免和后台刷新互相覆盖
                result = Prefs.mergeAndSaveGames(this, pcRes.get(), exRes.get());
                if (result.isEmpty() && pcErr.get() != null) errMsg = pcErr.get();
            }
            loadingList = false;
            if (btnRefreshGames != null) {
                btnRefreshGames.setEnabled(true);
                btnRefreshGames.setText("刷新");
            }
            final List<Game> fList = errMsg == null ? result : null;
            final String fErr = errMsg;
            runOnUiThread(() -> {
                if (seq == loadSeq) cb.onLoaded(fList, fErr);
                maybeStartAutoLibrarySync();
            });
        };

        new Thread(() -> {
            try { pcRes.set(EpicApi.fetchFreeGames(20000)); }
            catch (Exception e) { pcErr.set(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()); }
            synchronized (lock) { pcDone[0] = true; }
            runOnUiThread(tryDeliver);
        }, "epicfree-list").start();

        boolean reuseShell = probe != null && probe.canReuseShell();
        if (probe != null) { probe.cancel(); probe = null; }
        if (probeWeb == null) {
            try {
                probeWeb = new WebView(this);
                probeWeb.setLayoutParams(new android.view.ViewGroup.LayoutParams(1080, 1920));
                Web.setupHidden(probeWeb, this);
                reuseShell = false;
            } catch (Throwable t) {
                // WebView 初始化失败时降级为只用电脑游戏数据 + 缓存里的手游/限免，别让主页闪退
                Util.warn("MainActivity", t);
                probeWeb = null;
                synchronized (lock) { exDone[0] = true; }
                runOnUiThread(tryDeliver);
                return;
            }
        }
        probe = new ExtrasProbe(this, probeWeb, list -> {
            exRes.set(list);
            synchronized (lock) { exDone[0] = true; }
            runOnUiThread(tryDeliver);
        }, reuseShell);
        probe.start();
    }

    private void startClaim(List<Game> todo) {
        stopProbeAndRecycle();
        childLaunched = true;
        Intent i = new Intent(this, ClaimActivity.class);
        i.putExtra(ClaimActivity.EXTRA_GAMES, Game.listToJson(todo));
        startActivity(i);
    }

    // ---------------- 刷 UI ----------------

    void refreshUi() {
        settingUi = true;
        swAuto.setChecked(Prefs.isAuto(this));
        settingUi = false;
        statusView.render(this);
    }

    String loginSignature() {
        return Prefs.getLogin(this) + "|" + Prefs.getCurrentAccountId(this) + "|" + Prefs.getLoginName(this);
    }

    private void refreshGames(boolean force) { refreshGames(force, "手动刷新本期免费内容"); }

    void refreshGames(boolean force, String forceLog) {
        long at = Prefs.getGamesAt(this);
        List<Game> cached = Game.listFromJson(Prefs.getGamesJson(this));
        if (at > 0) gameList.render(cached);
        if (!force && at > 0 && System.currentTimeMillis() - at < LIST_CACHE_TTL_MS) {
            maybeStartAutoLibrarySync();
            return;
        }
        if (loadingList) {
            if (force) toast("正在刷新，请稍候…");
            return;
        }
        if (force) {
            if (forceLog != null && forceLog.length() > 0) Prefs.log(this, forceLog);
            gameList.setUpdatedText("正在刷新免费游戏…");
        } else if (at == 0) {
            gameList.setUpdatedText("正在刷新免费游戏…");
        }
        loadAllGames((list, err) -> {
            if (list != null) {
                gameList.render(list);
                // 主页正在展示列表时只记为已知，不再额外弹“有新免费游戏”通知；后台定时检查仍会正常提醒
                Notifier.markKnown(this, list);
            } else {
                gameList.setUpdatedText("列表获取失败：" + (err == null ? "网络异常" : err) + (at > 0 ? "（显示的是缓存）" : ""));
            }
        });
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

    int dp(int v) {
        return Util.dp(this, v);
    }

    @Override protected void onDestroy() {
        stopAutoLibrarySync();
        stopProbeAndRecycle();
        super.onDestroy();
    }

    void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}