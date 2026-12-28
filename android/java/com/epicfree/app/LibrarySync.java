package com.epicfree.app;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 领取结束后同步 Epic 库：
 * 用一个隐藏 WebView 打开 accounts.epicgames.com，在已登录页面里同源拉订单历史（ajaxGetOrderHistory），
 * 把买过/领过的游戏名存入 Prefs.ownedTitles，并把本次列表里能对上的条目标记为「已入库」。
 * 与 HistoryActivity 的「同步我的 Epic 库」用的是同一套接口和匹配规则。
 */
public final class LibrarySync {
    public interface Callback {
        void onDone(boolean ok, int count, int matched, String err);
    }

    public interface ProgressListener {
        void onProgress(int pages, int count);
    }

    static final String SYNC_URL = "https://accounts.epicgames.com/account/transactions/purchases";
    private static final long TIMEOUT_MS = 45_000L;

    private final Context ctx;
    private final WebView web;
    private final Handler H = new Handler(Looper.getMainLooper());
    private boolean running = false;
    private boolean destroyed = false;
    private long startAt = 0;
    private long timeoutMs = TIMEOUT_MS;
    private ProgressListener progressListener;
    private Callback cb;
    private List<Game> focus;

    public void setTimeoutMs(long ms) {
        if (ms > 0) timeoutMs = ms;
    }

    public void setProgressListener(ProgressListener l) {
        progressListener = l;
    }

    /** 页面里跑：同源 fetch 订单历史接口，把每页 items[].description 收集到 window.__efSync.titles。 */
    static final String SYNC_JS =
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

    public LibrarySync(Context ctx, WebView web) {
        this.ctx = ctx.getApplicationContext();
        this.web = web;
    }

    public void start(List<Game> focusGames, Callback callback) {
        if (running || destroyed) return;
        if (Prefs.getLogin(ctx) != 1) {
            if (callback != null) callback.onDone(false, 0, 0, "未登录");
            return;
        }
        this.focus = focusGames;
        this.cb = callback;
        running = true;
        startAt = System.currentTimeMillis();
        try {
            Web.setupHidden(web, ctx);
            web.setWebChromeClient(new Web.BaseChrome());
            web.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    return request.getUrl() == null || !Web.allowUrl(request.getUrl().toString());
                }

                @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    return Web.blockHiddenResource(request);
                }

