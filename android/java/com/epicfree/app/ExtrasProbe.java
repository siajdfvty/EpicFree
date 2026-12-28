package com.epicfree.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 隐藏 WebView 抓取器（与 EpicAutoClaim 的 WebFetcher + Js.bridgeFetch 一致）：
 *   1) 打开 store.epicgames.com/en-US/free-games?lang=en-US（与可见领取页共享 Cookie）；
 *   2) 每 800ms 探测页面是否已过 Cloudflare、是否出现商店壳（PROBE_STORE_SHELL）；
 *   3) 就绪后注入 assets/extras_probe.js（同源 fetch：0 元促销 CN/US/HK + 手游 US/CN + Epic 加码好礼）；
 *   4) 轮询 window.__eac_result，交给 EpicApi.parseBridge 解析成 Game。
 * 直接原生 HTTP 访问 GraphQL / discover 会被 Cloudflare 403，必须在真实页面里同源 fetch。
 */
public final class ExtrasProbe {
    public interface Callback { void onResult(List<Game> extraGames); }

    private static final long TIMEOUT_MS = 45_000L;
    private static final long POLL_MS = 800L;
    private static final long CHALLENGE_GRACE_MS = 8_000L;
    private static final String STORE_SHELL_URL = Web.STORE_FREE_URL + "?lang=en-US";

    /** 与 EpicAutoClaim Js.PROBE_STORE_SHELL 一致。 */
    private static final String PROBE_STORE_SHELL = "(function(){try{"
            + "var b=document.body?String(document.body.innerText||''):'';"
            + "var t=document.title||'';"
            + "var head=t+' '+b.slice(0,300);"
            + "var challenge=/just a moment|verify you are human|performing security verification|checking your browser|attention required|请验证您是真人|请完成安全检查|安全验证|人机验证/i.test(head);"
            + "var ready=!!document.querySelector('egs-navigation')||(b.length>800&&/free games|免费游戏/i.test(head));"
            + "return JSON.stringify({url:String(location.href),challenge:challenge,ready:ready});"
            + "}catch(e){return JSON.stringify({error:String(e)});}})()";

    private static String sProbeJs;

    private final Context ctx;
    private final WebView web;
    private final Callback cb;
    private final Handler H = new Handler(Looper.getMainLooper());
    private boolean done = false;
    private long startAt = 0;
    private long stepStart = 0;
    private long challengeSince = 0;
    private boolean reloaded = false;
    /** 1 = 等商店壳就绪；2 = 等同源查询结果 */
    private int step = 0;

    private final Runnable deadline = new Runnable() {
        @Override public void run() { finish(null); }
    };

    public ExtrasProbe(Context ctx, WebView web, Callback cb) {
        this.ctx = ctx.getApplicationContext();
        this.web = web;
        this.cb = cb;
    }

    private static synchronized String probeJs(Context c) {
        if (sProbeJs != null) return sProbeJs;
        try {
            InputStream in = c.getApplicationContext().getAssets().open("extras_probe.js");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            String tpl = new String(bo.toByteArray(), StandardCharsets.UTF_8);
            sProbeJs = tpl.replace("__SALES_BODY__", EpicApi.salesBodyLiteral());
            return sProbeJs;
        } catch (Exception e) {
            return "";
        }
    }

    public static List<Game> cachedExtraGames(Context c) {
        List<Game> all = Game.listFromJson(Prefs.getGamesJson(c));
        List<Game> out = new ArrayList<>();
        for (Game g : all) if (g != null && !g.isPc()) out.add(g);
        return out;
    }

