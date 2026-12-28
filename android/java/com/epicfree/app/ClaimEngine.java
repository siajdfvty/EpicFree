package com.epicfree.app;

import android.content.Context;
import android.graphics.Bitmap;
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
 * 领取引擎：驱动一个 WebView 逐个打开免费游戏商品页，注入 assets/epic_engine.js，
 * 每 ~0.7 秒调一次 window.__epicTick(状态) 并按返回事件推进 / 记录结果。
 *
 * 状态机放在 Java 侧（可跨页面刷新保持），页面里的 __epicTick 只做「看一眼 DOM、至多做一个动作」。
 */
public class ClaimEngine {
    public interface Listener {
        void onLog(String line);
        void onProgress(String text);
        void onGameUpdate(Game g);
        /** kind: captcha / gate / securityCheck */
        void onUserAction(String kind, String msg);
        /** 验证已通过 / 已不再需要人工操作，收起页面上的黄色提示 */
        void onUserActionCleared();
        /** 当前这一项出错 / 卡住，且开启了「出错停下等手动」，自动流程停在这一项等用户处理（手动接管 / 跳过下一项） */
        void onHold(Game g, String text);
        void onFinished(String summary, int claimed, int existed, int failed);
    }

    private static final long TICK_MS = 900;
    private static final long TICK_IDLE_MS = 1100;             // 页面空闲等待时降低轮询频率，减少 WebView CPU 占用
    private static final long TICK_LOADING_MS = 1000;
    private static final long TICK_ACTIVE_MS = 650;            // 刚点过按钮 / 正在验证时加快反馈
    private static final long BASE_DEADLINE_MS = 180_000;      // 单个游戏基础时限
    private static final long EXTEND_ON_CLICK_MS = 120_000;    // 每次点击后延长
    private static final long LOAD_TIMEOUT_MS = 45_000;        // 页面加载时限
    private static final long PAID_GRACE_MS = 25_000;          // 结算显示付费按钮超过这么久才判定为付费
    private static final long STUCK_REFRESH_MS = 20_000;       // 页面停留在「等待按钮/加载中」超过这么久就自动刷新
    private static final int MAX_AUTO_REFRESH = 2;             // 单项最多自动刷新次数

    private static String sEngineJs;

    private final Context ctx;
    private final WebView wv;
    private final Listener listener;
    private final Handler H = new Handler(Looper.getMainLooper());
    private final List<Game> queue;
    private final long userWaitLimitMs;

    private boolean running = false;
    private boolean gameOver = false;
    private boolean paused = false;        // 用户手动接管：暂停自动 tick，页面交给用户点
    private boolean holding = false;       // 某一项出错 / 超时后停下等用户处理
    private boolean holdOnError = false;   // true = 单项失败不自动跳过，等用户手动处理或点「继续自动」
    private int idx = -1;
    private int nClaimed = 0, nExisted = 0, nFailed = 0, nSkipped = 0;

    private JSONObject state = new JSONObject();
    private long deadline = 0;
    private long pageStartAt = 0;
    private boolean pageLoading = false;
    private boolean tickPosted = false;
    private int pageLoads = 0;
    private int loadRetries = 0;
    private long paidSince = 0;
    private long userSince = 0;
    private long orderStuckSince = 0;    // 安卓手游直接下单页：点过「添加到库」后一直没确认的起始时间
    private String lastUserKind = null;
    private String lastNote = "";
    private long lastNoteAt = 0;
    private String stuckNote = "";       // 当前卡在哪种等待状态（nobtn/loading/...）
    private long stuckSince = 0;
    private int autoReloads = 0;         // 当前这一项已经自动刷新过的次数
    private String currentUrl = "";
    private boolean waitingTickResult = false; // evaluateJavascript 已发出、等待页面脚本回包
    private long tickSentAt = 0;
    private int pageSeq = 0;              // 页面运行时序号：刷新/切项后丢弃上一页迟到的 evaluateJavascript 回调
    private long signedOutWeakSince = 0;  // 商品页导航栏暂时显示未登录（新账号 / 会话水合中）的起始时间

