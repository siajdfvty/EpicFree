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

    // 壳页加载与接口脚本分开计时，避免切换账号后冷启动刚好卡在单个 45 秒上限；总时长再加一道兜底
    private static final long SHELL_TIMEOUT_MS = 35_000L;
    private static final long SCRIPT_TIMEOUT_MS = 45_000L;
    private static final long TOTAL_TIMEOUT_MS = 75_000L;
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
    private final boolean reuseAllowed;
    private boolean shellReusable = false;
    private boolean reusedShell = false;
    /** 0 = 复用前快速检查已有壳页；1 = 等商店壳就绪；2 = 等同源查询结果 */
    private int step = 0;

    private final Runnable deadline = new Runnable() {
        @Override public void run() {
            finish(null, "整次探测超时（" + (TOTAL_TIMEOUT_MS / 1000) + " 秒，停在"
                    + (step == 2 ? "接口脚本" : "壳页加载") + "）");
        }
    };

    public ExtrasProbe(Context ctx, WebView web, Callback cb) {
        this(ctx, web, cb, false);
    }

    public ExtrasProbe(Context ctx, WebView web, Callback cb, boolean reuseShell) {
        this.ctx = ctx.getApplicationContext();
        this.web = web;
        this.cb = cb;
        this.reuseAllowed = reuseShell;
    }

    /** 上一次探测完整成功且页面仍留在壳页时，允许下一次同账号刷新跳过重新加载壳页。 */
    public boolean canReuseShell() {
        return done && shellReusable;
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
        reusedShell = false;
        shellReusable = false;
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
            H.postDelayed(deadline, TOTAL_TIMEOUT_MS);
            if (reuseAllowed && isStoreFreeUrl(web.getUrl())) {
                // 只复用上一次成功且仍停在免费页的 WebView 壳；先校验 ready 且无 Cloudflare 挑战
                step = 0;
                H.postDelayed(pollTick, 120);
            } else {
                loadShell();
            }
        } catch (Throwable t) { finish(null, "WebView 启动异常"); }
    }

    private void loadShell() {
        step = 1;
        stepStart = System.currentTimeMillis();
        challengeSince = 0;
        reusedShell = false;
        try { web.loadUrl(STORE_SHELL_URL); } catch (Exception ignored) {}
        H.removeCallbacks(pollTick);
        H.postDelayed(pollTick, 1400);
    }

    private void startScript() {
        step = 2;
        stepStart = System.currentTimeMillis();
        String js = probeJs(ctx);
        if (js.isEmpty()) {
            finish(null, "接口脚本读取失败");
            return;
        }
        try { web.evaluateJavascript(js, null); } catch (Throwable t) {
            finish(null, "接口脚本执行失败");
            return;
        }
        H.removeCallbacks(pollTick);
        H.postDelayed(pollTick, POLL_MS);
    }

    private static boolean isStoreFreeUrl(String url) {
        if (url == null || url.length() == 0) return false;
        int q = url.indexOf('?');
        if (q >= 0) url = url.substring(0, q);
        int h = url.indexOf('#');
        if (h >= 0) url = url.substring(0, h);
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        return url.equals(Web.STORE_FREE_URL) || url.equals(Web.STORE_FREE_URL_EN)
                || (url.startsWith("https://store.epicgames.com/") && url.endsWith("/free-games"));
    }

    private final Runnable pollTick = new Runnable() {
        @Override public void run() {
            if (done || web == null) return;
            H.postDelayed(pollTick, POLL_MS);
            try {
                if (step == 0) {
                    web.evaluateJavascript(PROBE_STORE_SHELL, value -> {
                        if (done || step != 0) return;
                        handleHotShell(value);
                    });
                } else if (step == 1) {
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
            } catch (Throwable t) { finish(null, "脚本执行异常"); }
        }
    };

    private void handleHotShell(String raw) {
        String json = decodeJsString(raw);
        boolean ok = false;
        if (json != null && !json.isEmpty()) {
            try {
                JSONObject o = new JSONObject(json);
                if (!o.has("error") && !o.optBoolean("challenge") && o.optBoolean("ready")) {
                    String url = o.optString("url", "");
                    ok = isStoreFreeUrl(url) && isStoreFreeUrl(web.getUrl());
                }
            } catch (Exception ignored) {}
        }
        if (ok) {
            reusedShell = true;
            startScript();
        } else {
            // 页面失效、被验证页替换或已不在免费页：立刻回退到完整重载，不空等壳页超时
            loadShell();
        }
    }

    private void handleShell(String raw) {
        String json = decodeJsString(raw);
        if (json == null || json.isEmpty()) {
            if (System.currentTimeMillis() - stepStart > SHELL_TIMEOUT_MS) finishShellTimeout();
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
                    reusedShell = false;
                    try { web.loadUrl(STORE_SHELL_URL); } catch (Exception ignored) {}
                }
                return;
            }
            challengeSince = 0L;
            if (o.optBoolean("ready")) {
                startScript();
                return;
            }
        } catch (Exception ignored) {}
        if (System.currentTimeMillis() - stepStart > SHELL_TIMEOUT_MS) finishShellTimeout();
    }

    private void finishShellTimeout() {
        finish(null, "壳页加载超时（" + (SHELL_TIMEOUT_MS / 1000) + " 秒"
                + (reloaded ? "，已重载页面" : "") + "）");
    }

    private void handleBridge(String raw) {
        String json = decodeJsString(raw);
        if (json == null || json.isEmpty()) {
            if (System.currentTimeMillis() - stepStart > SCRIPT_TIMEOUT_MS) {
                finish(null, "接口脚本超时（" + (SCRIPT_TIMEOUT_MS / 1000) + " 秒）");
            }
            return;
        }
        try {
            JSONObject o = new JSONObject(json);
            boolean salesForbidden = o.optJSONArray("sales") == null && o.optString("salesErr", "").contains("403");
            boolean mobileForbidden = o.optJSONArray("mobile") == null && o.optString("mobileErr", "").contains("403");
            if (salesForbidden && mobileForbidden && !reloaded) {
                reloaded = true;
                loadShell();
                return;
            }
        } catch (Exception ignored) {}
        finish(EpicApi.parseBridge(json), null);
    }

    public void cancel() {
        done = true;
        shellReusable = false;
        H.removeCallbacksAndMessages(null);
    }

    /** 取消探测并立即用缓存回调一次，避免调用方悬空。 */
    public void cancelAndDeliver() {
        if (done) return;
        finish(null, null);
    }

    private void finish(EpicApi.BridgeResult res, String failReason) {
        if (done) return;
        done = true;
        // 只有脚本完整回传才允许下次同账号复用壳页；超时/取消/异常后旧脚本可能仍在跑，必须完整重载
        shellReusable = res != null;
        H.removeCallbacksAndMessages(null);
        List<Game> out = new ArrayList<>();
        long costSec = Math.max(0L, (System.currentTimeMillis() - startAt) / 1000L);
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
                if (!empty) {
                    Prefs.log(ctx, "接口刷新（EpicAutoClaim）：手游 " + mobile + " · 礼包/DLC " + extra
                            + " · 发行商限免 " + deal + " · 周免 CN/US 合并"
                            + (reusedShell ? " · 复用壳页" : "") + " · 用时 " + costSec + " 秒");
                }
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
                    if (failReason != null && failReason.length() > 0) {
                        Prefs.log(ctx, "接口刷新失败：" + failReason + "，已沿用 " + out.size()
                                + " 条手游/礼包/发行商缓存");
                    }
                } else {
                    Prefs.log(ctx, "接口刷新返回为空（接口暂时异常）· 用时 " + costSec
                            + " 秒，已沿用 " + out.size() + " 条手游/礼包/发行商缓存");
                }
            } else if (restored > 0) {
                Prefs.log(ctx, "接口部分异常，已补回 " + restored
                        + " 条手游/礼包/发行商缓存 · 用时 " + costSec + " 秒");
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