                @Override public void onPageFinished(WebView view, String url) {
                    if (!running || destroyed) return;
                    try { CookieManager.getInstance().flush(); } catch (Exception e) { Util.warn("LibrarySync", e); }
                    // 只有真正落在 accounts 的订单页才注入；/id/login 的地址里带 redirect_uri 参数同样含 accounts.epicgames.com，
                    // 以前用 contains 判断会在登录跳转页就提前请求订单接口，被挡成 403 报「没有权限读订单」。
                    Uri u = url == null ? null : Uri.parse(url);
                    String host = (u == null || u.getHost() == null) ? "" : u.getHost().toLowerCase(java.util.Locale.US);
                    String path = (u == null || u.getPath() == null) ? "" : u.getPath();
                    if (host.equals("accounts.epicgames.com") && path.startsWith("/account/")) {
                        H.postDelayed(() -> {
                            if (running && !destroyed) {
                                try { web.evaluateJavascript(SYNC_JS, null); } catch (Throwable e) { Util.warn("LibrarySync", e); }
                            }
                        }, 700);
                    }
                    // 登录跳转页（www.epicgames.com/id/login…）：等 SSO 自动跳到订单页；一直没跳过去由 timeout 兜底判「登录已过期」
                }
            });
            web.loadUrl(SYNC_URL);
        } catch (Throwable t) {
            finish(false, 0, 0, "无法打开账号订单页：" + t.getClass().getSimpleName());
            return;
        }
        H.postDelayed(poll, 1500);
        H.postDelayed(timeout, timeoutMs);
    }

    private final Runnable timeout = new Runnable() {
        @Override public void run() {
            if (!running || destroyed) return;
            String u = "";
            try { if (web != null) u = web.getUrl(); } catch (Exception e) { Util.warn("LibrarySync", e); }
            if (u != null && u.contains("/id/login")) finish(false, 0, 0, "登录已过期，请重新登录 Epic");
            else finish(false, 0, 0, "同步超时");
        }
    };

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!running || destroyed) return;
            try {
                web.evaluateJavascript(
                        "(function(){try{return window.__efSync?JSON.stringify(window.__efSync):null}catch(e){return null}})()",
                        value -> {
                            if (!running || destroyed) return;
                            String inner = Util.decodeJsString(value);
                            if (inner != null) {
                                try {
                                    JSONObject o = new JSONObject(inner);
                                    if (o.optBoolean("done", false)) {
                                        String err = o.optString("err", "");
                                        if (err.length() > 0) {
                                            finish(false, 0, 0, err);
                                        } else {
                                            onSyncData(o);
                                        }
                                        return;
                                    } else if (progressListener != null) {
                                        progressListener.onProgress(o.optInt("pages", 0), o.optInt("count", 0));
                                    }
                                } catch (Exception e) { Util.warn("LibrarySync", e); }
                            }
                            if (System.currentTimeMillis() - startAt > timeoutMs) {
                                finish(false, 0, 0, "同步超时");
                                return;
                            }
                            H.postDelayed(poll, 900);
                        });
            } catch (Throwable t) {
                finish(false, 0, 0, "同步失败");
            }
        }
    };

    private void onSyncData(JSONObject o) {
        running = false;
        H.removeCallbacksAndMessages(null);
        Set<String> titles = new LinkedHashSet<>();
        try {
            JSONArray t = o.optJSONArray("titles");
            if (t != null) for (int i = 0; i < t.length(); i++) {
                String s = t.optString(i, "").trim();
                if (s.length() > 0) titles.add(s);
            }
            StringBuilder sb = new StringBuilder();
            Set<String> norm = new HashSet<>();
            for (String s : titles) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(s);
                String n = History.norm(s);
                if (n.length() > 0) norm.add(n);
            }
            Prefs.setOwnedTitles(ctx, sb.toString(), titles.size());
            Set<String> pcConflictKeys = History.pcConflictKeys(Game.listFromJson(Prefs.getGamesJson(ctx)));
            if (focus != null) pcConflictKeys.addAll(History.pcConflictKeys(focus));
            int matched = 0;
            if (focus != null) {
                for (Game g : focus) {
                    if (g == null || g.title == null || g.id == null || g.id.length() == 0) continue;
                    if (History.matchesRemoteForGame(g, norm, pcConflictKeys)) {
                        Prefs.markClaimed(ctx, g.id, g.title, "existed");
                        matched++;
                    }
                }
            }
            Prefs.log(ctx, "已同步 Epic 库（历史限免同款订单同步）：订单记录 " + titles.size() + " 条，匹配当前已入库 " + matched + " 项");
            Callback c = cb;
            if (c != null) c.onDone(true, titles.size(), matched, "");
        } catch (Exception e) {
            Callback c = cb;
            if (c != null) c.onDone(false, 0, 0, "解析失败");
        }
    }

    private void finish(boolean ok, int count, int matched, String err) {
        if (!running && cb == null) return;
        running = false;
        H.removeCallbacksAndMessages(null);
        try { web.stopLoading(); } catch (Exception e) { Util.warn("LibrarySync", e); }
        Callback c = cb;
        cb = null;
        if (!ok) Prefs.log(ctx, "Epic 库同步失败：" + err + "（已有数据不变）");
        if (c != null) c.onDone(ok, count, matched, err);
    }

    /** evaluateJavascript 返回值解码见 Util.decodeJsString。 */
    public void cancel() {
        destroyed = true;
        running = false;
        cb = null;
        H.removeCallbacksAndMessages(null);
        try { web.stopLoading(); } catch (Exception e) { Util.warn("LibrarySync", e); }
    }
}