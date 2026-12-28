package com.epicfree.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Pattern;

/** WebView 公共配置：桌面 UA、Cookie、第三方 Cookie。 */
public final class Web {
    /** 桌面 Chrome UA：用桌面版商店页面，DOM 与自动化流程最稳定 */
    public static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    public static final String LOGIN_URL =
            "https://www.epicgames.com/id/login?lang=en-US&noHostRedirect=true&redirectUrl=https%3A%2F%2Fstore.epicgames.com%2Fen-US%2Ffree-games&client_id=875a3b57d3a640a6b7f9b4e883463ab4";
    public static final String STORE_FREE_URL = "https://store.epicgames.com/en-US/free-games";

    /** 用系统外部浏览器打开游戏页面；优先精确商品页，没有就按标题搜索。 */
    public static void openExternalBrowser(Context c, Game g) {
        if (c == null || g == null) return;
        String url = g.url;
        if ((url == null || url.length() == 0) && g.directUrl != null) url = g.directUrl;
        openExternalBrowser(c, url, g.title);
    }

    public static void openExternalBrowser(Context c, String url, String title) {
        if (c == null) return;
        String u = url == null ? "" : url.trim();
        if (!u.startsWith("http")) u = searchUrl(title);
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(u));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(c, "未找到可用的外部浏览器，无法打开链接", Toast.LENGTH_SHORT).show();
        }
    }

    /** Epic 商店按游戏名搜索的页面（商品页失效/跳库时兜底，保证留在商城里找游戏）。 */
    public static String searchUrl(String title) {
        try {
            String q = URLEncoder.encode(title == null ? "" : title, "UTF-8").replace("+", "%20");
            return "https://store.epicgames.com/en-US/browse?q=" + q + "&sortBy=relevancy&sortDir=DESC&count=40";
        } catch (Exception e) {
            return "https://store.epicgames.com/en-US/browse";
        }
    }

    private Web() {}

    @SuppressLint("SetJavaScriptEnabled")
    public static void setup(WebView wv, Context ctx) {
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setUserAgentString(DESKTOP_UA);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        wv.setBackgroundColor(ctx.getColor(R.color.bg));   // 跟随系统浅色 / 深色模式，避免加载时闪出白/黑底
        try { wv.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS); } catch (Exception e) { Util.warn("Web", e); }
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(wv, true);
        presetCookies();
    }

    /** 预置两个 Cookie：关掉 Cookie 横幅、跳过成人内容年龄确认（与 EpicAutoClaim 一致） */
    public static void presetCookies() {
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.setCookie("https://store.epicgames.com",
                    "OptanonAlertBoxClosed=2020-01-01T00:00:00.000Z; path=/; domain=.epicgames.com; Secure; SameSite=Lax");
            cm.setCookie("https://store.epicgames.com",
                    "HasAcceptedAgeGates=USK:9007199254740991,general:18,EPIC SUGGESTED RATING:18; path=/; domain=store.epicgames.com; Secure");
            cm.flush();
        } catch (Exception e) { Util.warn("Web", e); }
    }

    private static final Pattern HIDDEN_BLOCK_EXT = Pattern.compile(
            ".*\\.(png|jpe?g|gif|webp|avif|svg|ico|woff2?|ttf|otf|eot|css|mp4|webm|m4a|mp3|ogg|mov)$");
    private static final Pattern MEDIA_BLOCK_EXT = Pattern.compile(
            ".*\\.(woff2?|ttf|otf|eot|mp4|webm|m4a|mp3|ogg|mov)$");

    /**
     * 给「隐藏的探测 / 同步 WebView」用的轻量配置：
     * 只要 HTML、JS 和接口请求，图片 / 字体 / CSS / 音视频和统计脚本都不加载，能明显减少流量和 CPU。
     */
    /** 隐藏的探测 WebView（与 EpicAutoClaim WebFetcher 的 WebSettings 一致）。 */
    @SuppressLint("SetJavaScriptEnabled")
    public static void setupHidden(WebView wv, Context ctx) {
        setup(wv, ctx);
        try {
            WebSettings s = wv.getSettings();
            s.setJavaScriptCanOpenWindowsAutomatically(false);
            s.setSupportMultipleWindows(false);
            s.setSupportZoom(false);
            s.setBuiltInZoomControls(false);
            s.setCacheMode(WebSettings.LOAD_DEFAULT);
        } catch (Exception e) { Util.warn("Web", e); }
        try { wv.resumeTimers(); } catch (Exception e) { Util.warn("Web", e); }
    }

    private static WebResourceResponse emptyResponse() {
        return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
    }

    private static String headerIgnoreCase(Map<String, String> headers, String key) {
        if (headers == null) return "";
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && key.equalsIgnoreCase(e.getKey())) {
                return e.getValue() == null ? "" : e.getValue().toLowerCase(Locale.US);
            }
        }
        return "";
    }

    private static String urlPathLower(Uri uri) {
        if (uri == null) return "";
        String s = uri.toString().toLowerCase(Locale.US);
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        int h = s.indexOf('#');
        if (h >= 0) s = s.substring(0, h);
        return s;
    }

    /** 隐藏 WebView：拦掉图片、字体、CSS、音视频、统计脚本；主文档和 JS / 接口放行。返回 null 表示正常加载。 */
    public static WebResourceResponse blockHiddenResource(WebResourceRequest req) {
        try {
            if (req == null || req.isForMainFrame()) return null;
            Uri uri = req.getUrl();
            if (uri == null) return null;
            String dest = headerIgnoreCase(req.getRequestHeaders(), "Sec-Fetch-Dest");
            String accept = headerIgnoreCase(req.getRequestHeaders(), "Accept");
            if ("image".equals(dest) || "font".equals(dest) || "style".equals(dest)
                    || "video".equals(dest) || "audio".equals(dest)) return emptyResponse();
            if (accept.startsWith("image/") || accept.startsWith("font/")
                    || accept.startsWith("text/css") || accept.startsWith("video/") || accept.startsWith("audio/")) {
                return emptyResponse();
            }
            if (HIDDEN_BLOCK_EXT.matcher(urlPathLower(uri)).matches()) return emptyResponse();
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.US);
            if (host.endsWith("google-analytics.com") || host.endsWith("googletagmanager.com")
                    || host.endsWith("doubleclick.net") || host.endsWith("hotjar.com")
                    || host.endsWith("connect.facebook.net")) return emptyResponse();
        } catch (Throwable e) { Util.warn("Web", e); }
        return null;
    }

    /** 可见领取页：只拦字体、音视频等无用大资源，图片必须保留（图片验证码需要）。 */
    public static WebResourceResponse blockHeavyMediaResource(WebResourceRequest req) {
        try {
            if (req == null || req.isForMainFrame()) return null;
            Uri uri = req.getUrl();
            if (uri == null) return null;
            String dest = headerIgnoreCase(req.getRequestHeaders(), "Sec-Fetch-Dest");
            String accept = headerIgnoreCase(req.getRequestHeaders(), "Accept");
            if ("font".equals(dest) || "video".equals(dest) || "audio".equals(dest)) return emptyResponse();
            if (accept.startsWith("font/") || accept.startsWith("video/") || accept.startsWith("audio/")) return emptyResponse();
            if (MEDIA_BLOCK_EXT.matcher(urlPathLower(uri)).matches()) return emptyResponse();
        } catch (Throwable e) { Util.warn("Web", e); }
        return null;
    }

    /** 拦截 epic:// intent:// 等非 http 链接，避免跳到不存在的 App 里白屏 */
    public static boolean allowUrl(String u) {
        if (u == null) return false;
        return u.startsWith("http://") || u.startsWith("https://") || u.startsWith("about:");
    }

    public static class BaseClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            return uri == null || !allowUrl(uri.toString());
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {}

        @Override
        public void onPageFinished(WebView view, String url) {
            try { CookieManager.getInstance().flush(); } catch (Exception e) { Util.warn("Web", e); }
        }
    }

    /**
     * 隐藏自动化 WebView 的 WebChromeClient：
     * alert 没有决策分支，自动确认避免阻塞页面脚本；
     * confirm / prompt 可能代表二次确认或输入，不自动点过（取消并写 Logcat），避免静默替用户同意。
     */
    public static class BaseChrome extends WebChromeClient {
        @Override public boolean onJsAlert(WebView view, String url, String message, android.webkit.JsResult result) {
            try { result.confirm(); } catch (Exception e) { Util.warn("Web", e); }
            return true;
        }

        @Override public boolean onJsConfirm(WebView view, String url, String message, android.webkit.JsResult result) {
            try {
                android.util.Log.w("EpicFree-Web", "已取消 JS confirm（不自动确认）: " + message);
                result.cancel();
            } catch (Exception e) { Util.warn("Web", e); }
            return true;
        }

        @Override public boolean onJsPrompt(WebView view, String url, String message, String defaultValue, android.webkit.JsPromptResult result) {
            try {
                android.util.Log.w("EpicFree-Web", "已取消 JS prompt（不自动确认）: " + message);
                result.cancel();
            } catch (Exception e) { Util.warn("Web", e); }
            return true;
        }
    }
}