    public void start() {
        if (done) return;
        startAt = System.currentTimeMillis();
        stepStart = startAt;
        challengeSince = 0;
        reloaded = false;
        step = 1;
        try {
            Web.setupHidden(web, ctx);
            try { web.resumeTimers(); } catch (Exception ignored) {}
            web.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    return request.getUrl() == null || !Web.allowUrl(request.getUrl().toString());
                }
            });
            web.setWebChromeClient(new Web.BaseChrome());
            H.removeCallbacks(pollTick);
            H.removeCallbacks(deadline);
            H.postDelayed(deadline, TIMEOUT_MS);
            web.loadUrl(STORE_SHELL_URL);
            H.postDelayed(pollTick, 1400);
        } catch (Throwable t) { finish(null); }
    }

    private final Runnable pollTick = new Runnable() {
        @Override public void run() {
            if (done || web == null) return;
            H.postDelayed(pollTick, POLL_MS);
            try {
                if (step == 1) {
                    web.evaluateJavascript(PROBE_STORE_SHELL, value -> {
                        if (done || step != 1) return;
                        handleShell(value);
                    });
                } else if (step == 2) {
                    web.evaluateJavascript("(window.__eac_result||'')", value -> {
                        if (done || step != 2) return;
                        handleBridge(value);
                    });
                }
            } catch (Throwable t) { finish(null); }
        }
    };

    private void handleShell(String raw) {
        String json = decodeJsString(raw);
        if (json == null || json.isEmpty()) {
            if (System.currentTimeMillis() - stepStart > TIMEOUT_MS) finish(null);
            return;
        }
        try {
            JSONObject o = new JSONObject(json);
            if (o.has("error")) return;
            if (o.optBoolean("challenge")) {
                long now = System.currentTimeMillis();
                if (challengeSince == 0L) challengeSince = now;
                if (now - challengeSince > CHALLENGE_GRACE_MS && !reloaded) {
                    // 与 EpicAutoClaim 一样先给自动验证几秒；仍然挑战就重载一次共享已通过的 Cookie
                    reloaded = true;
                    challengeSince = now;
                    try { web.loadUrl(STORE_SHELL_URL); } catch (Exception ignored) {}
                }
                return;
            }
            challengeSince = 0L;
            if (o.optBoolean("ready")) {
                step = 2;
                stepStart = System.currentTimeMillis();
                String js = probeJs(ctx);
                if (!js.isEmpty()) {
                    try { web.evaluateJavascript(js, null); } catch (Throwable ignored) {}
                }
                return;
            }
        } catch (Exception ignored) {}
        if (System.currentTimeMillis() - stepStart > TIMEOUT_MS) finish(null);
    }

    private void handleBridge(String raw) {
        String json = decodeJsString(raw);
        if (json == null || json.isEmpty()) {
            if (System.currentTimeMillis() - stepStart > TIMEOUT_MS) finish(null);
            return;
        }
        try {
            JSONObject o = new JSONObject(json);
            boolean salesForbidden = o.optJSONArray("sales") == null && o.optString("salesErr", "").contains("403");
            boolean mobileForbidden = o.optJSONArray("mobile") == null && o.optString("mobileErr", "").contains("403");
            if (salesForbidden && mobileForbidden && !reloaded) {
                reloaded = true;
                step = 1;
                stepStart = System.currentTimeMillis();
                challengeSince = 0;
                try { web.loadUrl(STORE_SHELL_URL); } catch (Exception ignored) {}
                return;
            }
        } catch (Exception ignored) {}
        finish(EpicApi.parseBridge(json));
    }

    public void cancel() {
        done = true;
        H.removeCallbacksAndMessages(null);
    }

    /** 取消探测并立即用缓存回调一次，避免调用方悬空。 */
    public void cancelAndDeliver() {
        if (done) return;
        finish(null);
    }

    private void finish(EpicApi.BridgeResult res) {
        if (done) return;
        done = true;
        H.removeCallbacksAndMessages(null);
        List<Game> out = new ArrayList<>();
        try {
            boolean empty = res == null || res.games.isEmpty();
            if (res != null) {
                List<Game> got = res.games;
                int mobile = 0, extra = 0, deal = 0;
                for (Game g : got) {
                    if ("mobile".equals(g.kind)) mobile++;
                    else if ("extra".equals(g.kind)) extra++;
                    else if ("deal".equals(g.kind)) deal++;
                }
                Prefs.log(ctx, "接口刷新（EpicAutoClaim）：手游 " + mobile + " · 礼包/DLC " + extra
                        + " · 发行商限免 " + deal + " · 周免 CN/US 合并");
                for (String e : res.errors) Prefs.log(ctx, "接口提示：" + e);
                if (!res.salesErr.isEmpty()) {
                    Prefs.log(ctx, "接口提示：发行商/0 元促销接口暂时异常（" + res.salesErr + "）");
                }
            }
            if (!empty) out = new ArrayList<>(res.games);

            // 三类数据来自不同子请求：某一类失败时只补该类缓存，不能因为另一类有结果就把整张缓存表丢掉。
            boolean salesFailed = res == null || !res.salesErr.isEmpty() || hasErr(res, "0 元促销");
            boolean mobileFailed = res == null || !res.mobileErr.isEmpty() || hasErr(res, "手游限免");
            boolean extrasFailed = res == null || !res.extrasErr.isEmpty() || hasErr(res, "加码好礼");
            int restored = 0;
            if (empty || salesFailed || mobileFailed || extrasFailed) {
                Set<String> have = new HashSet<>();
                for (Game g : out) if (g != null && g.id != null && g.id.length() > 0) have.add(g.id);
                for (Game g : cachedExtraGames(ctx)) {
                    if (g == null || g.id == null || g.id.length() == 0) continue;
                    boolean mobile = g.id.startsWith("mobile:");
                    boolean sale = g.id.startsWith("sale:");
                    boolean extra = g.id.startsWith("extra:");
                    boolean need = empty
                            || (mobile && mobileFailed)
                            || (sale && salesFailed)
                            || (extra && extrasFailed);
                    if (!need || have.contains(g.id)) continue;
                    if (!mobile && !g.isCurrent()) continue;
                    out.add(g);
                    have.add(g.id);
                    restored++;
                }
            }

            if (empty) {
                if (res == null) {
                    Prefs.log(ctx, "接口刷新失败，已沿用 " + out.size() + " 条手游/礼包/发行商缓存");
                } else {
                    Prefs.log(ctx, "接口刷新返回为空（接口暂时异常），已沿用 " + out.size() + " 条手游/礼包/发行商缓存");
                }
            } else if (restored > 0) {
                Prefs.log(ctx, "接口部分异常，已补回 " + restored + " 条手游/礼包/发行商缓存");
            }
        } catch (Throwable ignored) {}
        cb.onResult(out);
    }

    private static boolean hasErr(EpicApi.BridgeResult res, String prefix) {
        if (res == null || res.errors == null) return false;
        for (String e : res.errors) {
            if (e != null && e.startsWith(prefix)) return true;
        }
        return false;
    }

    /** evaluateJavascript 返回的是「JSON 字符串字面量」，解回普通字符串。 */
    private static String decodeJsString(String value) {
        if (value == null || value.equals("null") || value.length() == 0) return null;
        try { return new JSONArray("[" + value + "]").getString(0); }
        catch (Exception e) { return null; }
    }
}