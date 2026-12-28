package com.epicfree.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

/**
 * 「历史限免」页：Epic 历年送过的免费游戏（按月份分组），并标出「已入库 / 没接住 / 可领取 / 即将开始」。
 * 点右上角「同步我的 Epic 库」会用一个隐藏 WebView 打开已登录的 accounts.epicgames.com，
 * 在页面里读订单历史接口（ajaxGetOrderHistory），把买过/领过的游戏名存下来用于判断「哪些没接住」。
 */
public class HistoryActivity extends Activity {
    private static final int F_ALL = 0, F_MISS = 1, F_OWN = 2;
    private static final long SYNC_TIMEOUT_MS = 80_000;
    /** 历史限免页的实时免费列表固定每 6 小时刷新一次（打开页面时若已过间隔才请求网络） */
    private static final long LIVE_REFRESH_MS = 6L * 3600 * 1000;
    private static final long LIVE_RETRY_MS = 60_000L;   // 上次刷新失败后至少隔 60 秒再自动重试

    private ListView list;
    private TextView tvSummary, tvMiss, tvSyncInfo, tvEmpty, btnSync;
    private final TextView[] filters = new TextView[3];
    private WebView syncWeb;
    private WebView pendingDestroySyncWeb;
    private final Handler H = new Handler(Looper.getMainLooper());

    private final List<History.Item> all = new ArrayList<>();
    private final List<Object> rows = new ArrayList<>();
    private final HistAdapter adapter = new HistAdapter();

    private int filter = F_ALL;
    private boolean syncing = false;
    private boolean destroyed = false;
    private boolean firstResume = true;
    private long syncStartAt = 0;
    private boolean synced = false;
    private boolean liveRefreshing = false;
    private long liveFailedAt = 0;

