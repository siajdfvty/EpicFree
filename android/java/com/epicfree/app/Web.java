package com.epicfree.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** WebView 公共配置：桌面 UA、Cookie、第三方 Cookie。 */
public final class Web {
    /** 桌面 Chrome UA：用桌面版商店页面，DOM 与自动化流程最稳定 */
    public static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    public static final String LOGIN_URL =
            "https://www.epicgames.com/id/login?lang=zh-CN&noHostRedirect=true&redirectUrl=https%3A%2F%2Fstore.epicgames.com%2Fzh-CN%2Ffree-games";
    public static final String STORE_FREE_URL = "https://store.epicgames.com/zh-CN/free-games";
    public static final String STORE_FREE_URL_EN = "https://store.epicgames.com/en-US/free-games";

    private Web() {}

    @SuppressLint("SetJavaScriptEnabled")
    public static void setup(WebView wv, Context ctx) {
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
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
        try { wv.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS); } catch (Exception ignored) {}
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(wv, true);
        presetCookies();
    }

    /** 预置两个 Cookie：关掉 Cookie 横幅、跳过成人内容年龄确认（与开源领取脚本同样的做法） */
    public static void presetCookies() {
        try {
            CookieManager cm = CookieManager.getInstance();
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            String iso = f.format(new Date(System.currentTimeMillis() - 5L * 24 * 3600 * 1000));
            cm.setCookie("https://store.epicgames.com", "OptanonAlertBoxClosed=" + iso + "; path=/; domain=.epicgames.com");
            cm.setCookie("https://store.epicgames.com",
                    "HasAcceptedAgeGates=USK:9007199254740991,general:18,EPIC SUGGESTED RATING:18; path=/");
            cm.flush();
        } catch (Exception ignored) {}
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
            try { CookieManager.getInstance().flush(); } catch (Exception ignored) {}
        }
    }

    /** 简单 WebChromeClient：让 alert/confirm 不阻塞页面脚本 */
    public static class BaseChrome extends WebChromeClient {}
}