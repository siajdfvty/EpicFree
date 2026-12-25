package com.epicfree.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 可见的「自动领取」页面：展示进度 + 内嵌 WebView（需要人机验证时用户可直接在页面上操作）。 */
public class ClaimActivity extends Activity implements ClaimEngine.Listener {
    public static final String EXTRA_GAMES = "games";

    private TextView tvProgress, tvLog, tvBanner, tvTitle;
    private LinearLayout listGames;
    private WebView web;
    private TextView btnToggle, btnStop, btnManual;
    private ClaimEngine engine;
    private List<Game> games = new ArrayList<>();
    private final Map<String, TextView> chips = new HashMap<>();
    private final ArrayList<String> recent = new ArrayList<>();
    private boolean finished = false;
    private boolean webHidden = false;
    private boolean starting = false;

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
        web = findViewById(R.id.claimWeb);
        btnToggle = findViewById(R.id.btnToggleWeb);
        btnStop = findViewById(R.id.btnStopClaim);
        btnManual = findViewById(R.id.btnManualClaim);

        btnToggle.setOnClickListener(v -> toggleWeb());
        btnStop.setOnClickListener(v -> onStopClick());
        btnManual.setOnClickListener(v -> {
            if (engine != null) engine.stop();
            finished = true;
            Notifier.cancelAction(this);
            tvProgress.setText("自动领取已停止，请在商店页手动领取");
            btnStop.setText("完成");
            Intent i = new Intent(this, StoreWebActivity.class);
            i.putExtra(StoreWebActivity.EXTRA_URL, Web.STORE_FREE_URL);
            startActivity(i);
        });

        games = Game.listFromJson(getIntent().getStringExtra(EXTRA_GAMES));
        if (games.isEmpty()) startFromApi(); else startEngine();
    }

    private void startFromApi() {
        tvProgress.setText("正在获取本期免费游戏列表…");
        new Thread(() -> {
            try {
                List<Game> pc = EpicApi.fetchFreeGames(20000);
                // 沿用缓存里的「安卓手游 / 其他限免」，避免从通知进来只剩电脑游戏
                List<Game> all = Game.merge(pc, null, Game.listFromJson(Prefs.getGamesJson(this)));
                Prefs.setGamesJson(this, Game.listToJson(all));
                final List<Game> todo = Game.filterTodo(this, all);
                runOnUiThread(() -> {
                    if (todo.isEmpty()) {
                        tvProgress.setText("本期没有需要领取的免费游戏（可能已全部领取过）");
                        btnStop.setText("完成");
                        finished = true;
                    } else {
                        games = todo;
                        startEngine();
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    tvProgress.setText("获取免费游戏列表失败：" + e.getMessage());
                    btnStop.setText("完成");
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
        engine.start();
    }

    private void renderRows() {
        listGames.removeAllViews();
        chips.clear();
        LayoutInflater inf = LayoutInflater.from(this);
        for (Game g : games) {
            View row = inf.inflate(R.layout.item_game, listGames, false);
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
        else if ("extra".equals(g.kind)) sb.append("其他限免 · ");
        if (g.endMs > 0) sb.append("截止 ").append(MainActivity.fmtTime(g.endMs, "MM-dd HH:mm"));
        if (g.originalPrice > 0) sb.append(" · 原价 ").append(MainActivity.fmtPrice(g));
        if ("extra".equals(g.kind) && g.regionBlocked) sb.append(" · 国区账号可能不可领");
        return sb.toString();
    }

    static void paintChip(TextView chip, String status, String text) {
        int bg = R.color.chip_off_bg, fg = R.color.chip_off_fg;
        String label;
        if ("claimed".equals(status)) { label = "已领取"; bg = R.color.chip_ok_bg; fg = R.color.chip_ok_fg; }
        else if ("existed".equals(status)) { label = "已在库中"; bg = R.color.chip_ok_bg; fg = R.color.chip_ok_fg; }
        else if ("skipped".equals(status)) { label = "已跳过"; }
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

    private void toggleWeb() {
        webHidden = !webHidden;
        web.setVisibility(webHidden ? View.GONE : View.VISIBLE);
        btnToggle.setText(webHidden ? "显示网页" : "隐藏网页");
    }

    private void onStopClick() {
        if (!finished) {
            if (engine != null) engine.stop();
            finished = true;
            Notifier.cancelAction(this);
            tvProgress.setText("已停止");
            tvBanner.setVisibility(View.GONE);
            btnStop.setText("完成");
            btnManual.setEnabled(false);
        } else {
            finish();
        }
    }

    @Override public void onBackPressed() {
        if (engine != null) engine.stop();
        finish();
    }

    @Override protected void onDestroy() {
        if (engine != null) engine.stop();
        super.onDestroy();
    }

    // ---------------- ClaimEngine.Listener ----------------

    @Override public void onLog(final String line) {
        Prefs.log(this, line);
        runOnUiThread(() -> {
            recent.add(line);
            while (recent.size() > 4) recent.remove(0);
            StringBuilder sb = new StringBuilder();
            for (String s : recent) { if (sb.length() > 0) sb.append('\n'); sb.append(s); }
            tvLog.setText(sb.toString());
        });
    }

    @Override public void onProgress(final String text) {
        runOnUiThread(() -> tvProgress.setText(text));
    }

    @Override public void onGameUpdate(final Game g) {
        runOnUiThread(() -> {
            TextView chip = chips.get(g.id);
            if (chip != null) paintChip(chip, g.status, g.statusText);
        });
    }

    @Override public void onUserAction(final String kind, final String msg) {
        runOnUiThread(() -> {
            tvBanner.setVisibility(View.VISIBLE);
            tvBanner.setText("⚠ " + msg);
            if (webHidden) toggleWeb();
            try {
                Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
                if (v != null && v.hasVibrator()) {
                    v.vibrate(VibrationEffect.createOneShot(140, VibrationEffect.DEFAULT_AMPLITUDE));
                }
            } catch (Exception ignored) {}
        });
    }

    @Override public void onFinished(final String summary, int claimed, int existed, int failed) {
        Prefs.setLastRun(this, summary);
        // 领完也发一条通知（以前只有后台定时任务才发，手动领取只弹 Toast）
        if (claimed > 0 || existed > 0) {
            Notifier.result(this, "Epic 喜加一：" + summary, "本次：" + summary, false);
        } else if (failed > 0) {
            Notifier.result(this, "Epic 自动领取未完成", summary + "，点击打开 App 查看日志", false);
        }
        runOnUiThread(() -> {
            finished = true;
            Notifier.cancelAction(this);
            tvBanner.setVisibility(View.GONE);
            tvProgress.setText("本次结果：" + summary);
            btnStop.setText("完成");
            btnManual.setEnabled(false);
            btnToggle.setEnabled(false);
            Toast.makeText(this, summary, Toast.LENGTH_LONG).show();
        });
    }
}