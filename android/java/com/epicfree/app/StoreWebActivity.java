package com.epicfree.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.TextView;

import org.json.JSONObject;

/** 登录 Epic / 手动打开商店免费游戏页（WebView，支持手动点「获取」）。 */
public class StoreWebActivity extends Activity {
    public static final String EXTRA_URL = "url";

    private WebView web;
    private TextView tvStatus;
    private final Handler H = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_web);
        tvStatus = findViewById(R.id.tvWebStatus);
        web = findViewById(R.id.storeWeb);
        Web.setup(web, this);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return request.getUrl() == null || !Web.allowUrl(request.getUrl().toString());
            }
            @Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
                tvStatus.setTextColor(getColor(R.color.orange));
                tvStatus.setText("加载中…");
            }
            @Override public void onPageFinished(WebView view, String url) {
                try { CookieManager.getInstance().flush(); } catch (Exception ignored) {}
                // 注入探针脚本（__epicLogin），页面的 egs-navigation 是异步水合的，所以隔一会儿多探几次
                String js = ClaimEngine.engineJs(StoreWebActivity.this);
                if (js != null && js.length() > 0) view.evaluateJavascript(js, null);
                H.removeCallbacksAndMessages(null);
                for (long d : new long[]{500, 1800, 3500, 6000}) {
                    H.postDelayed(StoreWebActivity.this::probeLogin, d);
                }
            }
        });

        findViewById(R.id.btnWebClose).setOnClickListener(v -> finish());
        findViewById(R.id.btnWebRefresh).setOnClickListener(v -> web.reload());
        findViewById(R.id.btnWebHome).setOnClickListener(v -> web.loadUrl(Web.STORE_FREE_URL));

        String url = getIntent() != null ? getIntent().getStringExtra(EXTRA_URL) : null;
        if (url == null || url.length() == 0) url = Web.LOGIN_URL;
        web.loadUrl(url);
    }

    /** 读页面上 <egs-navigation isloggedin> 判断登录状态 */
    private void probeLogin() {
        if (isFinishing() || isDestroyed()) return;
        web.evaluateJavascript(
                "(function(){try{if(!window.__epicLogin)return null;return window.__epicLogin();}catch(e){return null;}})()",
                value -> {
                    if (value == null || value.equals("null")) return;
                    try {
                        JSONObject o = new JSONObject(value);
                        String attr = o.optString("attr", "");
                        String name = o.optString("name", "");
                        String path = o.optString("path", "");
                        if ("true".equals(attr)) {
                            Prefs.onLoginSuccess(this, name);
                            String shown = name;
                            if (shown == null || shown.length() == 0) shown = Prefs.getCurrentAccountName(this);
                            tvStatus.setText("已登录" + (shown.length() > 0 ? "：" + shown : "") + "，登录状态已保存");
                            tvStatus.setTextColor(getColor(R.color.green));
                        } else if ("false".equals(attr) || path.startsWith("/id/")) {
                            Prefs.setLogin(this, false, "");
                            tvStatus.setText("未登录：请登录 Epic 账号");
                            tvStatus.setTextColor(getColor(R.color.orange));
                        }
                    } catch (Exception ignored) {}
                });
    }

    @Override public void onBackPressed() {
        if (web != null && web.canGoBack()) { web.goBack(); return; }
        super.onBackPressed();
    }

    @Override protected void onDestroy() {
        H.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}