package com.epicfree.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 账号会话 Cookie 快照：在切换账号 / 退出登录前把当前 WebView 的 Epic Cookie 存到本机（按账号 id），
 * 切回该账号时先尝试写回 Cookie 做「自动登录」；Epic 会话过期或写回无效时仍会回退到登录页手动登录。
 * 不保存账号密码，快照只存在 App 私有 SharedPreferences。
 *
 * 除了 4 个根 URL，还会额外保存 www.epicgames.com/id 路径下的账号中心会话 Cookie（EPIC_SESSION_AP、XSRF-TOKEN）。
 * CookieManager.getCookie 只返回匹配该 URL 路径的 Cookie，只读根 URL 拿不到 Path=/id 的 Cookie；切换账号恢复后
 * 商店页可能还显示已登录，但 /id 登录页、账号中心和订单同步仍会要求重新登录。
 */
public final class CookieStore {
    private static final String[] URLS = new String[]{
            "https://store.epicgames.com/en-US/free-games",
            "https://www.epicgames.com/",
            "https://epicgames.com/",
            "https://accounts.epicgames.com/"
    };
    /** 读取/写回 Path=/id 的账号中心会话 Cookie（https://www.epicgames.com/id/ 下的 Cookie 头会带上它们）。 */
    private static final String ID_URL = "https://www.epicgames.com/id/";

    public interface RestoreDone {
        void onDone(boolean any);
    }

    private CookieStore() {}