    private final Runnable tickerRunnable = new Runnable() {
        @Override public void run() {
            tickPosted = false;
            if (paused || holding) return;
            tick();
        }
    };

    /** 独立看门狗：不依赖页面 JS 回调，页面脚本 12 秒无响应时刷新当前页，避免永久卡在“正在打开页面”。 */
    private final Runnable watchdogRunnable = new Runnable() {
        @Override public void run() {
            if (!running) return;
            try {
                if (!paused && !holding && !gameOver && !pageLoading && waitingTickResult
                        && System.currentTimeMillis() - tickSentAt > 12_000L) {
                    waitingTickResult = false;
                    listener.onLog("页面脚本 12 秒没有响应，准备刷新当前页面…");
                    if (autoReloads < MAX_AUTO_REFRESH) {
                        autoRefreshStuck("页面脚本无响应");
                    } else {
                        finishGame("timeout", "页面脚本长时间无响应");
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (running) H.postDelayed(this, 3000);
            }
        }
    };

    public ClaimEngine(Context ctx, WebView wv, List<Game> games, Listener l, long userWaitLimitMs) {
        this.ctx = ctx.getApplicationContext();
        this.wv = wv;
        this.queue = new ArrayList<>(games);
        this.listener = l;
        this.userWaitLimitMs = userWaitLimitMs;
        engineJs(this.ctx);
        Web.setup(wv, this.ctx);
        wv.setWebChromeClient(new Web.BaseChrome());
        wv.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return request.getUrl() == null || !Web.allowUrl(request.getUrl().toString());
            }

            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                // 领取页可见：只拦字体/音视频等无用大资源，图片放行（图片验证码需要）
                return Web.blockHeavyMediaResource(request);
            }

            @Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
                if (!running) return;
                pageLoading = true;
                pageStartAt = System.currentTimeMillis();
            }

