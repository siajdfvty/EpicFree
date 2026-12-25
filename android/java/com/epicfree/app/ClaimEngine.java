package com.epicfree.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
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
        void onFinished(String summary, int claimed, int existed, int failed);
    }

    private static final long TICK_MS = 700;
    private static final long BASE_DEADLINE_MS = 180_000;      // 单个游戏基础时限
    private static final long EXTEND_ON_CLICK_MS = 120_000;    // 每次点击后延长
    private static final long LOAD_TIMEOUT_MS = 45_000;        // 页面加载时限
    private static final long PAID_GRACE_MS = 25_000;          // 结算显示付费按钮超过这么久才判定为付费

    private static String sEngineJs;

    private final Context ctx;
    private final WebView wv;
    private final Listener listener;
    private final Handler H = new Handler(Looper.getMainLooper());
    private final List<Game> queue;
    private final long userWaitLimitMs;

    private boolean running = false;
    private boolean gameOver = false;
    private int idx = -1;
    private int nClaimed = 0, nExisted = 0, nFailed = 0;

    private JSONObject state = new JSONObject();
    private long deadline = 0;
    private long pageStartAt = 0;
    private boolean pageLoading = false;
    private boolean tickPosted = false;
    private int pageLoads = 0;
    private int loadRetries = 0;
    private long paidSince = 0;
    private long userSince = 0;
    private String lastUserKind = null;
    private int tapCount = 0;            // 自动点验证框的次数（每次「user」事件重新计数）
    private long lastTapAt = 0;
    private boolean challengeLogged = false;
    private String lastNote = "";
    private long lastNoteAt = 0;

    private final Runnable tickerRunnable = new Runnable() {
        @Override public void run() {
            tickPosted = false;
            tick();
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
        nClaimed = 0; nExisted = 0; nFailed = 0;
        idx = -1;
        try { wv.resumeTimers(); } catch (Exception ignored) {}
        nextGame();
    }

    public void stop() {
        running = false;
        gameOver = true;
        H.removeCallbacksAndMessages(null);
        tickPosted = false;
        try { wv.stopLoading(); } catch (Exception ignored) {}
    }

    private void injectEngine() {
        if (!running) return;
        if (sEngineJs != null && sEngineJs.length() > 0) {
            wv.evaluateJavascript(sEngineJs, null);
        }
        if (!tickPosted) scheduleTick(300);
    }

    private void scheduleTick(long delay) {
        if (!running) return;
        tickPosted = true;
        H.removeCallbacks(tickerRunnable);
        H.postDelayed(tickerRunnable, delay);
    }

    private void nextGame() {
        if (!running) return;
        idx++;
        if (idx >= queue.size()) { finishAll(); return; }
        Game g = queue.get(idx);
        gameOver = false;
        state = new JSONObject();
        boolean direct = "mobile".equals(g.kind) && g.directUrl != null && g.directUrl.length() > 0;
        try {
            state.put("clicked", new JSONObject());
            state.put("ownedAtGet", -1);
            state.put("direct", direct);
        } catch (Exception ignored) {}
        long limit = "extra".equals(g.kind) ? 75_000L : ("mobile".equals(g.kind) ? 120_000L : BASE_DEADLINE_MS);
        deadline = System.currentTimeMillis() + limit;
        paidSince = 0; userSince = 0; lastUserKind = null; lastNote = ""; lastNoteAt = 0;
        tapCount = 0; lastTapAt = 0; challengeLogged = false;
        pageLoads = 0; loadRetries = 0;
        g.status = "running";
        g.statusText = "正在打开页面…";
        listener.onGameUpdate(g);
        listener.onProgress("正在打开：" + g.title);
        listener.onLog("▶ 开始处理：" + g.title + kindTag(g));
        pageLoading = true;
        pageStartAt = System.currentTimeMillis();
        wv.loadUrl(direct ? g.directUrl : g.url);
        scheduleTick(900);
    }

    private static String kindTag(Game g) {
        if ("mobile".equals(g.kind)) return "（安卓手游）";
        if ("extra".equals(g.kind)) return "（其他限免）";
        return "";
    }

    private void tick() {
        if (!running || gameOver) return;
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
                    wv.loadUrl(directRetry ? g.directUrl : g.url);
                } else {
                    finishGame("error", "页面加载超时（网络不通或 Epic 打不开）");
                    return;
                }
            }
            scheduleTick(TICK_MS);
            return;
        }
        if (now > deadline) {
            finishGame("timeout", "超时，未完成（可能卡在验证或页面改版）");
            return;
        }
        String js = "(function(){try{if(!window.__epicTick)return {e:'noengine'};return window.__epicTick("
                + state.toString() + ");}catch(e){return {e:'jserror',msg:String(e&&e.message||e)};}})()";
        wv.evaluateJavascript(js, new android.webkit.ValueCallback<String>() {
            @Override public void onReceiveValue(String value) { onTickResult(value); }
        });
    }

    private void onTickResult(String value) {
        if (!running || gameOver) return;
        if (value == null || value.equals("null") || value.length() == 0) { scheduleTick(TICK_MS); return; }
        JSONObject r;
        try {
            String v = value;
            if (v.startsWith("\"")) v = new JSONArray("[" + v + "]").getString(0);
            r = new JSONObject(v);
        } catch (Exception e) {
            scheduleTick(TICK_MS);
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
            finishGame("claimed", "已领取成功");
            return;
        } else if ("owned".equals(e)) {
            Prefs.onLoginSuccess(ctx, "");
            finishGame("existed", "已在库中，无需领取");
            return;
        } else if ("signedout".equals(e)) {
            Prefs.setLogin(ctx, false, "");
            finishGame("signedout", "未登录或登录已过期");
            abort("登录已失效，请重新登录 Epic 账号");
            return;
        } else if ("unavailable".equals(e)) {
            finishGame("unavailable", "该账号所在地区/平台不可用");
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
        }
        scheduleTick(TICK_MS);
    }

    private void handleUser(String kind, String msg, long now, JSONObject r) {
        boolean isNew = lastUserKind == null;
        lastUserKind = kind == null ? "" : kind;
        if (isNew) {
            userSince = now;
            tapCount = 0; lastTapAt = 0; challengeLogged = false;
            String text;
            if ("captcha".equals(kind)) text = "出现人机验证：正在自动勾选验证框；若弹出图片选择，请在页面里手动完成（完成前不会点击任何按钮）";
            else if ("gate".equals(kind)) text = "Epic 要求先在页面上确认（年龄/内容提示）：请在页面里点「继续 / Continue」";
            else text = "正在进行安全验证：先自动点一下验证框，若停留太久请在页面里手动点一下验证框";
            listener.onLog("⚠ " + text);
            listener.onUserAction(kind, text);
        }
        // 页面把验证框的位置报上来了：复选框就用真实触摸去点它；图片选择挑战只能人工做
        JSONObject cap = r == null ? null : r.optJSONObject("cap");
        if (cap != null) {
            if (cap.optBoolean("challenge", false)) {
                if (!challengeLogged) {
                    challengeLogged = true;
                    listener.onLog("出现了需要人工选择的图片验证，请在页面里手动完成");
                }
            } else {
                maybeAutoTap(cap, kind, now);
            }
        }
        if (now - userSince > userWaitLimitMs) {
            finishGame("needuser", "需要人工验证，自动流程未能完成");
            abort("需要人工验证：请打开 App 在网页里完成验证");
        }
    }

    /**
     * 自动点一下验证框（hCaptcha「我是人类」复选框 / Cloudflare Turnstile 复选框）：
     * 用真实触摸事件注入到 WebView，对网页来说和手指点没区别。
     * 前提是 WebView 已经挂在窗口上且完成布局（前台领取页；后台服务则要靠隐形悬浮窗），否则跳过等用户。
     */
    private void maybeAutoTap(JSONObject cap, String kind, long now) {
        if (tapCount >= 3 || now - lastTapAt < 5000) return;
        try {
            if (wv.getWidth() <= 0 || wv.getHeight() <= 0 || !wv.isAttachedToWindow()) return;
            double cssX = cap.optDouble("x", -1), cssY = cap.optDouble("y", -1);
            if (cssX < 0 || cssY < 0) return;
            float sc = wv.getScale();
            if (sc <= 0) sc = ctx.getResources().getDisplayMetrics().density;
            float vx = (float) (cssX * sc), vy = (float) (cssY * sc);
            if (vx < 0 || vy < 0 || vx >= wv.getWidth() || vy >= wv.getHeight()) return;
            tapCount++; lastTapAt = now;
            listener.onLog("自动点击" + ("securityCheck".equals(kind) ? "安全验证" : "人机验证") + "复选框（第 " + tapCount + " 次）");
            tapAt(vx, vy);
        } catch (Throwable ignored) {}
    }

    private void tapAt(final float x, final float y) {
        final long t0 = SystemClock.uptimeMillis();
        try {
            MotionEvent down = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, x, y, 0);
            wv.dispatchTouchEvent(down);
            down.recycle();
        } catch (Throwable ignored) {}
        H.postDelayed(new Runnable() {
            @Override public void run() {
                if (!running) return;
                try {
                    long t1 = Math.max(SystemClock.uptimeMillis(), t0 + 50);
                    MotionEvent up = MotionEvent.obtain(t0, t1, MotionEvent.ACTION_UP, x, y, 0);
                    wv.dispatchTouchEvent(up);
                    up.recycle();
                } catch (Throwable ignored) {}
            }
        }, 70);
    }

    private void handleIdle(JSONObject r, long now) {
        if (userSince > 0) {
            userSince = 0;
            lastUserKind = null;
            tapCount = 0; challengeLogged = false;
            listener.onLog("验证已通过，继续自动领取");
            deadline = Math.max(deadline, now + 60_000);
        }
        String note = r.optString("note", "");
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
        if ("claimed".equals(status)) {
            nClaimed++;
            Prefs.markClaimed(ctx, g.id, g.title, "claimed");
            g.statusText = "已领取";
            listener.onLog("✅ 已领取：" + g.title);
            listener.onProgress("已领取：" + g.title);
        } else if ("existed".equals(status)) {
            nExisted++;
            Prefs.markClaimed(ctx, g.id, g.title, "existed");
            g.statusText = "已在库中";
            listener.onLog("已在库中，跳过：" + g.title);
            listener.onProgress("已在库中：" + g.title);
        } else {
            nFailed++;
            listener.onLog("❌ " + g.title + "：" + text);
            listener.onProgress("未完成：" + g.title);
        }
        listener.onGameUpdate(g);
        H.postDelayed(new Runnable() {
            @Override public void run() { nextGame(); }
        }, 900);
    }

    private String summary(String reason) {
        StringBuilder sb = new StringBuilder();
        if (nClaimed > 0) sb.append("成功领取 ").append(nClaimed).append(" 个");
        if (nExisted > 0) { if (sb.length() > 0) sb.append("，"); sb.append("已在库中 ").append(nExisted).append(" 个"); }
        if (nFailed > 0) { if (sb.length() > 0) sb.append("，"); sb.append("未完成 ").append(nFailed).append(" 个"); }
        if (sb.length() == 0) sb.append("没有处理任何游戏");
        if (reason != null && reason.length() > 0) sb.append("（").append(reason).append("）");
        return sb.toString();
    }

    private void abort(String reason) {
        H.removeCallbacksAndMessages(null);
        tickPosted = false;
        for (int i = idx + 1; i < queue.size(); i++) {
            Game g = queue.get(i);
            g.status = "skipped";
            g.statusText = "已跳过";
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
        running = false;
        String s = summary(null);
        listener.onLog("⏹ 本次运行结束：" + s);
        listener.onFinished(s, nClaimed, nExisted, nFailed);
    }
}