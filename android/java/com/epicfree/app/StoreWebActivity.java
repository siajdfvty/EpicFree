package com.epicfree.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

/** 登录 Epic / 手动打开商店免费游戏页（WebView，支持手动点「获取」）。 */
public class StoreWebActivity extends Activity {
    public static final String EXTRA_URL = "url";
    /** 商品页被 Epic 重定向到「游戏库」时改打开的兜底地址（通常是商店搜索页） */
    public static final String EXTRA_FALLBACK_URL = "fallbackUrl";
    /** true = 已写回该账号的 Cookie 快照，本页只做登录态验证；验证失败会自动清 Cookie 并回到 Epic 登录页 */
    public static final String EXTRA_AUTO_LOGIN = "autoLogin";
    /** 顶部标题（例如从主页点某个游戏进来时显示游戏名） */
    public static final String EXTRA_TITLE = "title";

    private WebView web;
    private TextView tvStatus;
    private final Handler H = new Handler(Looper.getMainLooper());
    private final Runnable probeLoginRunnable = new Runnable() {
        @Override public void run() { probeLogin(); }
    };
    private static final long SIGNED_OUT_GRACE_MS = 9000L;
    private static final long AUTO_VERIFY_TIMEOUT_MS = 120000L;
    private final Runnable autoVerifyTimeoutRunnable = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed()) return;
            if (!autoVerify || confirmedLogin) return;
            // 页面可能卡在人机验证/没有新的 onPageFinished，独立计时到点兜底回退登录页
            fallbackToLogin();
        }
    };
    private boolean autoVerify = false;
    /** 本页已经确认登录成功；之后异步水合/跳转页再报 false 也不能把刚保存的登录态清掉 */
    private boolean confirmedLogin = false;
    /** 已登录状态下探测到未登录的弱信号起始时间：等页面水合完成再判定，避免瞬时 false 清掉登录态 */
    private long signedOutWeakSince = 0;
    private boolean fellBack = false;
    private String fallbackUrl = "";
    private boolean fallbackUsed = false;
    private long guardUntil = 0;
    private final long openedAt = System.currentTimeMillis();

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_web);
        BackCompat.register(this, this::handleBack);
        tvStatus = findViewById(R.id.tvWebStatus);
        String headerTitle = getIntent() != null ? getIntent().getStringExtra(EXTRA_TITLE) : null;
        if (headerTitle != null && headerTitle.length() > 0) {
            TextView tvTitle = findViewById(R.id.tvWebTitle);
            tvTitle.setText(headerTitle);
            // 长游戏名截断一行，避免把顶部按钮挤掉
            tvTitle.setMaxLines(1);
        }
        web = findViewById(R.id.storeWeb);
        Web.setup(web, this);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return request.getUrl() == null || !Web.allowUrl(request.getUrl().toString());
            }
            @Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
                signedOutWeakSince = 0;
                if (!fellBack) {
                    tvStatus.setTextColor(getColor(R.color.orange));
                    tvStatus.setText("加载中…");
                }
                guardLibraryRedirect(url);
            }
            @Override public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                super.doUpdateVisitedHistory(view, url, isReload);
                guardLibraryRedirect(url);
            }
            @Override public void onPageFinished(WebView view, String url) {
                guardLibraryRedirect(url);
                try { CookieManager.getInstance().flush(); } catch (Exception e) { Util.warn("StoreWebActivity", e); }
                // 注入探针脚本（__epicLogin），页面的 egs-navigation 是异步水合的，所以隔一会儿多探几次（最长约 12 秒）
                String js = ClaimScripts.engineJs(StoreWebActivity.this);
                if (js != null && js.length() > 0) view.evaluateJavascript(js, null);
                // 只清掉旧的登录探测任务，不要清掉「跳到库后改开搜索页」的延迟任务
                H.removeCallbacks(probeLoginRunnable);
                for (long d : new long[]{500, 1500, 3000, 5000, 8000, 12000}) {
                    H.postDelayed(probeLoginRunnable, d);
                }
            }
        });

        findViewById(R.id.btnWebClose).setOnClickListener(v -> finish());
        findViewById(R.id.btnWebRefresh).setOnClickListener(v -> web.reload());
        findViewById(R.id.btnWebHome).setOnClickListener(v -> web.loadUrl(Web.STORE_FREE_URL));

        String url = getIntent() != null ? getIntent().getStringExtra(EXTRA_URL) : null;
        String fb = getIntent() != null ? getIntent().getStringExtra(EXTRA_FALLBACK_URL) : null;
        if (fb != null && fb.length() > 0 && !fb.equals(url)) fallbackUrl = fb;
        autoVerify = getIntent() != null && getIntent().getBooleanExtra(EXTRA_AUTO_LOGIN, false);
        if (url == null || url.length() == 0) url = Web.LOGIN_URL;
        if (autoVerify) {
            tvStatus.setText("正在验证保存的登录状态…（可能需要通过人机验证，请稍候）");
            tvStatus.setTextColor(getColor(R.color.orange));
            H.removeCallbacks(autoVerifyTimeoutRunnable);
            H.postDelayed(autoVerifyTimeoutRunnable, AUTO_VERIFY_TIMEOUT_MS);
        }
        guardUntil = System.currentTimeMillis() + 15_000L;
        web.loadUrl(url);
    }

    /** Epic 有些已入库/已下架游戏的商品页会自动跳到「游戏库」，这里拦下来改开商店搜索页。只在刚打开的十几秒内生效，用户自己点去库不受影响。 */
    private void guardLibraryRedirect(String url) {
        if (fallbackUrl.length() == 0 || fallbackUsed || url == null) return;
        if (System.currentTimeMillis() > guardUntil) return;
        if (!isLibraryUrl(url)) return;
        fallbackUsed = true;
        final String target = fallbackUrl;
        H.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            tvStatus.setText("商品页跳到了 Epic 库，已改为打开商店搜索页…");
            web.loadUrl(target);
        }, 80);
    }

    private static boolean isLibraryUrl(String url) {
        try {
            Uri uri = Uri.parse(url);
            String host = uri.getHost();
            String path = uri.getPath();
            if (host == null || path == null) return false;
            if (!host.endsWith("epicgames.com")) return false;
            String p = path.toLowerCase();
            return p.equals("/library") || p.startsWith("/library/")
                    || p.contains("/library/") || p.endsWith("/library");
        } catch (Exception e) {
            return false;
        }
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
                            if (confirmedLogin) return;
                            // 自动登录验证：页面实际登录的昵称必须和切换目标一致，否则说明快照里存的是别的账号的 Cookie
                            if (autoVerify && name.length() > 0) {
                                String pendingId = Prefs.getPendingAccount(this);
                                String targetName = pendingId.length() > 0 ? Prefs.getAccountName(this, pendingId) : "";
                                if (targetName.length() > 0 && !targetName.equalsIgnoreCase(name)) {
                                    fallbackToLogin("保存的登录快照属于「" + name + "」，请重新登录「" + targetName + "」",
                                            "切换账号：保存的登录快照实际属于「" + name + "」，与目标「"
                                                    + targetName + "」不一致，已清除该账号快照并回退登录页");
                                    return;
                                }
                            }
                            signedOutWeakSince = 0;
                            confirmedLogin = true;
                            H.removeCallbacks(autoVerifyTimeoutRunnable);
                            final boolean wasAuto = autoVerify;
                            autoVerify = false;
                            Prefs.onLoginSuccess(this, name);
                            CookieStore.snapshotCurrentAccount(this);
                            String shown = name;
                            if (shown == null || shown.length() == 0) shown = Prefs.getCurrentAccountName(this);
                            tvStatus.setText("已登录" + (shown.length() > 0 ? "：" + shown : "") + "，登录状态已保存");
                            tvStatus.setTextColor(getColor(R.color.green));
                            // 切换账号的自动验证成功后自动退回主页，让用户直接看到「已登录：xxx」
                            if (wasAuto) H.postDelayed(() -> { if (!isFinishing() && !isDestroyed()) finish(); }, 1200);
                        } else if ("false".equals(attr) || path.startsWith("/id/")) {
                            if (confirmedLogin) return;
                            // 自动登录会经过 Epic 的登录/切换账号/安全验证页面，这些页面正在用 Cookie 换登录态，
                            // 不能在中途清掉快照或 Cookie；最多只提示需要手动登录，页面本身保留。
                            // 商店页可能先过 Cloudflare 人机验证（实测要 30~60 秒），给足 120 秒再判定未登录
                            if (autoVerify && System.currentTimeMillis() - openedAt < AUTO_VERIFY_TIMEOUT_MS) return;
                            if (autoVerify) { fallbackToLogin(); return; }
                            long now = System.currentTimeMillis();
                            // egs-navigation 是异步水合的：已经登录时不能凭一次 false / /id/ 立刻清登录态，
                            // 连续 9 秒都报未登录再判定（与 ClaimEngine 的 navfalse 宽限一致）。
                            if (Prefs.getLogin(this) == 1) {
                                if (signedOutWeakSince == 0) {
                                    signedOutWeakSince = now;
                                    // 不打断 onPageFinished 已排好的多次探测；再补一次宽限期结束后的确认探针
                                    H.postDelayed(probeLoginRunnable, SIGNED_OUT_GRACE_MS + 500L);
                                    return;
                                }
                                if (now - signedOutWeakSince < SIGNED_OUT_GRACE_MS) return;
                            }
                            Prefs.setLogin(this, false, "");
                            signedOutWeakSince = 0;
                            autoVerify = false;
                            if (!fellBack) {
                                tvStatus.setText("未登录：请在页面登录 Epic 账号");
                                tvStatus.setTextColor(getColor(R.color.orange));
                            }
                        }
                    } catch (Exception e) { Util.warn("StoreWebActivity", e); }
                });
    }

    @Override public void onBackPressed() {
        handleBack();
    }

    private void handleBack() {
        if (web != null && web.canGoBack()) { web.goBack(); return; }
        finish();
    }

    /** Cookie 快照恢复后没通过登录态验证：清掉无效 Cookie，回退到 Epic 登录页让用户手动登录 */
    private void fallbackToLogin() {
        fallbackToLogin("自动登录未生效（会话已过期），请在下方重新登录",
                "切换账号：保存的登录状态已失效，回退到 Epic 登录页");
    }

    private void fallbackToLogin(String statusText, String logLine) {
        fellBack = true;
        autoVerify = false;
        H.removeCallbacks(autoVerifyTimeoutRunnable);
        H.removeCallbacks(probeLoginRunnable);
        String target = Prefs.getPendingAccount(this);
        if (target != null && target.length() > 0) Prefs.setCookieSnapshot(this, target, "");   // 会话已过期，清掉避免下次再试
        if (logLine != null && logLine.length() > 0) Prefs.log(this, logLine);
        tvStatus.setText(statusText);
        tvStatus.setTextColor(getColor(R.color.orange));
        try { Toast.makeText(this, statusText, Toast.LENGTH_LONG).show(); } catch (Exception e) { Util.warn("StoreWebActivity", e); }
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.removeAllCookies(success -> runOnUiThread(() -> {
                try { cm.flush(); } catch (Exception e) { Util.warn("StoreWebActivity", e); }
                Web.presetCookies();
                if (!isFinishing() && !isDestroyed()) web.loadUrl(Web.LOGIN_URL);
            }));
        } catch (Exception e) {
            try { web.loadUrl(Web.LOGIN_URL); } catch (Exception ex) { Util.warn("StoreWebActivity", ex); }
        }
    }

    @Override protected void onDestroy() {
        H.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}