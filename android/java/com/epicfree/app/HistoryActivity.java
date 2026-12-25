package com.epicfree.app;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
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
    private static final String SYNC_URL = "https://accounts.epicgames.com/account/transactions/purchases";
    private static final int F_ALL = 0, F_MISS = 1, F_OWN = 2;
    private static final long SYNC_TIMEOUT_MS = 80_000;

    private ListView list;
    private TextView tvSummary, tvMiss, tvSyncInfo, tvEmpty, btnSync;
    private final TextView[] filters = new TextView[3];
    private WebView syncWeb;
    private final Handler H = new Handler(Looper.getMainLooper());

    private final List<History.Item> all = new ArrayList<>();
    private final List<Object> rows = new ArrayList<>();
    private final HistAdapter adapter = new HistAdapter();

    private int filter = F_ALL;
    private boolean syncing = false;
    private boolean destroyed = false;
    private long syncStartAt = 0;
    private boolean synced = false;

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

        syncWeb = findViewById(R.id.histWeb);
        Web.setup(syncWeb, this);
        syncWeb.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return request.getUrl() == null || !Web.allowUrl(request.getUrl().toString());
            }

            @Override public void onPageFinished(WebView view, String url) {
                if (!syncing || destroyed) return;
                try { CookieManager.getInstance().flush(); } catch (Exception ignored) {}
                if (url != null && url.contains("accounts.epicgames.com")) {
                    tvSyncInfo.setText("正在读取订单记录…");
                    H.postDelayed(HistoryActivity.this::injectSyncJs, 700);
                } else if (url != null && url.contains("/id/login")) {
                    tvSyncInfo.setText("正在确认登录状态…");
                }
            }
        });

        reloadData();
        refreshLive();
    }

    // ---------------- 数据 ----------------

    /** 顺手刷新一下当期免费列表，让「本周」这一条和 Epic 实时一致（失败就用缓存）。 */
    private void refreshLive() {
        new Thread(() -> {
            try {
                List<Game> l = EpicApi.fetchFreeGames(15000);
                if (l != null && !l.isEmpty()) {
                    // 只刷新电脑版，保留缓存里的安卓手游 / 其他限免条目
                    List<Game> cached = Game.listFromJson(Prefs.getGamesJson(this));
                    Prefs.setGamesJson(this, Game.listToJson(Game.merge(l, null, cached)));
                    runOnUiThread(() -> { if (!destroyed) reloadData(); });
                }
            } catch (Exception ignored) {}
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
        try { syncWeb.loadUrl(SYNC_URL); } catch (Exception e) { syncFailed("打不开账号页面：" + e.getMessage()); return; }
        H.removeCallbacks(syncTick);
        H.postDelayed(syncTick, 1500);
        H.removeCallbacks(syncTimeout);
        H.postDelayed(syncTimeout, SYNC_TIMEOUT_MS);
    }

    private final Runnable syncTimeout = new Runnable() {
        @Override public void run() {
            if (!syncing) return;
            String u = "";
            try { u = syncWeb.getUrl(); } catch (Exception ignored) {}
            if (u != null && u.contains("/id/login")) syncFailed("登录已过期，请回主页重新登录 Epic 后再同步");
            else syncFailed("同步超时，请确认网络正常、Epic 能打开后再试");
        }
    };

    /** 页面里跑：同源 fetch 订单历史接口，把每页 items[].description 收集到 window.__efSync.titles。 */
    private static final String SYNC_JS =
            "(function(){if(window.__efSync)return 'running';" +
            "var S=window.__efSync={done:false,err:'',pages:0,count:0,titles:[]};" +
            "(async function(){try{" +
            "var token='',guard=0,seen={};" +
            "while(guard<150){" +
            "var url='/account/v2/payment/ajaxGetOrderHistory?sortDir=DESC&sortBy=DATE&nextPageToken='+encodeURIComponent(token)+'&locale=en-US';" +
            "var resp=await fetch(url,{credentials:'include',headers:{'Accept':'application/json, text/plain, */*','x-requested-with':'XMLHttpRequest'}});" +
            "if(resp.status===401||resp.status===403) throw new Error('没有权限读订单（登录可能已过期，或触发了 Epic 安全验证）');" +
            "if(!resp.ok) throw new Error('HTTP '+resp.status);" +
            "var txt=await resp.text();" +
            "var d; try{d=JSON.parse(txt);}catch(e){ throw new Error('返回的不是订单数据（可能触发了 Epic 安全验证）'); }" +
            "var orders=(d&&d.orders)||[];" +
            "for(var i=0;i<orders.length;i++){var its=(orders[i]&&orders[i].items)||[];for(var k=0;k<its.length;k++){var it=its[k]||{};var nm=String(it.description||it.name||'').trim();if(nm){var key=nm.toLowerCase();if(!seen[key]){seen[key]=1;S.titles.push(nm);}}}}" +
            "S.pages++;S.count=S.titles.length;" +
            "var nt=(d&&d.nextPageToken)||'';" +
            "if(!nt||nt===token||!orders.length) break;" +
            "token=nt;guard++;}" +
            "S.done=true;}catch(e){S.err=String((e&&e.message)||e);S.done=true;}})();" +
            "return 'started';})()";

    private void injectSyncJs() {
        if (!syncing || destroyed) return;
        syncWeb.evaluateJavascript(SYNC_JS, null);
    }

    private final Runnable syncTick = new Runnable() {
        @Override public void run() {
            if (!syncing || destroyed) return;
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
        reloadData();
        toast("已同步：读到 " + count + " 条订单记录，已更新「没接住」名单");
    }

    private void syncFailed(String msg) {
        syncing = false;
        H.removeCallbacks(syncTick);
        H.removeCallbacks(syncTimeout);
        btnSync.setEnabled(true);
        try { syncWeb.stopLoading(); } catch (Exception ignored) {}
        tvSyncInfo.setText("同步失败：" + msg + "（已有数据不变）");
        toast("同步失败：" + msg);
    }

    @Override protected void onResume() {
        super.onResume();
        try { syncWeb.onResume(); } catch (Exception ignored) {}
    }

    @Override public void onBackPressed() {
        finish();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        syncing = false;
        H.removeCallbacksAndMessages(null);
        try { syncWeb.destroy(); } catch (Exception ignored) {}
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
            return v;
        }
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