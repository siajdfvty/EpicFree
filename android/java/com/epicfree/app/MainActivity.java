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

    private TextView tvLoginStatus, tvNextAlarm, tvBattery, tvAutoStart, tvLastRun, tvGamesUpdated, tvLog;
    private TextView tvPcHeader, tvMobileHeader, tvExtraHeader, tvDealHeader;
    private TextView btnClaim, btnLogin, btnSwitch, btnClear, btnClearLog, btnTestNotif, btnHistory, btnRefreshGames;
    private Switch swAuto;
    private LinearLayout listPc, listMobile, listExtra, listDeal;
    private ScrollView svMain, svLog;
    private WebView probeWeb;
    private ExtrasProbe probe;
    private WebView autoSyncWeb;
    private LibrarySync autoLibSync;
    private String autoSyncAttemptedAccount = "";   // 本次启动已为哪个账号尝试过首次库存同步，失败不循环重试
    private int loadSeq = 0;
    private boolean loadingList = false;
    private boolean settingUi = false;
    private static final long LIST_CACHE_TTL_MS = 10 * 60_000L;   // 免费列表缓存 10 分钟，避免每次回主页都重新跑隐藏探测
    private boolean childLaunched = false;   // 从本页打开商店/领取/历史页再返回时，不强制回到顶部
    private String lastLoginSig = null;      // 上一次回到主页时的登录账号标识，用于识别登录/切换账号成功
    private boolean timeUiRegistered = false;
    // 页面在前台时系统时间/时区变了，立刻刷新「下次自动检查」文案（重排闹钟由 EpicApp / TimeChangeReceiver 负责）
    private final BroadcastReceiver timeUiReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            refreshUi();
        }
    };
    private List<Game> games = new ArrayList<>();
    private int todoCount = 0;               // 当前列表里可领取的数量（就地切换时直接增减，避免每次重算全部条目）

    private interface LoadCb { void onLoaded(List<Game> list, String err); }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        Notifier.ensureChannels(this);

        tvLoginStatus = findViewById(R.id.tvLoginStatus);
        tvNextAlarm = findViewById(R.id.tvNextAlarm);
        tvBattery = findViewById(R.id.tvBattery);
        tvAutoStart = findViewById(R.id.tvAutoStart);
        tvLastRun = findViewById(R.id.tvLastRun);
        tvGamesUpdated = findViewById(R.id.tvGamesUpdated);
        tvLog = findViewById(R.id.tvLog);
        try { tvLog.setFocusable(false); tvLog.setFocusableInTouchMode(false); tvLog.clearFocus(); } catch (Exception ignored) {}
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
        listPc = findViewById(R.id.listPc);
        listMobile = findViewById(R.id.listMobile);
        listExtra = findViewById(R.id.listExtra);
        listDeal = findViewById(R.id.listDeal);
        tvPcHeader = findViewById(R.id.tvPcHeader);
        tvMobileHeader = findViewById(R.id.tvMobileHeader);
        tvExtraHeader = findViewById(R.id.tvExtraHeader);
        tvDealHeader = findViewById(R.id.tvDealHeader);
        svMain = findViewById(R.id.svMain);
        svLog = findViewById(R.id.svLog);
        // 主页探测 WebView 改成需要刷新时才创建，避免打开主页就初始化一个完整 WebView
        scrollToTop();

        // 点「上次运行」查看领了哪些、跳过了哪些及原因
        tvLastRun.setOnClickListener(v -> {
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
        tvBattery.setOnClickListener(v -> onBatteryClick());
        tvAutoStart.setOnClickListener(v -> onAutoStartClick());
        btnTestNotif.setOnClickListener(v -> onTestNotif());
        btnHistory.setOnClickListener(v -> { stopProbeAndRecycle(); childLaunched = true; startActivity(new Intent(this, HistoryActivity.class)); });
        askNotificationPermission();
        lastLoginSig = loginSignature();
        // 已登录时顺手刷新一次当前账号快照，确保 /id 账号中心会话也保存下来（旧版快照没有这一段）
        if (Prefs.getLogin(this) == 1) {
            try { CookieStore.snapshotCurrentAccount(this); } catch (Exception ignored) {}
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
            } catch (Exception ignored) {}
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
            try { unregisterReceiver(timeUiReceiver); } catch (Exception ignored) {}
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
    private void stopProbeAndRecycle() {
        stopAutoLibrarySync();
        try { if (probe != null) { probe.cancelAndDeliver(); probe = null; } } catch (Exception ignored) {}
        try { if (probeWeb != null) { probeWeb.stopLoading(); probeWeb.destroy(); } } catch (Exception ignored) {}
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
        } catch (Exception ignored) {}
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
        } catch (Exception ignored) {}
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
        if (ClaimActivity.isActive() || ClaimService.isRunning() || Prefs.isAutoRunPending(this)) return;
        final String accountId = Prefs.getCurrentAccountId(this);
        if (accountId == null || accountId.length() == 0) return;
        if (accountId.equals(autoSyncAttemptedAccount)) return;
        autoSyncAttemptedAccount = accountId;
        Prefs.log(this, "首次登录该账号：正在后台同步 Epic 库，识别已拥有的游戏…");
        try {
            autoSyncWeb = new WebView(this);
            autoSyncWeb.setLayoutParams(new android.view.ViewGroup.LayoutParams(1080, 1920));
            final List<Game> focus = new ArrayList<>(games);
            autoLibSync = new LibrarySync(this, autoSyncWeb);
            autoLibSync.start(focus, (ok, count, matched, err) -> {
                autoLibSync = null;
                recycleAutoSyncWeb();
                if (isFinishing() || isDestroyed()) return;
                if (ok) {
                    String extra = "已自动同步 Epic 库：订单记录 " + count + " 条" + (matched > 0 ? "，识别已入库 " + matched + " 项" : "");
                    Prefs.log(this, extra);
                    refreshUi();
                    if (!games.isEmpty()) renderGames(new ArrayList<>(games));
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
    private void openGameInApp(Game g) {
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

    private void openLogin() {
        stopProbeAndRecycle();
        childLaunched = true;
        Intent i = new Intent(this, StoreWebActivity.class);
        // 已登录时这个入口就是「打开商店」：直接去商店免费页，不再打开 /id/login 登录表单
        boolean logged = Prefs.getLogin(this) == 1;
        i.putExtra(StoreWebActivity.EXTRA_URL, logged ? Web.STORE_FREE_URL : Web.LOGIN_URL);
        startActivity(i);
    }

    /** 清掉 App 内所有 Epic Cookie / 网页本地数据，然后执行 after（在主线程）。 */
    private void clearCookiesThen(Runnable after) {
        stopProbeAndRecycle();
        autoSyncAttemptedAccount = "";
        CookieManager cm = CookieManager.getInstance();
        cm.removeAllCookies(success -> runOnUiThread(() -> {
            try { cm.flush(); } catch (Exception ignored) {}
            try { WebStorage.getInstance().deleteAllData(); } catch (Exception ignored) {}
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

    /** 切换账号：选一个已保存账号 / 登录新账号 / 清除全部登录 Cookie；账号右侧 ✕ 清除单个账号。 */
    private void showSwitchDialog() {
        final JSONArray accs = Prefs.getAccounts(this);
        final String cur = Prefs.getCurrentAccountId(this);
        final int login = Prefs.getLogin(this);

        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(4), dp(12), dp(8));
        final AlertDialog[] dlgRef = new AlertDialog[1];

        for (int i = 0; i < accs.length(); i++) {
            JSONObject o = accs.optJSONObject(i);
            if (o == null) continue;
            final String id = o.optString("id", "");
            if (id.length() == 0) continue;
            final String name = o.optString("name", "账号");
            String tag = "";
            if (id.equals(cur)) tag = login == 1 ? "（当前登录）" : "（上次使用）";

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            TextView tvName = new TextView(this);
            tvName.setText(name + tag);
            tvName.setTextSize(16);
            tvName.setTextColor(getColor(R.color.text));
            tvName.setSingleLine(true);
            tvName.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tvName.setPadding(0, dp(12), dp(6), dp(12));
            setSelectableBackground(tvName);
            tvName.setOnClickListener(v -> {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                confirmSwitchAccount(id);
            });
            row.addView(tvName, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvDel = new TextView(this);
            tvDel.setText("✕");
            tvDel.setTextSize(18);
            tvDel.setTextColor(getColor(R.color.red));
            tvDel.setGravity(Gravity.CENTER);
            tvDel.setContentDescription("清除账号「" + name + "」");
            setSelectableBorderlessBackground(tvDel);
            tvDel.setOnClickListener(v -> confirmDeleteAccount(id, name, dlgRef[0]));
            row.addView(tvDel, new LinearLayout.LayoutParams(dp(40), dp(40)));
            box.addView(row);
        }

        TextView other = dialogActionRow("＋ 登录其他账号（新账号）");
        other.setOnClickListener(v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            startLoginNewAccount();
        });
        box.addView(other);

        TextView clearAll = dialogActionRow("清除全部登录 Cookie");
        clearAll.setOnClickListener(v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            confirmClearAllCookies();
        });
        box.addView(clearAll);

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("切换 Epic 账号")
                .setView(sv)
                .create();
        dlgRef[0] = dlg;
        dlg.show();
    }

    private void setSelectableBackground(TextView v) {
        try {
            android.util.TypedValue tv = new android.util.TypedValue();
            if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) {
                v.setBackgroundResource(tv.resourceId);
            }
        } catch (Exception ignored) {}
    }

    private void setSelectableBorderlessBackground(TextView v) {
        try {
            android.util.TypedValue tv = new android.util.TypedValue();
            if (getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)) {
                v.setBackgroundResource(tv.resourceId);
            }
        } catch (Exception ignored) {}
    }

    private TextView dialogActionRow(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(16);
        tv.setTextColor(getColor(R.color.text));
        tv.setPadding(0, dp(14), 0, dp(14));
        setSelectableBackground(tv);
        return tv;
    }

    private void confirmSwitchAccount(final String id) {
        final String name = Prefs.getAccountName(this, id);
        final String cur = Prefs.getCurrentAccountId(this);
        final int login = Prefs.getLogin(this);
        if (id.equals(cur) && login == 1) { toast("当前已经是「" + name + "」"); return; }
        new AlertDialog.Builder(this)
                .setTitle("切换到「" + name + "」")
                .setMessage("会先保存当前账号的登录快照，清掉当前 Cookie 后尝试用「" + name + "」上次保存的登录状态自动登录；\n如果显示「自动登录未生效（会话已过期）」，请在打开的 Epic 登录页手动登录「" + name + "」。\n\n领取记录按账号分开保存，切换后互不影响。")
                .setNegativeButton("取消", null)
                .setPositiveButton("继续", (d2, w2) -> {
                    CookieStore.snapshotCurrentAccount(this);
                    clearCookiesThen(() -> {
                        Scheduler.stopResume(this, "已切换账号，已取消中断续跑");
                        Prefs.logout(this, true);
                        Prefs.setPendingAccount(this, id);
                        String snap = Prefs.getCookieSnapshot(this, id);
                        if (snap != null && snap.length() > 0 && !CookieStore.hasIdSession(snap)) {
                            // 旧版快照只存了商店会话，没有 /id 账号中心会话：切过去仍会被要求登录，清掉让用户重新登录一次
                            Prefs.setCookieSnapshot(this, id, "");
                            Prefs.log(this, "切换账号：「" + name + "」的旧登录快照缺少账号中心会话，请重新登录一次");
                            refreshUi();
                            toast("「" + name + "」的登录已过期，请重新登录一次");
                            openLogin();
                        } else if (snap != null && snap.length() > 0) {
                            CookieStore.restore(this, snap, restored -> {
                                Prefs.log(this, "切换账号：准备登录「" + name + "」" + (restored ? "（已恢复登录快照，正在验证自动登录）" : "（快照恢复失败，打开登录页）"));
                                refreshUi();
                                if (restored) {
                                    stopProbeAndRecycle();
                                    toast("正在尝试自动登录「" + name + "」…");
                                    Intent i = new Intent(this, StoreWebActivity.class);
                                    // 直接打开商店免费页验证登录态（实测比走 /auth/login 的 SSO 跳转可靠：
                                    // 后者容易被 Epic 登录页的人机验证/改密流程挡回登录表单，Cookie 明明有效也要求重新登录）
                                    i.putExtra(StoreWebActivity.EXTRA_URL, Web.STORE_FREE_URL);
                                    i.putExtra(StoreWebActivity.EXTRA_AUTO_LOGIN, true);
                                    startActivity(i);
                                } else {
                                    openLogin();
                                }
                            });
                        } else {
                            Prefs.log(this, "切换账号：准备登录「" + name + "」（没有可用登录快照，打开登录页）");
                            refreshUi();
                            openLogin();
                        }
                    });
                }).show();
    }

    private void startLoginNewAccount() {
        CookieStore.snapshotCurrentAccount(this);
        clearCookiesThen(() -> {
            Scheduler.stopResume(this, "已切换账号，已取消中断续跑");
            Prefs.logout(this, true);
            Prefs.setPendingAccount(this, "");
            Prefs.log(this, "切换账号：准备登录新账号");
            refreshUi();
            openLogin();
        });
    }

    private void confirmDeleteAccount(final String id, final String name, final AlertDialog parent) {
        final boolean isCurrent = id.equals(Prefs.getCurrentAccountId(this));
        String msg = isCurrent
                ? "「" + name + "」是当前账号。\n\n清除后会删除该账号在本机的登录快照和领取记录，并退出登录、清空当前 Cookie。\n\nEpic 云端账号和已入库游戏不受影响。"
                : "将删除「" + name + "」在本机的登录快照和领取记录。\n\n不会影响 Epic 云端账号和已入库游戏。";
        new AlertDialog.Builder(this)
                .setTitle("清除账号「" + name + "」")
                .setMessage(msg)
                .setNegativeButton("取消", null)
                .setPositiveButton("清除", (d, w) -> {
                    if (parent != null && parent.isShowing()) parent.dismiss();
                    deleteSingleAccount(id, name, isCurrent);
                }).show();
    }

    private void deleteSingleAccount(final String id, final String name, final boolean isCurrent) {
        if (isCurrent) {
            stopProbeAndRecycle();
            clearCookiesThen(() -> {
                Scheduler.stopResume(this, "已清除当前账号，已取消中断续跑");
                Prefs.deleteAccount(this, id);
                autoSyncAttemptedAccount = "";
                lastLoginSig = loginSignature();
                Prefs.log(this, "已清除账号「" + name + "」（含登录快照和本机领取记录）");
                refreshUi();
                refreshGames(true, "清除账号后自动刷新本期免费内容");
                toast("已清除账号「" + name + "」");
                if (!isFinishing() && !isDestroyed()) showSwitchDialog();
            });
        } else {
            Prefs.deleteAccount(this, id);
            Prefs.log(this, "已清除账号「" + name + "」（含登录快照和本机领取记录）");
            refreshUi();
            toast("已清除账号「" + name + "」");
            showSwitchDialog();
        }
    }

    private void confirmClearAllCookies() {
        new AlertDialog.Builder(this)
                .setTitle("清除全部登录 Cookie")
                .setMessage("将退出当前账号，清除 App 内所有 Epic 登录 Cookie 和登录快照，并清空已保存的账号列表及这些账号的本机记录。\n\n自动领取开关等设置会保留；之后「切换账号」里不再显示旧账号，需要重新登录 Epic。")
                .setNegativeButton("取消", null)
                .setPositiveButton("全部清除", (d, w) -> clearAllLoginCookies()).show();
    }

    private void clearAllLoginCookies() {
        clearCookiesThen(() -> {
            Scheduler.stopResume(this, "已清除全部登录 Cookie，已取消中断续跑");
            Prefs.clearAllAccounts(this);
            autoSyncAttemptedAccount = "";
            Prefs.log(this, "已清除全部登录 Cookie（退出当前账号，删除全部登录快照、已保存账号及其本机记录）");
            lastLoginSig = loginSignature();
            refreshUi();
            refreshGames(true, "清除全部登录 Cookie 后自动刷新本期免费内容");
            toast("已清除全部登录 Cookie");
        });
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
                try { requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF); } catch (Exception ignored) {}
            }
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
        if (Prefs.getLogin(this) != 1) {
            toast("还没登录 Epic 账号，请先登录再领取");
            openLogin();
            return;
        }
        long at = Prefs.getGamesAt(this);
        if (at > 0 && System.currentTimeMillis() - at < LIST_CACHE_TTL_MS) {
            final List<Game> todoNow = Game.filterTodo(this, games);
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
            Prefs.setGamesJson(this, Game.listToJson(list));
            renderGames(list);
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

    private void resetClaimButton() {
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
        final List<Game>[] pcRes = new List[]{null};
        final String[] pcErr = new String[]{null};
        final List<Game>[] exRes = new List[]{null};
        final boolean[] pcDone = {false}, exDone = {false}, delivered = {false};

        final Runnable tryDeliver = () -> {
            List<Game> merged; String err = null;
            synchronized (lock) {
                if (seq != loadSeq || delivered[0] || !pcDone[0] || !exDone[0]) return;
                delivered[0] = true;
                merged = Game.merge(pcRes[0], exRes[0], Game.listFromJson(Prefs.getGamesJson(this)));
                if (merged.isEmpty() && pcErr[0] != null) err = pcErr[0];
            }
            loadingList = false;
            if (btnRefreshGames != null) {
                btnRefreshGames.setEnabled(true);
                btnRefreshGames.setText("刷新");
            }
            final List<Game> fList = err == null ? merged : null;
            final String fErr = err;
            runOnUiThread(() -> {
                if (seq == loadSeq) cb.onLoaded(fList, fErr);
                maybeStartAutoLibrarySync();
            });
        };

        new Thread(() -> {
            try { pcRes[0] = EpicApi.fetchFreeGames(20000); }
            catch (Exception e) { pcErr[0] = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }
            synchronized (lock) { pcDone[0] = true; }
            runOnUiThread(tryDeliver);
        }, "epicfree-list").start();

        boolean reuseShell = probe != null && probe.canReuseShell();
        if (probe != null) probe.cancel();
        if (probeWeb == null) {
            probeWeb = new WebView(this);
            probeWeb.setLayoutParams(new android.view.ViewGroup.LayoutParams(1080, 1920));
            Web.setupHidden(probeWeb, this);
            reuseShell = false;
        }
        probe = new ExtrasProbe(this, probeWeb, list -> {
            synchronized (lock) { exRes[0] = list; exDone[0] = true; }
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

    private void refreshUi() {
        settingUi = true;
        swAuto.setChecked(Prefs.isAuto(this));
        settingUi = false;

        int login = Prefs.getLogin(this);
        if (login == 1) {
            String name = Prefs.getCurrentAccountName(this);
            if (name.length() == 0) name = Prefs.getLoginName(this);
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

        int autoStart = AutoStartHelper.check(this);
        if (autoStart == AutoStartHelper.ALLOWED) {
            tvAutoStart.setText("自启动：已允许 ✓ 到点自动领取更稳");
            tvAutoStart.setTextColor(getColor(R.color.green));
        } else if (autoStart == AutoStartHelper.DENIED) {
            tvAutoStart.setText("自启动：未允许（可能影响自动领取）· 点此设置");
            tvAutoStart.setTextColor(getColor(R.color.orange));
        } else {
            tvAutoStart.setText("自启动：请确认已允许（可能影响自动领取）· 点此设置");
            tvAutoStart.setTextColor(getColor(R.color.orange));
        }

        long la = Prefs.getLastRunAt(this);
        if (la > 0) {
            tvLastRun.setText("上次运行：" + fmtTime(la, "MM-dd HH:mm") + " · " + Prefs.getLastRunSummary(this) + " · 查看详情 →");
            tvLastRun.setTextColor(getColor(R.color.accent));
        } else {
            tvLastRun.setText("上次运行：还没有运行记录");
            tvLastRun.setTextColor(getColor(R.color.sub));
        }

        String log = Prefs.getLog(this);
        tvLog.setText(log.length() == 0 ? "（暂无日志）" : log);
        svLog.post(() -> svLog.fullScroll(View.FOCUS_DOWN));
    }

    private String loginSignature() {
        return Prefs.getLogin(this) + "|" + Prefs.getCurrentAccountId(this) + "|" + Prefs.getLoginName(this);
    }

    private void refreshGames(boolean force) { refreshGames(force, "手动刷新本期免费内容"); }

    private void refreshGames(boolean force, String forceLog) {
        long at = Prefs.getGamesAt(this);
        List<Game> cached = Game.listFromJson(Prefs.getGamesJson(this));
        if (at > 0) renderGames(cached);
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
            tvGamesUpdated.setText("正在刷新免费游戏…");
        } else if (at == 0) {
            tvGamesUpdated.setText("正在刷新免费游戏…");
        }
        loadAllGames((list, err) -> {
            if (list != null) {
                Prefs.setGamesJson(this, Game.listToJson(list));
                renderGames(list);
                // 主页正在展示列表时只记为已知，不再额外弹“有新免费游戏”通知；后台定时检查仍会正常提醒
                Notifier.markKnown(this, list);
            } else {
                tvGamesUpdated.setText("列表获取失败：" + (err == null ? "网络异常" : err) + (at > 0 ? "（显示的是缓存）" : ""));
            }
        });
    }

    private void renderGames(List<Game> list) {
        games = list == null ? new ArrayList<>() : list;
        listPc.removeAllViews();
        listMobile.removeAllViews();
        listExtra.removeAllViews();
        listDeal.removeAllViews();
        todoCount = 0;
        LayoutInflater inf = LayoutInflater.from(this);
        long now = System.currentTimeMillis();
        final boolean logged = Prefs.getLogin(this) == 1;
        // 一次渲染只读取一次 SharedPreferences 快照，避免每行重复解析 claimed / results / ownedTitles
        final Set<String> skippedIds = Prefs.getSkippedIds(this);
        final JSONObject claimedMap = logged ? Prefs.getClaimed(this) : new JSONObject();
        final JSONObject resultsMap = logged ? Prefs.getGameResults(this) : new JSONObject();
        final Set<String> ownedSet = logged ? Prefs.ownedNormSet(this) : new HashSet<>();
        final Set<String> pcConflictKeys = logged ? History.pcConflictKeys(games) : new HashSet<>();
        int nPc = 0, nMobile = 0, nExtra = 0, nDeal = 0;
        for (Game g : games) {
            boolean cur = g.isCurrent();
            boolean soon = g.upcoming && g.startMs > now && g.startMs - now <= 8L * 24 * 3600 * 1000;
            if (!cur && !soon) continue;
            boolean isExtra = "extra".equals(g.kind);
            boolean isMobile = "mobile".equals(g.kind);
            boolean isDeal = "deal".equals(g.kind);
            LinearLayout target;
            if (isDeal) { target = listDeal; nDeal++; }
            else if (isExtra) { target = listExtra; nExtra++; }
            else if (isMobile) { target = listMobile; nMobile++; }
            else { target = listPc; nPc++; }

            View row = inf.inflate(R.layout.item_game, target, false);
            // 点整行用应用内浏览器打开该游戏的商店页面（右侧按钮/外部浏览器按钮各自处理点击，不会冲突）
            row.setClickable(true);
            row.setOnClickListener(v -> openGameInApp(g));
            // 「外部浏览器」文字按钮：用系统外部浏览器打开该游戏的商店页面
            row.findViewById(R.id.btnGameExternal).setOnClickListener(v -> {
                Prefs.log(this, "外部浏览器打开：" + g.title);
                Web.openExternalBrowser(this, g);
            });
            ImageLoader.load(this, (ImageView) row.findViewById(R.id.ivGameIcon), g.image);
            ((TextView) row.findViewById(R.id.tvGameTitle)).setText(g.title);
            String sub;
            if (g.upcoming) {
                sub = "即将开始 · " + fmtTime(g.startMs, "MM-dd HH:mm") + " 起免费";
            } else if (isExtra) {
                sub = "限时喜加一 · 限时免费" + (g.regionBlocked ? " · 国区账号可能不可领" : "");
            } else if (isDeal) {
                sub = "发行商限免 · -100%" + (g.endMs > now ? " · 截止 " + fmtTime(g.endMs, "MM-dd HH:mm") : "")
                        + (g.originalPrice > 0 ? " · 原价 " + fmtPrice(g) : "")
                        + (g.regionBlocked ? " · 国区账号可能不可领" : "");
            } else {
                String lead = isMobile ? "安卓手游 · " : "";
                sub = lead + "截止 " + fmtTime(g.endMs, "MM-dd HH:mm") + (g.originalPrice > 0 ? " · 原价 " + fmtPrice(g) : "")
                        + (g.regionBlocked ? " · 国区账号可能不可领" : "");
            }
            ((TextView) row.findViewById(R.id.tvGameSub)).setText(sub);

            final boolean skipped = skippedIds.contains(g.id);
            JSONObject claimedRow = logged ? claimedMap.optJSONObject(g.id) : null;
            String st = claimedRow == null ? "" : claimedRow.optString("st", "");   // 未登录不显示上一个账号的「已领取」
            final boolean owned = cur && logged && (st.length() > 0
                    || History.matchesRemoteForGame(g, ownedSet, pcConflictKeys));
            // 地区不可领只在登录后识别并显示（未登录不预判）；PC 周免仅提示「可能不可领」，按商店页实际状态识别
            final boolean blocked = cur && logged && g.hardRegionBlocked();

            // 未领取原因（登录后按最近一次结果 / 手动不领取 / 地区限制 / 尚未领取显示）
            String reason = "";
            int reasonColor = R.color.orange;
            if (cur && !g.upcoming && !owned) {
                if (skipped) {
                    String auto = autoSkipReason(logged ? resultsMap.optJSONObject(g.id) : null);
                    reason = auto.length() > 0 ? "已设为不领取（" + auto + "）" : "已手动设为不领取";
                } else if (blocked) {
                    reason = "当前账号所在地区不可领，已自动跳过";
                } else if (logged) {
                    JSONObject gr = resultsMap.optJSONObject(g.id);
                    if (gr != null) {
                        String rst = gr.optString("st", "");
                        String rtx = gr.optString("text", "");
                        if (("skipped".equals(rst) || "failed".equals(rst)) && rtx.length() > 0) {
                            reason = rtx;
                            if ("failed".equals(rst)) reasonColor = R.color.red;
                        }
                    }
                    if (reason.length() == 0) reason = "尚未领取";
                } else {
                    reason = "尚未领取（登录后自动识别并领取）";
                }
            }
            TextView tvReason = row.findViewById(R.id.tvGameReason);
            if (reason.length() > 0) {
                tvReason.setVisibility(View.VISIBLE);
                tvReason.setText("未领取原因：" + reason);
                tvReason.setTextColor(getColor(reasonColor));
            } else {
                tvReason.setVisibility(View.GONE);
            }

            // 合并后的单个按钮：已入库=绿色，领取=蓝色，不领取=红色（即将开始/已结束/地区不可领=灰色）
            TextView chip = row.findViewById(R.id.tvGameChip);
            String label;
            int bg, fg;
            if (g.upcoming) { label = "即将开始"; bg = R.color.chip_off_bg; fg = R.color.chip_off_fg; }
            else if (!cur) { label = "已结束"; bg = R.color.chip_off_bg; fg = R.color.chip_off_fg; }
            else if (owned) { label = "已入库"; bg = R.color.green; fg = R.color.btn_primary_fg; }
            else if (blocked) { label = "地区不可领"; bg = R.color.chip_off_bg; fg = R.color.chip_off_fg; }
            else if (skipped) { label = "不领取"; bg = R.color.red; fg = R.color.btn_primary_fg; }
            else { label = "领取"; bg = R.color.accent; fg = R.color.btn_primary_fg; }
            chip.setText(label);
            chip.setTextColor(getColor(fg));
            if (chip.getBackground() instanceof GradientDrawable) {
                ((GradientDrawable) chip.getBackground().mutate()).setColor(getColor(bg));
            }
            if (cur && !g.upcoming && !owned && !blocked) {
                if (!skipped) todoCount++;
                chip.setOnClickListener(v -> {
                    boolean ns = !Prefs.isSkipped(this, g.id);
                    Prefs.setSkipped(this, g.id, ns);
                    todoCount = ns ? Math.max(0, todoCount - 1) : todoCount + 1;
                    // 只就地更新这一行的按钮和未领取原因，不重建整个列表，避免点击后延迟和列表跳动
                    applyToggleState(g, ns, chip, tvReason, logged);
                    resetClaimButton();
                    new Thread(() -> Prefs.log(this, (ns ? "选择不领取：" : "恢复领取：") + g.title)).start();
                });
            } else if (owned) {
                chip.setOnClickListener(v -> toast("「" + g.title + "」已在 Epic 库中"));
            } else if (blocked) {
                chip.setOnClickListener(v -> toast("「" + g.title + "」在当前账号所在地区不可领，已自动跳过"));
            } else {
                chip.setOnClickListener(null);
            }

            target.addView(row);
        }
        addEmptyHint(listPc, nPc);
        addEmptyHint(listMobile, nMobile);
        addEmptyHint(listExtra, nExtra);
        addEmptyHint(listDeal, nDeal);
        tvPcHeader.setText("电脑游戏（PC） · " + nPc + " 个");
        tvMobileHeader.setText("安卓手游 · " + nMobile + " 个");
        tvExtraHeader.setText("限时喜加一（其他限免礼包 / DLC） · " + nExtra + " 个");
        tvDealHeader.setText("发行商限免（-100%） · " + nDeal + " 个");
        resetClaimButton();
        long at = Prefs.getGamesAt(this);
        tvGamesUpdated.setText(at > 0 ? "更新于 " + fmtTime(at, "MM-dd HH:mm") + " · 每天 00:07 / 12:07 自动检查" : "");
    }

    /** 点击「领取 / 不领取」后就地刷新当前行的按钮颜色、原因文字和一键领取数量。 */
    private void applyToggleState(Game g, boolean skipped, TextView chip, TextView tvReason, boolean logged) {
        chip.setText(skipped ? "不领取" : "领取");
        chip.setTextColor(getColor(R.color.btn_primary_fg));
        if (chip.getBackground() instanceof GradientDrawable) {
            ((GradientDrawable) chip.getBackground().mutate()).setColor(getColor(skipped ? R.color.red : R.color.accent));
        }
        String reason;
        int reasonColor = R.color.orange;
        if (skipped) {
            String auto = autoSkipReason(logged ? Prefs.getGameResult(this, g.id) : null);
            reason = auto.length() > 0 ? "已设为不领取（" + auto + "）" : "已手动设为不领取";
        } else if (logged) {
            reason = "";
            JSONObject gr = Prefs.getGameResult(this, g.id);
            if (gr != null) {
                String rst = gr.optString("st", "");
                String rtx = gr.optString("text", "");
                if (("skipped".equals(rst) || "failed".equals(rst)) && rtx.length() > 0) {
                    reason = rtx;
                    if ("failed".equals(rst)) reasonColor = R.color.red;
                }
            }
            if (reason.length() == 0) reason = "尚未领取";
        } else {
            reason = "尚未领取（登录后自动识别并领取）";
        }
        tvReason.setVisibility(View.VISIBLE);
        tvReason.setText("未领取原因：" + reason);
        tvReason.setTextColor(getColor(reasonColor));
    }

    /** 自动跳过（需要基础游戏 / 地区平台不可用）并已设为「不领取」的简短原因；没有这类结果返回空串。 */
    private static String autoSkipReason(JSONObject gr) {
        if (gr == null || !"skipped".equals(gr.optString("st", ""))) return "";
        String t = gr.optString("text", "");
        if (t.endsWith("，已跳过")) t = t.substring(0, t.length() - 4);
        return t;
    }

    private void addEmptyHint(LinearLayout parent, int count) {
        if (count > 0) return;
        TextView tv = new TextView(this);
        tv.setText("本期暂无");
        tv.setTextColor(getColor(R.color.sub));
        tv.setTextSize(12);
        tv.setPadding(0, dp(4), 0, dp(10));
        parent.addView(tv);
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

    @Override protected void onDestroy() {
        stopAutoLibrarySync();
        stopProbeAndRecycle();
        super.onDestroy();
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}