    private final SimpleDateFormat monthFmt = new SimpleDateFormat("yyyy年M月", Locale.CHINA);
    private final SimpleDateFormat dayFmt = new SimpleDateFormat("MM.dd", Locale.CHINA);

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_history);
        TimeZone tz = TimeZone.getTimeZone("Asia/Shanghai");
        monthFmt.setTimeZone(tz);
        dayFmt.setTimeZone(tz);

        list = findViewById(R.id.listHistory);
        tvSummary = findViewById(R.id.tvHistSummary);
        tvMiss = findViewById(R.id.tvHistMiss);
        tvSyncInfo = findViewById(R.id.tvHistSyncInfo);
        tvEmpty = findViewById(R.id.tvHistEmpty);
        btnSync = findViewById(R.id.btnHistSync);
        filters[0] = findViewById(R.id.fHistAll);
        filters[1] = findViewById(R.id.fHistMiss);
        filters[2] = findViewById(R.id.fHistOwn);
        for (int i = 0; i < 3; i++) {
            final int f = i;
            filters[i].setOnClickListener(v -> { filter = f; applyFilter(); });
        }
        btnSync.setOnClickListener(v -> startSync());
        findViewById(R.id.btnHistBack).setOnClickListener(v -> finish());
        list.setAdapter(adapter);

        reloadData();
        refreshLiveIfDue(false);
    }

    /** 同步用的隐藏 WebView 只在点「同步我的 Epic 库」时创建，平时不常驻。 */
    private void ensureSyncWeb() {
        if (syncWeb != null) return;
        WebView w = new WebView(this);
        w.setLayoutParams(new android.view.ViewGroup.LayoutParams(1080, 1920));
        Web.setupHidden(w, this);
        w.setWebChromeClient(new Web.BaseChrome());
        w.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return request.getUrl() == null || !Web.allowUrl(request.getUrl().toString());
            }

            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return Web.blockHiddenResource(request);
            }

            @Override public void onPageFinished(WebView view, String url) {
                if (!syncing || destroyed) return;
                try { CookieManager.getInstance().flush(); } catch (Exception ignored) {}
                // 只有真正落在 accounts 的订单页才注入订单脚本。
                // 不能再用 url.contains("accounts.epicgames.com")：/id/login 的地址里带着 redirect_uri 参数，
                // 同样包含 accounts.epicgames.com，会在登录跳转页就提前请求订单接口，被挡成 403 报「没有权限读订单」。
                Uri u = url == null ? null : Uri.parse(url);
                String host = (u == null || u.getHost() == null) ? "" : u.getHost().toLowerCase(Locale.US);
                String path = (u == null || u.getPath() == null) ? "" : u.getPath();
                if (host.equals("accounts.epicgames.com") && path.startsWith("/account/")) {
                    tvSyncInfo.setText("正在读取订单记录…");
                    H.postDelayed(HistoryActivity.this::injectSyncJs, 700);
                } else if (path.contains("/id/login")) {
                    // 登录跳转页：SSO 会自动把页面带到 accounts.epicgames.com 的订单页，这里只等待，超时由 syncTimeout 兜底
                    tvSyncInfo.setText("正在确认登录状态…");
                }
            }
        });
        syncWeb = w;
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

    // ---------------- 数据 ----------------

    /**
     * 顺手刷新一下当期免费列表，让「本周」这一条和 Epic 实时一致（失败就用缓存）。
     * 按固定 6 小时间隔刷新；失败不更新时间戳，失败后隔 60 秒才允许再次自动重试。
     */
    private void refreshLiveIfDue(boolean force) {
        if (destroyed || liveRefreshing) return;
        long now = System.currentTimeMillis();
        long last = Prefs.getHistoryLiveAt(this);
        if (!force && last > 0 && now - last < LIVE_REFRESH_MS) return;
        if (!force && liveFailedAt > 0 && now - liveFailedAt < LIVE_RETRY_MS) return;
        liveRefreshing = true;
        new Thread(() -> {
            boolean ok = false;
            try {
                List<Game> l = EpicApi.fetchFreeGames(15000);
                if (l != null && !l.isEmpty()) {
                    // 只刷新电脑版，保留缓存里的安卓手游 / 其他限免条目
                    List<Game> cached = Game.listFromJson(Prefs.getGamesJson(this));
                    Prefs.setGamesJson(this, Game.listToJson(Game.merge(l, null, cached)));
                    Prefs.setHistoryLiveAt(this, System.currentTimeMillis());
                    ok = true;
                    runOnUiThread(() -> { if (!destroyed) reloadData(); });
                }
            } catch (Exception ignored) {
            } finally {
                final boolean success = ok;
                runOnUiThread(() -> {
                    liveRefreshing = false;
                    if (!success) liveFailedAt = System.currentTimeMillis();
                });
            }
        }, "epicfree-hist-live").start();
    }

    private void reloadData() {
        all.clear();
        all.addAll(History.build(this));
        synced = History.hasSync(this);
        updateHeader();
        paintFilters();
        applyFilter();
    }

    private void updateHeader() {
        int cy = History.yearOf(System.currentTimeMillis());
        int totalYear = 0, ownedYear = 0, missYear = 0, missAll = 0, ownAll = 0;
        for (History.Item it : all) {
            boolean missed = it.state == History.ENDED && !it.owned;
            if (it.owned) ownAll++;
            if (missed) missAll++;
            if (History.yearOf(it.startMs) == cy) {
                totalYear++;
                if (it.owned) ownedYear++;
                if (missed) missYear++;
            }
        }
        tvSummary.setText(cy + " 年 Epic 一共送了 " + totalYear + " 款");
        if (synced) {
            tvMiss.setText("你已入库 " + ownedYear + " 款，没接住 " + missYear + " 款（往年累计已入库 " + ownAll + " 款）");
            tvSyncInfo.setText("已同步 Epic 库：" + Prefs.getOwnedCount(this) + " 条订单记录 · " + MainActivity.fmtTime(Prefs.getOwnedAt(this), "MM-dd HH:mm")
                    + " · 共收录 " + all.size() + " 条限免记录（含安卓手游），数据更新到 " + History.bundledUpdated(this));
        } else {
            tvMiss.setText("本 App 领过并记录 " + ownAll + " 款；想知道「没接住」哪些，点右上角同步你的 Epic 库");
            tvSyncInfo.setText("还没同步过 · 共收录 " + all.size() + " 条限免记录（含安卓手游），数据更新到 " + History.bundledUpdated(this));
        }
    }

    private void paintFilters() {
        int miss = 0, own = 0;
        for (History.Item it : all) {
            if (it.owned) own++;
            else if (it.state == History.ENDED) miss++;
        }
        String[] labels = {"全部 " + all.size(), (synced ? "没接住 " : "没接住(待同步) ") + miss, "已入库 " + own};
        for (int i = 0; i < 3; i++) {
            boolean sel = (i == filter);
            filters[i].setText(labels[i]);
            filters[i].setTextColor(getColor(sel ? R.color.btn_primary_fg : R.color.chip_off_fg));
            if (filters[i].getBackground() instanceof GradientDrawable) {
                ((GradientDrawable) filters[i].getBackground().mutate()).setColor(getColor(sel ? R.color.accent : R.color.chip_off_bg));
            }
        }
    }

    private void applyFilter() {
        rows.clear();
        String lastMonth = null;
        for (History.Item it : all) {
            if (filter == F_MISS) {
                if (!(it.state == History.ENDED && !it.owned)) continue;
            } else if (filter == F_OWN) {
                if (!it.owned) continue;
            }
            String m = monthFmt.format(new Date(it.startMs));
            if (!m.equals(lastMonth)) {
                rows.add(m);
                lastMonth = m;
            }
            rows.add(it);
        }
        adapter.notifyDataSetChanged();
        if (rows.isEmpty()) {
            tvEmpty.setVisibility(View.VISIBLE);
            if (filter == F_MISS) {
                tvEmpty.setText(synced
                        ? "太强了，没有漏掉的游戏 🎉"
                        : "还没同步你的 Epic 库，判断不了哪些没接住。\n点右上角「同步我的 Epic 库」，读一下你的订单记录就行。");
            } else if (filter == F_OWN) {
                tvEmpty.setText(synced ? "还没有匹配到已入库的游戏" : "还没有已入库记录。\n本 App 领过的游戏会显示在这里；同步 Epic 库后会把以前手动领的也算上。");
            } else {
                tvEmpty.setText("暂无历史限免数据");
            }
        } else {
            tvEmpty.setVisibility(View.GONE);
        }
        paintFilters();
    }

    // ---------------- 同步我的 Epic 库 ----------------

    private void startSync() {
        if (syncing) return;
        if (Prefs.getLogin(this) != 1) {
            toast("请回主页先点「登录 Epic」登录后再同步");
            return;
        }
        syncing = true;
        syncStartAt = System.currentTimeMillis();
        btnSync.setEnabled(false);
        tvSyncInfo.setText("正在同步 Epic 库… 正在打开账号订单页");
        try {
            ensureSyncWeb();
            syncWeb.loadUrl(LibrarySync.SYNC_URL);
        } catch (Exception e) { syncFailed("打不开账号页面：" + e.getMessage()); return; }
        H.removeCallbacks(syncTick);
        H.postDelayed(syncTick, 1500);
        H.removeCallbacks(syncTimeout);
        H.postDelayed(syncTimeout, SYNC_TIMEOUT_MS);
    }

    private final Runnable syncTimeout = new Runnable() {
        @Override public void run() {
            if (!syncing) return;
            String u = "";
            try { if (syncWeb != null) u = syncWeb.getUrl(); } catch (Exception ignored) {}
            if (u != null && u.contains("/id/login")) syncFailed("登录已过期，请回主页重新登录 Epic 后再同步");
            else syncFailed("同步超时，请确认网络正常、Epic 能打开后再试");
        }
    };

    private void injectSyncJs() {
        if (!syncing || destroyed || syncWeb == null) return;
        syncWeb.evaluateJavascript(LibrarySync.SYNC_JS, null);
    }

    private final Runnable syncTick = new Runnable() {
        @Override public void run() {
            if (!syncing || destroyed || syncWeb == null) return;
            // 页面还在登录跳转：等到超时兜底即可，这里只轮询 __efSync
            syncWeb.evaluateJavascript(
                    "(function(){try{return window.__efSync?JSON.stringify(window.__efSync):null}catch(e){return null}})()",
                    value -> {
                        if (!syncing || destroyed) return;
                        String inner = decodeJsString(value);
                        if (inner != null) {
                            try {
                                JSONObject o = new JSONObject(inner);
                                if (o.optBoolean("done", false)) {
                                    String err = o.optString("err", "");
                                    if (err.length() > 0) {
                                        syncFailed(err);
                                    } else {
                                        JSONArray t = o.optJSONArray("titles");
                                        Set<String> set = new LinkedHashSet<>();
                                        if (t != null) for (int i = 0; i < t.length(); i++) {
                                            String s = t.optString(i, "").trim();
                                            if (s.length() > 0) set.add(s);
                                        }
                                        StringBuilder sb = new StringBuilder();
                                        for (String s : set) {
                                            if (sb.length() > 0) sb.append('\n');
                                            sb.append(s);
                                        }
                                        Prefs.setOwnedTitles(HistoryActivity.this, sb.toString(), set.size());
                                        Prefs.log(HistoryActivity.this, "已同步 Epic 库：订单记录 " + set.size() + " 条（" + o.optInt("pages", 0) + " 页）");
                                        syncDone(set.size());
                                    }
                                    return;
                                } else {
                                    int pages = o.optInt("pages", 0), cnt = o.optInt("count", 0);
                                    tvSyncInfo.setText("正在读取订单记录… 第 " + Math.max(1, pages) + " 页，已读到 " + cnt + " 条");
                                }
                            } catch (Exception ignored) {}
                        }
                        H.postDelayed(syncTick, 900);
                    });
        }
    };

    /** evaluateJavascript 返回的是「JSON 字符串字面量」（带转义引号），解回普通字符串。 */
    private static String decodeJsString(String value) {
        if (value == null || value.equals("null") || value.length() == 0) return null;
        try { return new JSONArray("[" + value + "]").getString(0); }
        catch (Exception e) { return null; }
    }

    private void syncDone(int count) {
        syncing = false;
        H.removeCallbacks(syncTick);
        H.removeCallbacks(syncTimeout);
        btnSync.setEnabled(true);
        recycleSyncWeb();
        reloadData();
        toast("已同步：读到 " + count + " 条订单记录，已更新「没接住」名单");
    }

    private void syncFailed(String msg) {
        syncing = false;
        H.removeCallbacks(syncTick);
        H.removeCallbacks(syncTimeout);
        btnSync.setEnabled(true);
        recycleSyncWeb();
        tvSyncInfo.setText("同步失败：" + msg + "（已有数据不变）");
        toast("同步失败：" + msg);
    }

    @Override protected void onResume() {
        super.onResume();
        try { if (syncWeb != null) syncWeb.onResume(); } catch (Exception ignored) {}
        // 领完/同步完回到历史页时刷新本地列表（读取最新领取记录和已同步的 Epic 订单库）；
        // 实时免费列表仍按固定 6 小时刷新，不每次打开都请求网络
        if (firstResume) firstResume = false;
        else if (!syncing) {
            reloadData();
            refreshLiveIfDue(false);
        }
    }

    @Override public void onBackPressed() {
        finish();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        syncing = false;
        H.removeCallbacksAndMessages(null);
        try { if (syncWeb != null) { syncWeb.stopLoading(); syncWeb.destroy(); } } catch (Exception ignored) {}
        syncWeb = null;
        try { if (pendingDestroySyncWeb != null) pendingDestroySyncWeb.destroy(); } catch (Exception ignored) {}
        pendingDestroySyncWeb = null;
        super.onDestroy();
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    // ---------------- 列表适配器 ----------------

    private final class HistAdapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int position) { return rows.get(position) instanceof String ? 0 : 1; }
        @Override public boolean isEnabled(int position) { return false; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            Object o = rows.get(position);
            LayoutInflater inf = LayoutInflater.from(HistoryActivity.this);
            if (o instanceof String) {
                TextView tv = (convertView instanceof TextView) ? (TextView) convertView : (TextView) inf.inflate(R.layout.item_history_month, parent, false);
                tv.setText((String) o);
                return tv;
            }
            History.Item it = (History.Item) o;
            View v = convertView;
            if (v == null || v.findViewById(R.id.tvHistTitle) == null) {
                v = inf.inflate(R.layout.item_history, parent, false);
            }
            ImageView cover = v.findViewById(R.id.ivHistCover);
            if (it.img != null && it.img.length() > 0) {
                ImageLoader.load(HistoryActivity.this, cover, it.img);
            } else {
                cover.setTag(null);
                cover.setImageDrawable(null);
            }
            ((TextView) v.findViewById(R.id.tvHistTitle)).setText(it.title);
            ((TextView) v.findViewById(R.id.tvHistDate)).setText(dateRange(it) + (it.kind == 1 ? " · 安卓手游" : ""));
            paintChip(v.findViewById(R.id.tvHistChip), it);
            // 点击整行进入商城：当期条目用精确商品页，老历史条目用 Epic 商店搜索页兜底
            v.setClickable(true);
            v.setOnClickListener(x -> openStore(it));
            return v;
        }
    }

    private void openStore(History.Item it) {
        String search = Web.searchUrl(it == null ? "" : it.title);
        String url = it == null ? "" : it.url;
        if (url == null || !url.startsWith("http")) url = search;
        Intent i = new Intent(this, StoreWebActivity.class);
        i.putExtra(StoreWebActivity.EXTRA_URL, url);
        // 有些商品页会被 Epic 跳到游戏库：StoreWebActivity 会改打开商店搜索页
        i.putExtra(StoreWebActivity.EXTRA_FALLBACK_URL, search);
        startActivity(i);
    }

    private String dateRange(History.Item it) {
        String a = dayFmt.format(new Date(it.startMs));
        String b = dayFmt.format(new Date(it.endMs));
        int ya = History.yearOf(it.startMs), yb = History.yearOf(it.endMs);
        if (ya != yb) {
            SimpleDateFormat y = new SimpleDateFormat("yyyy.MM.dd", Locale.CHINA);
            y.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
            return y.format(new Date(it.startMs)) + " - " + y.format(new Date(it.endMs));
        }
        return ya + "." + a + " - " + b;
    }

    private void paintChip(TextView chip, History.Item it) {
        int bg, fg;
        String label;
        if (it.state == History.UPCOMING) {
            label = "即将开始"; bg = R.color.chip_soon_bg; fg = R.color.chip_soon_fg;
        } else if (it.owned) {
            label = "已入库"; bg = R.color.chip_ok_bg; fg = R.color.chip_ok_fg;
        } else if (it.state == History.CURRENT) {
            label = "可领取"; bg = R.color.chip_wait_bg; fg = R.color.chip_wait_fg;
        } else if (synced) {
            label = "没接住"; bg = R.color.chip_err_bg; fg = R.color.chip_err_fg;
        } else {
            label = "已结束"; bg = R.color.chip_off_bg; fg = R.color.chip_off_fg;
        }
        chip.setText(label);
        chip.setTextColor(getColor(fg));
        if (chip.getBackground() instanceof GradientDrawable) {
            ((GradientDrawable) chip.getBackground().mutate()).setColor(getColor(bg));
        }
    }
}