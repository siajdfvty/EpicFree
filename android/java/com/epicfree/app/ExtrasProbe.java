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
import java.util.List;

/**
 * 用隐藏 WebView 在 store.epicgames.com 页面里同源 fetch：
 *   1) 安卓手游每周喜加一（egs-platform-service discover 接口）
 *   2) 其他限免礼包（storefrontDiscover 的 brandedList）
 * 结果解析成 Game（kind=mobile / extra）；某一类获取失败时沿用缓存里对应类别的数据。
 */
public final class ExtrasProbe {
    public interface Callback { void onResult(List<Game> extraGames); }

    private static final long TIMEOUT_MS = 22_000L;
    private static String sProbeJs;

    private final Context ctx;
    private final WebView web;
    private final Callback cb;
    private final Handler H = new Handler(Looper.getMainLooper());
    private boolean done = false;
    private long startAt = 0;
    private int polls = 0;

    private final Runnable timeout = new Runnable() {
        @Override public void run() { finish(null); }
    };

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (done) return;
            try {
                web.evaluateJavascript(
                        "(function(){try{return window.__efProbe?JSON.stringify(window.__efProbe):null}catch(e){return null}})()",
                        value -> {
                            if (done) return;
                            String inner = decodeJsString(value);
                            if (inner != null) {
                                try {
                                    JSONObject o = new JSONObject(inner);
                                    if (o.optBoolean("done", false)) { finish(o); return; }
                                } catch (Exception ignored) {}
                            }
                            polls++;
                            if (System.currentTimeMillis() - startAt > TIMEOUT_MS || polls > 26) { finish(null); return; }
                            H.postDelayed(tick, 850);
                        });
            } catch (Throwable t) { finish(null); }
        }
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
            sProbeJs = new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) { sProbeJs = ""; }
        return sProbeJs;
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
        H.postDelayed(timeout, TIMEOUT_MS + 1000);
        try {
            Web.setup(web, ctx);
            try { web.resumeTimers(); } catch (Exception ignored) {}
            web.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    return request.getUrl() == null || !Web.allowUrl(request.getUrl().toString());
                }
                @Override public void onPageFinished(WebView view, String url) {
                    if (done) return;
                    if (url == null || !url.contains("store.epicgames.com")) return;
                    try { view.evaluateJavascript(probeJs(ctx), null); } catch (Throwable ignored) {}
                    H.removeCallbacks(tick);
                    H.postDelayed(() -> {
                        if (done) return;
                        try {
                            web.evaluateJavascript(
                                    "(function(){try{return window.__efProbeStart?window.__efProbeStart():null}catch(e){return null}})()",
                                    null);
                        } catch (Throwable ignored) {}
                    }, 300);
                    H.postDelayed(tick, 1700);
                }
            });
            web.setWebChromeClient(new Web.BaseChrome());
            web.loadUrl(Web.STORE_FREE_URL);
        } catch (Throwable t) { finish(null); }
    }

    public void cancel() {
        done = true;
        H.removeCallbacksAndMessages(null);
    }

    private void finish(JSONObject o) {
        if (done) return;
        done = true;
        H.removeCallbacksAndMessages(null);
        List<Game> out = new ArrayList<>();
        try {
            List<Game> cached = cachedExtraGames(ctx);
            boolean okMobile = o != null && o.optBoolean("mobileOk", false);
            boolean okExtras = o != null && o.optBoolean("extrasOk", false);
            long now = System.currentTimeMillis();

            if (okMobile) {
                JSONArray a = o.optJSONArray("mobile");
                if (a != null) for (int i = 0; i < a.length(); i++) {
                    JSONObject x = a.optJSONObject(i);
                    if (x == null) continue;
                    String id = x.optString("id", ""), slug = x.optString("slug", "");
                    if (id.length() == 0 || slug.length() == 0) continue;
                    long end = x.optLong("end", 0);
                    if (end > 0 && end <= now) continue;   // 已结束的不展示
                    Game g = new Game();
                    g.id = id;
                    g.kind = "mobile";
                    g.platform = "android";
                    g.title = x.optString("title", id);
                    g.slug = slug;
                    g.url = x.optString("url", "https://store.epicgames.com/zh-CN/p/" + slug);
                    g.directUrl = x.optString("direct", "");
                    g.image = x.optString("img", "");
                    g.originalPrice = x.optDouble("price", 0);
                    g.currency = x.optString("cur", "CNY");
                    g.endMs = end > now ? end : now + 7L * 24 * 3600 * 1000;
                    g.startMs = Math.max(0, g.endMs - 7L * 24 * 3600 * 1000);
                    g.upcoming = false;
                    out.add(g);
                }
            } else {
                for (Game g : cached) if ("mobile".equals(g.kind)) out.add(g);
            }

            if (okExtras) {
                JSONArray a = o.optJSONArray("extras");
                if (a != null) for (int i = 0; i < a.length(); i++) {
                    JSONObject x = a.optJSONObject(i);
                    if (x == null) continue;
                    String id = x.optString("id", ""), slug = x.optString("slug", "");
                    if (id.length() == 0 || slug.length() == 0) continue;
                    Game g = new Game();
                    g.id = id;
                    g.kind = "extra";
                    g.title = x.optString("title", id);
                    g.slug = slug;
                    g.url = "https://store.epicgames.com/zh-CN/p/" + slug;
                    g.image = x.optString("img", "");
                    g.regionBlocked = x.optBoolean("blocked", false);
                    long eff = x.optLong("eff", 0);
                    g.startMs = eff > 0 ? eff : now;
                    g.endMs = 0;
                    g.upcoming = false;
                    out.add(g);
                }
            } else {
                for (Game g : cached) if ("extra".equals(g.kind)) out.add(g);
            }
        } catch (Throwable ignored) {}
        cb.onResult(out);
    }

    /** evaluateJavascript 返回的是「JSON 字符串字面量」，解回普通字符串。 */
    private static String decodeJsString(String value) {
        if (value == null || value.equals("null") || value.length() == 0) return null;
        try { return new JSONArray("[" + value + "]").getString(0); }
        catch (Exception e) { return null; }
    }
}