    /** 读取当前 WebView 里 Epic 各域名的 Cookie（含 /id 账号中心会话），返回 JSON 字符串；没有可保存的返回空串。 */
    public static String snapshot(Context c) {
        try {
            CookieManager cm = CookieManager.getInstance();
            try { cm.flush(); } catch (Exception e) { Util.warn("CookieStore", e); }
            JSONObject out = new JSONObject();
            for (String url : URLS) {
                String ck = null;
                try { ck = cm.getCookie(url); } catch (Exception e) { Util.warn("CookieStore", e); }
                if (ck != null && ck.trim().length() > 0) out.put(url, ck);
            }
            try {
                String idCk = cm.getCookie(ID_URL);
                if (idCk != null && idCk.trim().length() > 0) out.put(ID_URL, idCk);
            } catch (Exception e) { Util.warn("CookieStore", e); }
            if (out.length() == 0) return "";
            return out.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 快照里是否包含 /id 账号中心会话（旧版快照只存了 4 个根 URL，没有这一段）。 */
    public static boolean hasIdSession(String snapshotJson) {
        if (snapshotJson == null || snapshotJson.length() == 0) return false;
        try {
            JSONObject o = new JSONObject(snapshotJson);
            String h = o.optString(ID_URL, "");
            return h.contains("EPIC_SESSION_AP=") && h.contains("EPIC_SSO=");
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 把之前保存的 Cookie 快照逐条写回 WebView。CookieManager.setCookie 是异步的，
     * 连续同步调用会互相覆盖或还没来得及写入就被 flush 掉，所以必须等上一条回调后再写下一條。
     */
    public static void restore(Context c, String snapshotJson, RestoreDone done) {
        if (snapshotJson == null || snapshotJson.length() == 0) {
            if (done != null) done.onDone(false);
            return;
        }
        final Handler main = new Handler(Looper.getMainLooper());
        final List<String[]> items = new ArrayList<>();
        try {
            JSONObject o = new JSONObject(snapshotJson);
            // 1) 先按 URL 分别解析成有序的 name=value 列表（同一 URL 内重名只保留第一次出现的：
            //    浏览器 Cookie 头里排在最前面的是当前登录会话（.epicgames.com 域），后面重复出现的多为旧会话残留）
            final List<String> urls = new ArrayList<>();
            final Map<String, List<String[]>> perUrl = new LinkedHashMap<>();
            Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                String url = keys.next();
                String header = o.optString(url, "");
                if (url == null || !url.startsWith("http") || header == null || header.length() == 0) continue;
                List<String[]> pairs = new ArrayList<>();
                Set<String> seen = new HashSet<>();
                for (String raw : header.split(";")) {
                    String pair = raw == null ? "" : raw.trim();
                    int eq = pair.indexOf('=');
                    if (eq <= 0) continue;
                    String name = pair.substring(0, eq).trim();
                    if (name.length() == 0) continue;
                    // 同一个头里重名只取第一次出现的：排在前面的才是当前登录会话（实测第一组的 EPIC_SSO/EPIC_BEARER_TOKEN 才有效）
                    if (seen.add(name)) pairs.add(new String[]{name, pair});
                }
                urls.add(url);
                perUrl.put(url, pairs);
            }
            if (urls.isEmpty()) {
                if (done != null) done.onDone(false);
                return;
            }
            // 只有 4 个根 URL 参与「全域 Cookie」比对；/id 里的 Cookie 在下面单独按 Path=/id 写回
            final List<String> rootUrls = new ArrayList<>();
            for (String u : urls) if (!ID_URL.equals(u)) rootUrls.add(u);
            final List<String> compareUrls = rootUrls.isEmpty() ? urls : rootUrls;

            // 2) 根 URL 快照里取值完全一致的 Cookie 是 Epic 的全域登录 Cookie（EPIC_SSO / EPIC_AUTH_* / EPIC_EG1 等），
            //    原本挂在 .epicgames.com 上；必须按 Domain=.epicgames.com 写回，www → accounts → store 之间跳转
            //    才能都带上它们（之前按单域 host-only 写回，登录流程跨子域时拿不到，自动登录直接掉回登录页）
            Map<String, String> domain = new LinkedHashMap<>();
            List<String[]> firstPairs = perUrl.get(compareUrls.get(0));
            for (String[] np : firstPairs) {
                String name = np[0], pair = np[1];
                if (name.startsWith("__Host-") || name.startsWith("__Secure-")) continue;
                boolean shared = true;
                for (int i = 1; i < compareUrls.size(); i++) {
                    boolean found = false;
                    for (String[] q : perUrl.get(compareUrls.get(i))) {
                        if (q[0].equals(name) && q[1].equals(pair)) { found = true; break; }
                    }
                    if (!found) { shared = false; break; }
                }
                if (shared) domain.put(name, pair);
            }
            for (Map.Entry<String, String> e : domain.entrySet()) {
                items.add(new String[]{"https://epicgames.com/",
                        e.getValue() + "; Domain=.epicgames.com; Path=/; Secure; SameSite=None"});
            }
            // 3) 根 URL 里其余只属于单个域名的 Cookie（cf_clearance、XSRF-AM-TOKEN、各域自己的 __cf_bm 等）按原域名 host-only 写回
            for (String url : compareUrls) {
                for (String[] q : perUrl.get(url)) {
                    if (domain.containsKey(q[0])) continue;
                    items.add(new String[]{url, q[1] + "; Path=/; Secure; SameSite=None"});
                }
            }
            // 4) /id 快照里独有的（或与根路径取值不同的）Cookie 属于 Path=/id 的账号中心会话：按 Domain=.epicgames.com + Path=/id 写回
            List<String[]> idPairs = perUrl.get(ID_URL);
            if (idPairs != null) {
                Map<String, String> wwwRoot = new LinkedHashMap<>();
                List<String[]> rootWwwPairs = perUrl.get("https://www.epicgames.com/");
                if (rootWwwPairs != null) for (String[] q : rootWwwPairs) wwwRoot.put(q[0], q[1]);
                for (String[] q : idPairs) {
                    if (domain.containsKey(q[0])) continue;
                    String rootVal = wwwRoot.get(q[0]);
                    if (rootVal != null && rootVal.equals(q[1])) continue;   // 已在步骤 3 按 Path=/ 写回
                    items.add(new String[]{ID_URL, q[1] + "; Domain=.epicgames.com; Path=/id; Secure; SameSite=None"});
                }
            }
        } catch (Throwable ignored) {
            if (done != null) done.onDone(false);
            return;
        }
        writeNext(main, items, 0, false, done);
    }

    private static void writeNext(final Handler main, final List<String[]> items, final int index,
                                  final boolean any, final RestoreDone done) {
        if (index >= items.size()) {
            try { CookieManager.getInstance().flush(); } catch (Exception e) { Util.warn("CookieStore", e); }
            if (done != null) done.onDone(any);
            return;
        }
        final String[] it = items.get(index);
        try {
            CookieManager.getInstance().setCookie(it[0], it[1], ok -> main.post(() ->
                    writeNext(main, items, index + 1, any || Boolean.TRUE.equals(ok), done)));
        } catch (Exception e) {
            main.post(() -> writeNext(main, items, index + 1, any, done));
        }
    }

    /** 把当前已登录账号的 Cookie 快照保存到它自己的账号 id 下。 */
    public static void snapshotCurrentAccount(Context c) {
        if (Prefs.getLogin(c) != 1) return;
        String id = Prefs.getCurrentAccountId(c);
        if (id == null || id.length() == 0) return;
        String snap = snapshot(c);
        if (snap.length() > 0) Prefs.setCookieSnapshot(c, id, snap);
    }
}