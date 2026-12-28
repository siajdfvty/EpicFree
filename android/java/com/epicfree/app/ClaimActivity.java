package com.epicfree.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 可见的「自动领取」页面：展示进度列表 + 完整日志 + 常驻可见的浏览器界面。
 * 自动操作中可随时点「手动接管」暂停自动步骤直接操作网页；某一项出错/卡住会自动停在该项等用户处理。
 */
public class ClaimActivity extends Activity implements ClaimEngine.Listener {
    public static final String EXTRA_GAMES = "games";
    public static final String EXTRA_OBSERVE = "observe";

    // 只在页面处于前台（onResume ~ onPause）时为 true：按 Home 退到后台的领取页不能挡住中断续跑看门狗
    private static volatile boolean ACTIVE = false;
    public static boolean isActive() { return ACTIVE; }

    private TextView tvProgress, tvLog, tvBanner, tvTitle;
    private LinearLayout listGames;
    private ScrollView svGames, svLog;
    private TextView tvWebLabel;
    private WebView web;
    private WebView syncWeb;
    private WebView pendingDestroySyncWeb;
    private final Handler H = new Handler(Looper.getMainLooper());
    private LibrarySync libSync;
    private TextView btnTakeover, btnStop, btnManual, btnRefreshPage;
    private ClaimEngine engine;
    private List<Game> games = new ArrayList<>();
    private final Map<String, TextView> chips = new HashMap<>();
    private String lastScrolledId = "";
    private final ArrayList<String> recent = new ArrayList<>();
    private boolean finished = false;
    private boolean starting = false;
    private boolean holding = false;
    private boolean observeMode = false;
    private String observeQueueKey = "";

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_claim);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Notifier.ensureChannels(this);

        tvTitle = findViewById(R.id.tvClaimTitle);
        tvProgress = findViewById(R.id.tvClaimProgress);
        tvLog = findViewById(R.id.tvClaimLog);
        tvBanner = findViewById(R.id.tvClaimBanner);
        listGames = findViewById(R.id.listClaimGames);
        svGames = findViewById(R.id.svClaimGames);
        svLog = findViewById(R.id.svClaimLog);
        tvWebLabel = findViewById(R.id.tvClaimWebLabel);
        web = findViewById(R.id.claimWeb);
        btnTakeover = findViewById(R.id.btnTakeover);
        btnStop = findViewById(R.id.btnStopClaim);
        btnManual = findViewById(R.id.btnManualClaim);
        btnRefreshPage = findViewById(R.id.btnRefreshPage);
        web.setVisibility(View.VISIBLE);

        btnTakeover.setOnClickListener(v -> onTakeoverClick());
        btnStop.setOnClickListener(v -> onStopClick());
        btnManual.setOnClickListener(v -> onManualClick());
        btnRefreshPage.setOnClickListener(v -> onRefreshClick());

        observeMode = getIntent() != null && getIntent().getBooleanExtra(EXTRA_OBSERVE, false);
        if (observeMode) {
            setupObserveMode();
            H.post(observeTick);
            return;
        }
        games = Game.listFromJson(getIntent().getStringExtra(EXTRA_GAMES));
        if (games.isEmpty()) startFromApi(); else startEngine();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (!observeMode && intent != null && intent.getBooleanExtra(EXTRA_OBSERVE, false)) {
            observeMode = true;
            setupObserveMode();
            H.post(observeTick);
        } else if (observeMode) {
            renderObserveState();
        }
    }

    /** 点击运行中进度通知进入的观察模式：只看后台 ClaimService 的实时进度，不启动第二个领取引擎。 */
    private void setupObserveMode() {
        if (engine != null) { try { engine.stop(); } catch (Exception ignored) {} engine = null; }
        tvTitle.setText("自动领取（后台运行中）");
        tvProgress.setText("正在读取后台任务…");
        tvBanner.setVisibility(View.VISIBLE);
        tvBanner.setText("后台自动领取运行中；这里只查看实时进度，不会打断后台任务。返回后后台继续领取。");
        tvWebLabel.setVisibility(View.GONE);
        web.setVisibility(View.GONE);
        btnTakeover.setVisibility(View.GONE);
        btnRefreshPage.setVisibility(View.GONE);
        btnManual.setText("返回");
        btnManual.setOnClickListener(v -> finish());
        btnStop.setText("停止后台领取");
        try {
            LinearLayout.LayoutParams glp = (LinearLayout.LayoutParams) svGames.getLayoutParams();
            glp.height = 0;
            glp.weight = 2f;
            svGames.setLayoutParams(glp);
            LinearLayout.LayoutParams llp = (LinearLayout.LayoutParams) svLog.getLayoutParams();
            llp.height = 0;
            llp.weight = 1f;
            svLog.setLayoutParams(llp);
        } catch (Exception ignored) {}
        renderObserveState();
    }

    private final Runnable observeTick = new Runnable() {
        @Override public void run() {
            if (!observeMode || isFinishing()) return;
            renderObserveState();
            H.postDelayed(this, 400);
        }
    };

    private void renderObserveState() {
        boolean running = ClaimService.isRunning();
        String last = ClaimService.liveProgress();
        if (running) {
            tvTitle.setText("自动领取（后台运行中）");
            tvProgress.setText(last.length() > 0 ? last : "后台自动领取运行中…");
            btnStop.setText("停止后台领取");
            tvBanner.setVisibility(View.VISIBLE);
            tvBanner.setText("后台自动领取运行中；这里只查看实时进度，不会打断后台任务。返回后后台继续领取。");
        } else {
            tvTitle.setText("自动领取（已结束）");
            tvProgress.setText(last.length() > 0 ? "已结束 · 最近进度：" + last : "当前没有运行中的自动领取");
            btnStop.setText("关闭");
            tvBanner.setVisibility(View.VISIBLE);
            tvBanner.setText("后台自动领取已结束。点「关闭」回到主页。");
        }
        List<Game> q = ClaimService.liveGames();
        if (q == null || q.isEmpty()) {
            if (observeQueueKey.length() > 0) {
                observeQueueKey = "";
                games = new ArrayList<>();
                renderRows();
            }
        } else {
            StringBuilder key = new StringBuilder();
            for (Game g : q) {
                if (g == null) continue;
                key.append(g.id).append('|');
            }
            String k = key.toString();
            if (!k.equals(observeQueueKey)) {
                observeQueueKey = k;
                games = q;
                renderRows();
            }
            for (Game g : games) {
                if (g == null || g.id == null) continue;
                TextView chip = chips.get(g.id);
                if (chip != null) paintChip(chip, g.status, g.statusText);
            }
        }
        List<String> logs = ClaimService.liveLogs();
        StringBuilder sb = new StringBuilder();
        int start = Math.max(0, logs.size() - 10);
        for (int i = start; i < logs.size(); i++) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(logs.get(i));
        }
        String logText = sb.length() == 0 ? "（暂无日志）" : sb.toString();
        if (!logText.equals(tvLog.getText().toString())) {
            tvLog.setText(logText);
            svLog.post(() -> svLog.fullScroll(View.FOCUS_DOWN));
        }
    }

    private void startFromApi() {
        tvProgress.setText("正在获取本期免费内容列表…");
        new Thread(() -> {
            try {
                List<Game> pc = EpicApi.fetchFreeGames(20000);
                // 沿用缓存里的「安卓手游 / 其他限免」，避免从通知进来只剩电脑游戏
                List<Game> all = Game.merge(pc, null, Game.listFromJson(Prefs.getGamesJson(this)));
                Prefs.setGamesJson(this, Game.listToJson(all));
                final List<Game> todo = Game.filterTodo(this, all);
                runOnUiThread(() -> {
                    if (todo.isEmpty()) {
                        tvProgress.setText("本期没有需要领取的免费内容（可能已领取过或已设为不领取）");
                        btnStop.setText("完成");
                        btnTakeover.setEnabled(false);
                        finished = true;
                    } else {
                        games = todo;
                        startEngine();
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    tvProgress.setText("获取免费内容列表失败：" + e.getMessage());
                    btnStop.setText("完成");
                    btnTakeover.setEnabled(false);
                    finished = true;
                });
            }
        }).start();
    }

    private void startEngine() {
        if (starting) return;
        starting = true;
        renderRows();
        tvProgress.setText("准备开始…");
        engine = new ClaimEngine(this, web, games, this, 10 * 60_000L);
        engine.setHoldOnError(true);
        engine.start();
    }

    private static String kindTitle(String kind) {
        if ("mobile".equals(kind)) return "安卓手游";
        if ("extra".equals(kind)) return "限时喜加一（其他限免礼包 / DLC）";
        if ("deal".equals(kind)) return "发行商限免（-100%）";
        return "电脑游戏（PC）";
    }

    private void renderRows() {
        listGames.removeAllViews();
        chips.clear();
        lastScrolledId = "";
        LayoutInflater inf = LayoutInflater.from(this);
        String lastKind = "";
        for (Game g : games) {
            String k = g.kind == null ? "pc" : g.kind;
            if (!k.equals(lastKind)) {
                lastKind = k;
                TextView head = new TextView(this);
                head.setText(kindTitle(k));
                head.setTextColor(getColor(R.color.text));
                head.setTextSize(13);
                head.setTypeface(Typeface.DEFAULT_BOLD);
                head.setPadding(dp(4), dp(6), 0, dp(4));
                listGames.addView(head);
            }
            View row = inf.inflate(R.layout.item_game, listGames, false);
            // 领取进度行不需要「外部浏览器」按钮，隐藏并避免误触
            row.findViewById(R.id.btnGameExternal).setVisibility(View.GONE);
            ImageLoader.load(this, (ImageView) row.findViewById(R.id.ivGameIcon), g.image);
            ((TextView) row.findViewById(R.id.tvGameTitle)).setText(g.title);
            ((TextView) row.findViewById(R.id.tvGameSub)).setText(subtitle(g));
            TextView chip = row.findViewById(R.id.tvGameChip);
            chips.put(g.id, chip);
            paintChip(chip, g.status, g.statusText);
            listGames.addView(row);
        }
    }

    private String subtitle(Game g) {
        StringBuilder sb = new StringBuilder();
        if ("mobile".equals(g.kind)) sb.append("安卓手游 · ");
        else if ("extra".equals(g.kind)) sb.append("限时喜加一 · ");
        else if ("deal".equals(g.kind)) sb.append("发行商限免 · -100% · ");
        if (g.endMs > 0) sb.append("截止 ").append(MainActivity.fmtTime(g.endMs, "MM-dd HH:mm"));
        if (g.originalPrice > 0) sb.append(" · 原价 ").append(MainActivity.fmtPrice(g));
        if (("extra".equals(g.kind) || "deal".equals(g.kind)) && g.regionBlocked) sb.append(" · 国区账号可能不可领");
        return sb.toString();
    }

    static void paintChip(TextView chip, String status, String text) {
        int bg = R.color.chip_off_bg, fg = R.color.chip_off_fg;
        String label;
        if ("claimed".equals(status)) { label = "已领取"; bg = R.color.chip_ok_bg; fg = R.color.chip_ok_fg; }
        else if ("existed".equals(status)) { label = "已在库中"; bg = R.color.chip_ok_bg; fg = R.color.chip_ok_fg; }
        else if ("skipped".equals(status)) { label = "已跳过"; }
        else if ("notrun".equals(status)) { label = "未尝试"; }
        else if ("running".equals(status)) { label = (text == null || text.length() == 0) ? "进行中" : text; bg = R.color.chip_wait_bg; fg = R.color.chip_wait_fg; }
        else if (status != null && status.length() > 0) { label = (text == null || text.length() == 0) ? "未完成" : text; bg = R.color.chip_err_bg; fg = R.color.chip_err_fg; }
        else { label = "等待中"; }
        chip.setText(label);
        android.content.Context c = chip.getContext();
        chip.setTextColor(c.getColor(fg));
        if (chip.getBackground() instanceof GradientDrawable) {
            ((GradientDrawable) chip.getBackground().mutate()).setColor(c.getColor(bg));
        }
    }

    private void showBanner(String text) {
        tvBanner.setVisibility(View.VISIBLE);
        tvBanner.setText(text);
    }

    /** 手动接管 / 继续自动：暂停自动操作让用户在网页里手动点，或从暂停/卡住状态继续。 */
    private void onTakeoverClick() {
        if (finished || engine == null) return;
        if (holding || engine.isHolding()) {
            holding = false;
            engine.continueAfterHold();
            tvBanner.setVisibility(View.GONE);
            btnTakeover.setText("手动接管");
            tvProgress.setText("已跳过当前项，继续自动领取…");
            return;
        }
        if (engine.isPaused()) {
            engine.resume();
            tvBanner.setVisibility(View.GONE);
            btnTakeover.setText("手动接管");
            tvProgress.setText("已恢复自动领取…");
            return;
        }
        engine.pause();
        btnTakeover.setText("继续自动");
        tvProgress.setText("已暂停自动操作（手动接管中）");
        showBanner("已手动接管：自动操作已暂停，请在下方浏览器页面里手动点击完成当前项目；处理完点「继续自动」接着领取剩余项目。");
    }

    /** 手动刷新当前页面：重新加载当前商品/结算页，重新识别并继续自动领取当前这一项。 */
    private void onRefreshClick() {
        if (finished) { toast("本次领取已经结束"); return; }
        if (engine == null || !engine.isRunning()) { toast("当前没有正在处理的页面"); return; }
        holding = false;
        btnTakeover.setText("手动接管");
        tvBanner.setVisibility(View.GONE);
        tvProgress.setText("正在手动刷新当前页面…");
        engine.refreshCurrent();
        toast("已刷新当前页面");
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    /** 去商店手动：停掉自动流程，打开未完成条目的商品页（没有就用商店免费页）让用户自己点。 */
    private void onManualClick() {
        if (engine != null) engine.stop();
        finished = true;
        holding = false;
        Notifier.cancelAction(this);
        Scheduler.stopResume(this, "已切换为手动操作，已取消中断续跑");
        tvBanner.setVisibility(View.GONE);
        tvProgress.setText("请在打开的浏览器页面里手动领取");
        btnStop.setText("完成");
        btnTakeover.setEnabled(false);
        btnManual.setEnabled(true);
        String url = Web.STORE_FREE_URL;
        for (Game g : games) {
            if (g == null) continue;
            boolean done = "claimed".equals(g.status) || "existed".equals(g.status) || "skipped".equals(g.status);
            if (done) continue;
            if ("mobile".equals(g.kind) && g.directUrl != null && g.directUrl.length() > 0) url = g.directUrl;
            else if (g.url != null && g.url.length() > 0) url = g.url;
            break;
        }
        Intent i = new Intent(this, StoreWebActivity.class);
        i.putExtra(StoreWebActivity.EXTRA_URL, url);
        startActivity(i);
    }

    private void goHome() {
        try {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        } catch (Exception ignored) {}
        finish();
    }

    private void onStopClick() {
        if (observeMode) {
            if (ClaimService.isRunning()) {
                ClaimService.stopRunningFromUi();
                toast("正在停止后台自动领取…");
                tvProgress.setText("正在停止后台自动领取…");
            } else {
                goHome();
            }
            return;
        }
        if (!finished) {
            if (engine != null) engine.stop();
            finished = true;
            holding = false;
            Notifier.cancelAction(this);
            Scheduler.stopResume(this, "已手动停止自动领取，已取消中断续跑");
            tvProgress.setText("已停止");
            tvBanner.setVisibility(View.GONE);
            btnStop.setText("完成");
            btnTakeover.setEnabled(false);
            btnManual.setEnabled(true);
        } else {
            finish();
        }
    }

    @Override public void onBackPressed() {
        if (observeMode) { finish(); return; }
        if (engine != null) engine.stop();
        Scheduler.stopResume(this, "已离开领取页面，已取消中断续跑");
        finish();
    }

    private void recycleSyncWeb() {
        final WebView old = syncWeb;
        syncWeb = null;
        if (old == null) return;
        pendingDestroySyncWeb = old;
        try { old.stopLoading(); } catch (Exception ignored) {}
        H.postDelayed(() -> {
            if (pendingDestroySyncWeb == old) {
                pendingDestroySyncWeb = null;
                try { old.destroy(); } catch (Exception ignored) {}
            }
        }, 120);
    }

    @Override protected void onResume() {
        super.onResume();
        ACTIVE = true;
        if (observeMode) {
            H.removeCallbacks(observeTick);
            H.post(observeTick);
        }
    }

    @Override protected void onPause() {
        ACTIVE = false;
        if (observeMode) H.removeCallbacks(observeTick);
        super.onPause();
    }

    @Override protected void onDestroy() {
        ACTIVE = false;
        if (libSync != null) { try { libSync.cancel(); } catch (Exception ignored) {} libSync = null; }
        H.removeCallbacksAndMessages(null);
        if (syncWeb != null) { try { syncWeb.stopLoading(); syncWeb.destroy(); } catch (Exception ignored) {} syncWeb = null; }
        if (pendingDestroySyncWeb != null) { try { pendingDestroySyncWeb.destroy(); } catch (Exception ignored) {} pendingDestroySyncWeb = null; }
        if (engine != null) engine.stop();
        super.onDestroy();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    // ---------------- ClaimEngine.Listener ----------------

    @Override public void onLog(final String line) {
        Prefs.log(this, line);
        runOnUiThread(() -> {
            recent.add(line);
            while (recent.size() > 8) recent.remove(0);
            StringBuilder sb = new StringBuilder();
            for (String s : recent) { if (sb.length() > 0) sb.append('\n'); sb.append(s); }
            tvLog.setText(sb.toString());
            svLog.post(() -> svLog.fullScroll(View.FOCUS_DOWN));
        });
    }

    @Override public void onProgress(final String text) {
        runOnUiThread(() -> { if (!finished && !holding) tvProgress.setText(text); });
    }

    @Override public void onGameUpdate(final Game g) {
        runOnUiThread(() -> {
            TextView chip = chips.get(g.id);
            if (chip != null) paintChip(chip, g.status, g.statusText);
            // 自动滚到当前处理的那一行附近
            try { svHeaderScroll(g); } catch (Exception ignored) {}
        });
    }

    private void svHeaderScroll(Game g) {
        if (g.id != null && g.id.equals(lastScrolledId)) return;
        TextView chip = chips.get(g.id);
        if (chip == null) return;
        View row = (View) chip.getParent().getParent();
        if (row != null && listGames.indexOfChild(row) >= 0) {
            lastScrolledId = g.id;
            ScrollView sv = findViewById(R.id.svClaimGames);
            sv.post(() -> sv.scrollTo(0, Math.max(0, row.getTop() - dp(4))));
        }
    }

    @Override public void onUserAction(final String kind, final String msg) {
        Scheduler.stopResume(this, "需要人工验证，已暂停中断续跑");
        runOnUiThread(() -> {
            showBanner("⚠ " + msg);
            try {
                Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
                if (v != null && v.hasVibrator()) {
                    v.vibrate(VibrationEffect.createOneShot(140, VibrationEffect.DEFAULT_AMPLITUDE));
                }
            } catch (Exception ignored) {}
        });
    }

    @Override public void onUserActionCleared() {
        runOnUiThread(() -> {
            if (!holding && !finished) tvBanner.setVisibility(View.GONE);
        });
    }

    @Override public void onHold(final Game g, final String text) {
        runOnUiThread(() -> {
            if (finished) return;
            holding = true;
            btnTakeover.setEnabled(true);
            btnTakeover.setText("继续自动");
            tvProgress.setText("已停在这一项：" + g.title + "（" + text + "）");
            showBanner("「" + g.title + "」出错或卡住了：" + text
                    + "\n自动流程已停在这一项，你可以直接在下方浏览器页面里手动操作（点获取 / 结算 / 验证码）；处理完点「继续自动」跳过本项并继续剩余项目，或点「去商店手动」单独打开页面处理。");
        });
    }

    @Override public void onFinished(final String summary, final int claimed, final int existed, final int failed) {
        Prefs.setLastRun(this, summary);
        Scheduler.stopResume(this, null);
        // 关键：领取一结束就先把本次结果存下来（之后同步 Epic 库可能还要几秒，用户提前返回也不能丢记录）
        Results.save(this, summary, null, games);
        runOnUiThread(() -> {
            finished = true;
            holding = false;
            Notifier.cancelAction(this);
            tvProgress.setText("本次结果：" + summary);
            if (failed > 0) {
                showBanner("有 " + failed + " 项未完成：可以点「手动处理未完成项」打开浏览器页面自己领，或查看上方日志了解原因。");
                btnManual.setText("手动处理未完成项");
            } else {
                tvBanner.setVisibility(View.GONE);
                btnManual.setText("去商店手动");
            }
            btnStop.setText("完成");
            btnManual.setEnabled(true);
            btnTakeover.setEnabled(false);
            btnTakeover.setText("手动接管");
            Toast.makeText(this, summary, Toast.LENGTH_LONG).show();

            // 领完后先立刻发一条结果通知（点开即可看详情）；同步 Epic 库完成后再用同步结果更新同一条通知
            boolean hasResult = claimed > 0 || existed > 0 || failed > 0;
            if (hasResult) sendFinalNotification(summary, claimed, existed, failed, null);
            if (hasResult && Prefs.getLogin(this) == 1) {
                tvProgress.setText("本次结果：" + summary + " · 正在同步 Epic 库…");
                onLog("正在同步 Epic 库（读取订单记录，确认哪些已入库）…");
                // 只有真正需要同步时才创建隐藏 WebView，领取过程中不再额外常驻一个 WebView
                if (syncWeb == null) {
                    syncWeb = new WebView(this);
                    syncWeb.setLayoutParams(new android.view.ViewGroup.LayoutParams(1080, 1920));
                }
                libSync = new LibrarySync(this, syncWeb);
                libSync.start(new ArrayList<>(games), (ok, count, matched, err) -> {
                    libSync = null;
                    recycleSyncWeb();
                    String extra;
                    if (ok) {
                        extra = "已同步 Epic 库" + (matched > 0 ? "，确认已入库 " + matched + " 项" : "");
                        for (Game g : games) {
                            if (g == null || g.id == null) continue;
                            if ("existed".equals(Prefs.claimedStatus(this, g.id))) {
                                g.status = "existed";
                                g.statusText = "已入库";
                                TextView chip = chips.get(g.id);
                                if (chip != null) paintChip(chip, g.status, g.statusText);
                            }
                        }
                    } else {
                        extra = "Epic 库同步失败：" + err;
                        onLog("⚠ " + extra + "（已有记录不变）");
                    }
                    tvProgress.setText("本次结果：" + summary + " · " + extra);
                    Results.save(this, summary, extra, games);
                    sendFinalNotification(summary, claimed, existed, failed, extra);
                });
            } else {
                tvProgress.setText("本次结果：" + summary);
                if (!hasResult) sendFinalNotification(summary, claimed, existed, failed, null);
            }
        });
    }

    private void sendFinalNotification(String summary, int claimed, int existed, int failed, String syncNote) {
        String body = "本次：" + summary + (syncNote != null && syncNote.length() > 0 ? "；" + syncNote : "");
        if (claimed > 0 || existed > 0) {
            Notifier.resultDetailed(this, "Epic 喜加一：" + summary, body);
        } else if (failed > 0) {
            Notifier.resultDetailed(this, "Epic 自动领取未完成", body + "，点击查看领取结果和未领取原因");
        }
    }
}