            @Override public void onPageFinished(WebView view, String url) {
                if (!running) return;
                pageLoading = false;
                pageLoads++;
                try { android.webkit.CookieManager.getInstance().flush(); } catch (Exception ignored) {}
                // 新页面：重新注入引擎脚本，等 React 水合后再 tick
                H.postDelayed(new Runnable() { @Override public void run() { injectEngine(); } }, 1200);
            }
        });
    }

    private static String loadAsset(Context c, String name) {
        try {
            InputStream in = c.getAssets().open(name);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    public static synchronized String engineJs(Context c) {
        if (sEngineJs == null) sEngineJs = loadAsset(c.getApplicationContext(), "epic_engine.js");
        return sEngineJs;
    }

    public List<Game> getQueue() { return queue; }

    public boolean isRunning() { return running; }

    public void start() {
        if (running) return;
        running = true;
        nClaimed = 0; nExisted = 0; nFailed = 0; nSkipped = 0;
        idx = -1;
        waitingTickResult = false;
        H.removeCallbacks(watchdogRunnable);
        H.postDelayed(watchdogRunnable, 3000);
        try { wv.resumeTimers(); } catch (Exception ignored) {}
        nextGame();
    }

    public void stop() {
        running = false;
        gameOver = true;
        paused = false;
        holding = false;
        H.removeCallbacksAndMessages(null);
        tickPosted = false;
        waitingTickResult = false;
        try { wv.stopLoading(); } catch (Exception ignored) {}
    }

    public void setHoldOnError(boolean v) { holdOnError = v; }
    public boolean isPaused() { return paused; }
    public boolean isHolding() { return holding; }

    /** 手动接管：暂停自动操作，网页交给用户自己点。 */
    public void pause() {
        if (!running || paused || holding) return;
        paused = true;
        H.removeCallbacks(tickerRunnable);
        tickPosted = false;
    }

    /** 手动接管结束后继续自动领取（当前项）。 */
    public void resume() {
        if (!running || !paused) return;
        paused = false;
        scheduleTick(600);
    }

    /** 某一项出错停下后，用户处理完 / 选择跳过：继续自动领取下一项。 */
    public void continueAfterHold() {
        if (!running || !holding) return;
        holding = false;
        nextGame();
    }

    private void injectEngine() {
        if (!running) return;
        if (sEngineJs != null && sEngineJs.length() > 0) {
            wv.evaluateJavascript(sEngineJs, null);
        }
        if (!tickPosted) scheduleTick(300);
    }

    private void scheduleTick(long delay) {
        if (!running || paused || holding) return;
        tickPosted = true;
        H.removeCallbacks(tickerRunnable);
        H.postDelayed(tickerRunnable, delay);
    }

    private void nextGame() {
        if (!running) return;
        Game g;
        while (true) {
            idx++;
            if (idx >= queue.size()) { finishAll(); return; }
            g = queue.get(idx);
            // 已知当前账号所在地区不可领的礼包：不开页面，直接跳过
            if ("extra".equals(g.kind) && g.regionBlocked) {
                g.status = "skipped";
                g.statusText = "当前账号所在地区不可领，已跳过";
                Prefs.setGameResult(ctx, g.id, g.title, "skipped", g.statusText);
                Prefs.setSkipped(ctx, g.id, true);   // 跳过项自动切到「不领取」，下次不再被选中重试
                nSkipped++;
                listener.onGameUpdate(g);
                listener.onLog("⏭ 跳过：「" + g.title + "」（当前账号所在地区不可领，已设为不领取）");
                continue;
            }
            break;
        }
        gameOver = false;
        paused = false;
        holding = false;
        state = new JSONObject();
        boolean direct = "mobile".equals(g.kind) && g.directUrl != null && g.directUrl.length() > 0;
        try {
            state.put("clicked", new JSONObject());
            state.put("ownedAtGet", -1);
            state.put("direct", direct);
        } catch (Exception ignored) {}
        long limit = "extra".equals(g.kind) ? 75_000L : ("mobile".equals(g.kind) ? 120_000L : BASE_DEADLINE_MS);
        deadline = System.currentTimeMillis() + limit;
        paidSince = 0; userSince = 0; orderStuckSince = 0; lastUserKind = null; lastNote = ""; lastNoteAt = 0;
        pageLoads = 0; loadRetries = 0;
        stuckNote = ""; stuckSince = 0; autoReloads = 0;
        waitingTickResult = false; tickSentAt = 0; pageSeq++;
        signedOutWeakSince = 0;
        currentUrl = direct ? g.directUrl : g.url;
        g.status = "running";
        g.statusText = "正在打开页面…";
        listener.onGameUpdate(g);
        listener.onUserActionCleared();
        listener.onProgress("正在打开：" + g.title);
        listener.onLog("▶ 开始处理：" + g.title + kindTag(g));
        pageLoading = true;
        pageStartAt = System.currentTimeMillis();
        wv.loadUrl(currentUrl);
        scheduleTick(900);
    }

    /**
     * 手动刷新当前页面：重新加载当前商品/结算页并重新识别（保留当前这一项，不跳到下一项）。
     * 如果正处于「手动接管」或「出错停住」状态，刷新后会自动继续处理当前项。
     */
    public void refreshCurrent() {
        if (!running || (gameOver && !holding)) return;
        paused = false;
        holding = false;
        long now = System.currentTimeMillis();
        resetPageRuntime(now);
        autoReloads = 0;
        deadline = Math.max(deadline, now + 80_000);
        Game g = queue.get(idx);
        g.status = "running";
        g.statusText = "正在刷新页面…";
        listener.onGameUpdate(g);
        listener.onLog("🔄 手动刷新当前页面（" + g.title + "）");
        listener.onProgress("正在刷新页面：" + g.title);
        listener.onUserActionCleared();
        reloadPage();
    }

    /** 页面卡在等待状态时的自动刷新（最多 MAX_AUTO_REFRESH 次）。 */
    private void autoRefreshStuck(String noteDesc) {
        if (!running || gameOver) return;
        long now = System.currentTimeMillis();
        autoReloads++;
        resetPageRuntime(now);
        deadline = Math.max(deadline, now + 35_000);
        Game g = queue.get(idx);
        g.status = "running";
        g.statusText = "页面卡住，自动刷新中…";
        listener.onGameUpdate(g);
        listener.onLog("页面卡在「" + noteDesc + "」超过 " + (STUCK_REFRESH_MS / 1000) + " 秒，自动刷新重试（"
                + autoReloads + "/" + MAX_AUTO_REFRESH + "）");
        listener.onProgress("页面卡住，自动刷新重试（" + autoReloads + "/" + MAX_AUTO_REFRESH + "）：" + g.title);
        reloadPage();
    }

    private void resetPageRuntime(long now) {
        paused = false;
        holding = false;
        gameOver = false;
        paidSince = 0; userSince = 0; orderStuckSince = 0;
        lastUserKind = null; lastNote = ""; lastNoteAt = 0;
        stuckNote = ""; stuckSince = 0;
        waitingTickResult = false; tickSentAt = 0; pageSeq++;
        loadRetries = 0; pageLoads = 0;
        signedOutWeakSince = 0;
        pageLoading = true;
        pageStartAt = now;
        boolean direct = idx >= 0 && idx < queue.size()
                && "mobile".equals(queue.get(idx).kind)
                && queue.get(idx).directUrl != null && queue.get(idx).directUrl.length() > 0;
        state = new JSONObject();
        try {
            state.put("clicked", new JSONObject());
            state.put("ownedAtGet", -1);
            state.put("direct", direct);
        } catch (Exception ignored) {}
    }

    private void reloadPage() {
        try { wv.stopLoading(); } catch (Exception ignored) {}
        String url = currentUrl;
        if (url == null || url.length() == 0) {
            try { url = wv.getUrl(); } catch (Exception ignored) {}
        }
        if (url != null && url.length() > 0) wv.loadUrl(url);
        else { try { wv.reload(); } catch (Exception ignored) {} }
        scheduleTick(1200);
    }

    private static String kindTag(Game g) {
        if ("mobile".equals(g.kind)) return "（安卓手游）";
        if ("extra".equals(g.kind)) return "（其他限免）";
        if ("deal".equals(g.kind)) return "（发行商限免）";
        return "";
    }

    private void tick() {
        if (!running || gameOver || paused || holding) return;
        long now = System.currentTimeMillis();
        if (pageLoading) {
            if (now - pageStartAt > LOAD_TIMEOUT_MS) {
                Game g = queue.get(idx);
                if (loadRetries < 1) {
                    loadRetries++;
                    listener.onLog("页面加载超时，重试一次…");
                    pageStartAt = now;
                    pageLoads = 0;
                    boolean directRetry = "mobile".equals(g.kind) && g.directUrl != null && g.directUrl.length() > 0;
                    currentUrl = directRetry ? g.directUrl : g.url;
                    wv.loadUrl(currentUrl);
                } else {
                    finishGame("error", "页面加载超时（网络不通或 Epic 打不开）");
                    return;
                }
            }
            scheduleTick(TICK_LOADING_MS);
            return;
        }
        if (now > deadline) {
            finishGame("timeout", "超时，未完成（可能卡在验证或页面改版）");
            return;
        }
        String js = "(function(){try{if(!window.__epicTick)return {e:'noengine'};return window.__epicTick("
                + state.toString() + ");}catch(e){return {e:'jserror',msg:String(e&&e.message||e)};}})()";
        final int seq = pageSeq;
        waitingTickResult = true;
        tickSentAt = now;
        wv.evaluateJavascript(js, new android.webkit.ValueCallback<String>() {
            @Override public void onReceiveValue(String value) {
                if (seq != pageSeq) return;   // 页面已刷新/切项，丢弃旧回调
                onTickResult(value);
            }
        });
    }

    private void onTickResult(String value) {
        waitingTickResult = false;
        if (!running || gameOver || paused || holding) return;
        if (value == null || value.equals("null") || value.length() == 0) { scheduleTick(TICK_LOADING_MS); return; }
        JSONObject r;
        try {
            String v = value;
            if (v.startsWith("\"")) v = new JSONArray("[" + v + "]").getString(0);
            r = new JSONObject(v);
        } catch (Exception e) {
            scheduleTick(TICK_LOADING_MS);
            return;
        }
        JSONObject ns = r.optJSONObject("s");
        if (ns != null) state = ns;

        String e = r.optString("e", "idle");
        long now = System.currentTimeMillis();
        Game g = queue.get(idx);

        if ("clickedGet".equals(e)) {
            listener.onLog("已点击「" + r.optString("label", "Get") + "」，等待结算窗口…");
            Prefs.onLoginSuccess(ctx, "");
            CookieStore.snapshotCurrentAccount(ctx);
            g.statusText = "已点「获取」，等待结算…";
            listener.onGameUpdate(g);
            deadline = Math.max(deadline, now + EXTEND_ON_CLICK_MS);
        } else if ("carterror".equals(e)) {
            finishGame("failed", "Epic 购物车异常（「购物车遇到了问题」）：请打开商店 → 购物车清空过期商品后再试");
            return;
        } else if ("clickedOrder".equals(e)) {
            boolean retry = r.optBoolean("retry", false);
            String label = r.optString("label", "Add to library");
            listener.onLog((retry ? "重试点击「" : "已点击「") + label + "」，等待订单确认…");
            g.statusText = "已点「" + label + "」，等待确认…";
            listener.onGameUpdate(g);
            deadline = Math.max(deadline, now + EXTEND_ON_CLICK_MS);
        } else if ("clickedConsent".equals(e)) {
            listener.onLog("已点击「I Accept」");
        } else if ("clicked".equals(e)) {
            listener.onLog("处理弹窗：" + whatText(r.optString("what")));
            deadline = Math.max(deadline, now + 60_000);
        } else if ("retryGet".equals(e)) {
            listener.onLog("「获取」那一下似乎没生效，重试一次");
        } else if ("done".equals(e)) {
            Prefs.onLoginSuccess(ctx, "");
            CookieStore.snapshotCurrentAccount(ctx);
            finishGame("claimed", "已领取成功");
            return;
        } else if ("owned".equals(e)) {
            Prefs.onLoginSuccess(ctx, "");
            CookieStore.snapshotCurrentAccount(ctx);
            finishGame("existed", "已在库中，无需领取");
            return;
        } else if ("signedout".equals(e)) {
            String why = r.optString("why", "");
            // 新注册账号的商品页首屏可能先显示 isloggedin=false，等页面脚本水合完成后会变成 true。
            // 这种弱信号先等一会儿再判断，避免刚切号/新账号被误判成登录失效。
            if ("navfalse".equals(why)) {
                if (signedOutWeakSince == 0) signedOutWeakSince = now;
                if (now - signedOutWeakSince < 9000L) {
                    scheduleTick(1000);
                    return;
                }
            }
            try {
                String dbgUrl = wv.getUrl();
                String dbgTitle = wv.getTitle();
                String ck = android.webkit.CookieManager.getInstance().getCookie("https://store.epicgames.com");
                java.util.TreeSet<String> names = new java.util.TreeSet<>();
                if (ck != null) {
                    for (String part : ck.split(";")) {
                        int eq = part.indexOf('=');
                        if (eq > 0) names.add(part.substring(0, eq).trim());
                    }
                }
                Prefs.log(ctx, "DEBUG signedout url=" + dbgUrl + " title=" + dbgTitle + " why=" + why + " cookies=" + names);
            } catch (Throwable ignored) {}
            Prefs.setLogin(ctx, false, "");
            finishGame("signedout", "未登录或登录已过期");
            abort("登录已失效，请重新登录 Epic 账号");
            return;
        } else if ("unavailable".equals(e)) {
            finishGame("skipped", "当前地区/平台不可用，已跳过");
            return;
        } else if ("needbase".equals(e)) {
            finishGame("skipped", "需要基础游戏，已跳过");
            return;
        } else if ("pageerror".equals(e)) {
            finishGame("pageerror", "Epic 提示内容暂时不可用，稍后会重试");
            return;
        } else if ("notfound".equals(e)) {
            finishGame("notfound", "未找到商品页面");
            return;
        } else if ("priced".equals(e)) {
            finishGame("notfree", "该游戏当前不是免费状态");
            return;
        } else if ("notfree".equals(e)) {
            finishGame("notfree", "结算金额不是 0（" + r.optString("msg") + "），已停止下单");
            return;
        } else if ("refused".equals(e)) {
            finishGame("refused", "结算按钮变成了付费按钮（" + r.optString("msg") + "），已停止");
            return;
        } else if ("user".equals(e)) {
            handleUser(r.optString("k"), r.optString("msg"), now, r);
            if (gameOver) return;
        } else if ("jserror".equals(e)) {
            listener.onLog("页面脚本异常：" + r.optString("msg"));
        } else if ("noengine".equals(e)) {
            injectEngine();
            return;
        } else {
            handleIdle(r, now);
            if (gameOver) return;
            if (tickPosted) return;   // handleIdle 已触发自动刷新，沿用刷新后的延迟
        }
        long delay = TICK_IDLE_MS;
        if ("clickedGet".equals(e) || "clickedOrder".equals(e) || "clickedConsent".equals(e)
                || "clicked".equals(e) || "retryGet".equals(e) || "user".equals(e) || "jserror".equals(e)) {
            delay = TICK_ACTIVE_MS;
        } else if ("post".equals(r.optString("note", "")) || "ordered-wait".equals(r.optString("note", ""))
                || "freebtn-gone".equals(r.optString("note", "")) || r.optString("note", "").startsWith("paidlabel")) {
            delay = TICK_LOADING_MS;
        }
        scheduleTick(delay);
    }

    private void handleUser(String kind, String msg, long now, JSONObject r) {
        boolean isNew = lastUserKind == null;
        lastUserKind = kind == null ? "" : kind;
        if (isNew) {
            userSince = now;
            String text;
            if ("captcha".equals(kind)) text = "出现人机验证：请在下方浏览器页面里手动完成验证（完成前不会点击任何按钮）";
            else if ("gate".equals(kind)) text = "Epic 要求先在页面上确认（年龄/内容提示）：请在页面里点「继续 / Continue」";
            else text = "出现安全验证：请在下方浏览器页面里手动完成验证（完成前不会点击任何按钮）";
            listener.onLog("⚠ " + text);
            listener.onUserAction(kind, text);
        }
        if (now - userSince > userWaitLimitMs) {
            finishGame("needuser", "需要人工验证，自动流程未能完成");
            abort("需要人工验证：请打开 App 在网页里完成验证");
        }
    }

    private void handleIdle(JSONObject r, long now) {
        if (userSince > 0) {
            userSince = 0;
            lastUserKind = null;
            listener.onLog("验证已通过，继续自动领取");
            listener.onUserActionCleared();
            deadline = Math.max(deadline, now + 60_000);
        }
        String note = r.optString("note", "");
        // 安卓手游直接下单页：点过「添加到库」后，页面黑屏/卡在等待结算弹窗超过 12 秒就跳过等待
        // （结束后会统一同步 Epic 库确认是否已入库，避免一直卡住不动）
        Game g = (idx >= 0 && idx < queue.size()) ? queue.get(idx) : null;
        if (g != null && "mobile".equals(g.kind) && g.directUrl != null && g.directUrl.length() > 0) {
            boolean ordered = false;
            try {
                JSONObject c = state.optJSONObject("clicked");
                ordered = c != null && c.optLong("order", 0) > 0;
            } catch (Exception ignored) {}
            if (ordered) {
                boolean stuck = ("post".equals(note) && r.optInt("frames", -1) == 0 && r.optInt("dialogs", -1) == 0)
                        || "ordered-wait".equals(note);
                if (stuck) {
                    if (orderStuckSince == 0) orderStuckSince = now;
                    else if (now - orderStuckSince > 12_000) {
                        listener.onLog("安卓手游已提交订单，但页面一直卡在等待确认，跳过等待（结束后同步 Epic 库确认）");
                        finishGame("claimed", "已提交领取（页面卡住，已跳过等待）");
                        return;
                    }
                } else {
                    orderStuckSince = 0;
                }
            }
        }
        boolean paid = r.optBoolean("paid", false) || note.startsWith("paidlabel");
        if (paid) {
            if (paidSince == 0) paidSince = now;
            else if (now - paidSince > PAID_GRACE_MS) {
                finishGame("notfree", "结算显示为付费订单，已停止");
                return;
            }
        } else {
            paidSince = 0;
        }
        if (!note.equals(lastNote) || now - lastNoteAt > 15_000) {
            lastNote = note;
            lastNoteAt = now;
            String d = describeIdle(r, note);
            if (d != null) listener.onLog(d);
        }

        // 长时间卡在「等待购买按钮 / 页面加载中 / 按钮暂时不可用」：自动刷新当前页面重试
        if (isStuckRefreshable(r, note)) {
            if (!note.equals(stuckNote)) {
                stuckNote = note;
                stuckSince = now;
            } else if (now - stuckSince >= STUCK_REFRESH_MS) {
                if (autoReloads < MAX_AUTO_REFRESH) {
                    String d = describeIdle(r, note);
                    autoRefreshStuck(d != null ? d : "等待页面响应");
                    return;
                }
                // 自动刷新次数已用完仍卡住：直接判定超时，不再空等剩余时限
                listener.onLog("页面卡在「" + describeIdleOrFallback(r, note) + "」，已自动刷新 "
                        + MAX_AUTO_REFRESH + " 次仍失败，判定超时（可稍后手动领取）");
                finishGame("timeout", "页面卡住，自动刷新 " + MAX_AUTO_REFRESH
                        + " 次仍超时（可稍后手动领取）");
                return;
            }
        } else {
            stuckNote = "";
            stuckSince = 0;
        }
    }

    /** 哪些等待状态属于「页面卡住、刷新一下可能恢复」；验证码、结算确认、付费判断不在这里刷新。 */
    private boolean isStuckRefreshable(JSONObject r, String note) {
        if (userSince > 0) return false;
        if ("nobtn".equals(note) || "loading".equals(note) || "gate-loading".equals(note) || "freebtn-gone".equals(note)) return true;
        if (note != null && note.startsWith("btn:")) return true;
        // 点过「获取」后既没有弹窗也没有 iframe 的短暂空白交给 retryGet 处理；这里只兜底页面根本没响应的情况。
        // 安卓手游直接下单页没有「获取」按钮，C.get 在进入页面时就会被置上；只要还没点下单，空白/卡住也允许自动刷新。
        if ("post".equals(note) && r != null && r.optInt("dialogs", 0) == 0 && r.optInt("frames", 0) == 0) {
            long getAt = 0, orderAt = 0;
            try {
                JSONObject c = state.optJSONObject("clicked");
                if (c != null) {
                    getAt = c.optLong("get", 0);
                    orderAt = c.optLong("order", 0);
                }
            } catch (Exception ignored) {}
            if (getAt == 0) return true;
            return state.optBoolean("direct", false) && orderAt == 0;
        }
        return false;
    }

    private String describeIdleOrFallback(JSONObject r, String note) {
        String d = describeIdle(r, note);
        return d != null ? d : "等待页面响应";
    }

    private String describeIdle(JSONObject r, String note) {
        if (note.equals("nobtn")) return "等待购买按钮出现…";
        if (note.equals("loading")) return "页面还在加载…";
        if (note.equals("gate-loading")) return "等待 Epic 的页面确认框…";
        if (note.equals("gate-clicked")) return "已点「继续」，等待页面刷新…";
        if (note.equals("ordered-wait")) return "订单提交中，等待 Epic 确认…";
        if (note.equals("freebtn-gone")) return "结算按钮暂时不可用，等待…";
        if (note.equals("post")) return "等待结算弹窗…（对话框 " + r.optInt("dialogs", 0) + " / iframe " + r.optInt("frames", 0) + "）";
        if (note.startsWith("paidlabel:")) return "结算按钮显示为「" + note.substring(10) + "」，等待免费价…";
        if (note.startsWith("btn:")) return "购买按钮文案：" + note.substring(4) + "（等待变成可领取状态）";
        return null;
    }

    private String whatText(String what) {
        if ("gateContinue".equals(what)) return "继续（年龄 / 内容确认）";
        if ("deviceNotSupported".equals(what)) return "设备不受支持提示 → 继续";
        if ("yesBuyNow".equals(what)) return "确认仍要购买（包含已有内容）";
        if ("eula".equals(what)) return "同意最终用户许可协议";
        return what;
    }

    private void finishGame(String status, String text) {
        if (gameOver) return;
        gameOver = true;
        if (idx < 0 || idx >= queue.size()) return;
        Game g = queue.get(idx);
        g.status = status;
        g.statusText = text;
        boolean hold = false;
        if ("claimed".equals(status)) {
            nClaimed++;
            Prefs.markClaimed(ctx, g.id, g.title, "claimed");
            g.statusText = "已领取成功".equals(text) ? "已领取" : text;
            Prefs.setGameResult(ctx, g.id, g.title, "claimed", g.statusText);
            listener.onLog("✅ 已领取：" + g.title);
            listener.onProgress("已领取：" + g.title);
        } else if ("existed".equals(status)) {
            nExisted++;
            Prefs.markClaimed(ctx, g.id, g.title, "existed");
            g.statusText = "已在库中";
            Prefs.setGameResult(ctx, g.id, g.title, "existed", "已在 Epic 库中");
            listener.onLog("已在库中，跳过：" + g.title);
            listener.onProgress("已在库中：" + g.title);
        } else if ("skipped".equals(status)) {
            nSkipped++;
            Prefs.setGameResult(ctx, g.id, g.title, "skipped", text);
            // 需要基础游戏 / 当前地区或平台不可用这类跳过项：自动设为「不领取」，下次不再被选中重试
            Prefs.setSkipped(ctx, g.id, true);
            listener.onLog("⏭ 跳过：" + g.title + "（" + text + "），已设为不领取");
            listener.onProgress("已跳过：" + g.title);
        } else {
            nFailed++;
            Prefs.setGameResult(ctx, g.id, g.title, "failed", text);
            listener.onLog("❌ " + g.title + "：" + text);
            listener.onProgress("未完成：" + g.title);
            hold = holdOnError && isManualStatus(status);
        }
        listener.onGameUpdate(g);
        if (hold) {
            holding = true;
            listener.onHold(g, text);
            return;
        }
        H.postDelayed(new Runnable() {
            @Override public void run() { nextGame(); }
        }, 900);
    }

    private static boolean isManualStatus(String status) {
        // 注意：regionBlocked 礼包会返回 unavailable（地区不可用），这是预期结果，自动跳过不打断用户
        return "error".equals(status) || "timeout".equals(status) || "failed".equals(status)
                || "notfree".equals(status) || "priced".equals(status) || "refused".equals(status)
                || "pageerror".equals(status) || "notfound".equals(status);
    }

    private String summary(String reason) {
        StringBuilder sb = new StringBuilder();
        if (nClaimed > 0) sb.append("成功领取 ").append(nClaimed).append(" 个");
        if (nExisted > 0) { if (sb.length() > 0) sb.append("，"); sb.append("已在库中 ").append(nExisted).append(" 个"); }
        if (nSkipped > 0) { if (sb.length() > 0) sb.append("，"); sb.append("跳过 ").append(nSkipped).append(" 个"); }
        if (nFailed > 0) { if (sb.length() > 0) sb.append("，"); sb.append("未完成 ").append(nFailed).append(" 个"); }
        if (sb.length() == 0) sb.append("没有处理任何游戏");
        if (reason != null && reason.length() > 0) sb.append("（").append(reason).append("）");
        return sb.toString();
    }

    private void abort(String reason) {
        H.removeCallbacksAndMessages(null);
        tickPosted = false;
        waitingTickResult = false;
        paused = false;
        holding = false;
        for (int i = idx + 1; i < queue.size(); i++) {
            Game g = queue.get(i);
            g.status = "notrun";
            g.statusText = "流程提前中止，未尝试";
            listener.onGameUpdate(g);
        }
        boolean wasRunning = running;
        running = false;
        if (wasRunning) {
            String s = summary(reason);
            listener.onLog("⏹ " + s);
            listener.onFinished(s, nClaimed, nExisted, nFailed);
        }
    }

    private void finishAll() {
        H.removeCallbacksAndMessages(null);
        tickPosted = false;
        waitingTickResult = false;
        running = false;
        String s = summary(null);
        listener.onLog("⏹ 本次运行结束：" + s);
        listener.onFinished(s, nClaimed, nExisted, nFailed);
    }
}