package com.epicfree.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 本地存储：开关、登录状态、多账号（领取记录按账号分开）、免费游戏缓存、日志。 */
public final class Prefs {
    private static final String NAME = "epicfree";

    private Prefs() {}

    public static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    // ---------- 自动领取开关 ----------
    public static boolean isAuto(Context c) { return sp(c).getBoolean("auto", false); }
    public static void setAuto(Context c, boolean v) { sp(c).edit().putBoolean("auto", v).apply(); }

    // ---------- 下次定时检查时间 ----------
    public static long getNextAlarm(Context c) { return sp(c).getLong("nextAlarm", 0); }
    public static void setNextAlarm(Context c, long t) { sp(c).edit().putLong("nextAlarm", t).apply(); }

    // ---------- 自动领取中断续跑（看门狗）----------
    public static boolean isAutoRunPending(Context c) { return sp(c).getBoolean("autoRunPending", false); }
    public static String getAutoRunAccount(Context c) { return sp(c).getString("autoRunAccount", ""); }
    public static long getAutoRunStartedAt(Context c) { return sp(c).getLong("autoRunStartedAt", 0); }
    public static int getAutoRunRetryCount(Context c) { return sp(c).getInt("autoRunRetryCount", 0); }

    public static void beginAutoRun(Context c, String accountId, int retryCount) {
        // 用 commit 确保进程被立刻杀掉前「未完成」状态已经落盘
        sp(c).edit()
                .putBoolean("autoRunPending", true)
                .putString("autoRunAccount", accountId == null ? "" : accountId)
                .putLong("autoRunStartedAt", System.currentTimeMillis())
                .putInt("autoRunRetryCount", retryCount)
                .commit();
    }

    public static void setAutoRunRetryCount(Context c, int count) {
        sp(c).edit().putInt("autoRunRetryCount", Math.max(0, count)).commit();
    }

    public static void clearAutoRunPending(Context c) {
        sp(c).edit()
                .remove("autoRunPending")
                .remove("autoRunAccount")
                .remove("autoRunStartedAt")
                .remove("autoRunRetryCount")
                .commit();
    }

    // ---------- 登录状态：-1 未知 / 0 未登录 / 1 已登录 ----------
    public static int getLogin(Context c) { return sp(c).getInt("login", -1); }
    public static String getLoginName(Context c) { return sp(c).getString("loginName", ""); }

    /** ok=true 时把当前登录绑定到账号（新账号 / 切换目标 / 当前账号，见 onLoginSuccess）；ok=false 只清登录态，不删当前账号的领取记录。 */
    public static void setLogin(Context c, boolean ok, String name) {
        if (ok) { onLoginSuccess(c, name); return; }
        // 注意：不动 pendingAccount（切换账号时登录页会先探测到未登录，不能因此把目标账号丢掉）
        SharedPreferences.Editor e = sp(c).edit().putInt("login", 0).putString("loginName", "");
        e.apply();
    }

    // ---------- 多账号：accounts = [{id, name}]，领取记录按账号 id 分 key 保存 ----------
    private static JSONArray accountsRaw(Context c) {
        try { return new JSONArray(sp(c).getString("accounts", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    private static void saveAccounts(Context c, JSONArray a) {
        sp(c).edit().putString("accounts", a.toString()).apply();
    }

    /** 老版本（单账号）数据迁移：把旧 claimed / ownedTitles 归到第一个账号下。 */
    private static synchronized void ensureMigrated(Context c) {
        SharedPreferences p = sp(c);
        if (p.getBoolean("acctMigrated", false)) return;
        JSONArray acc = accountsRaw(c);
        if (acc.length() == 0) {
            String lc = p.getString("claimed", "{}");
            String lo = p.getString("ownedTitles", "");
            int login = p.getInt("login", -1);
            boolean hasLocal = (lc != null && lc.length() > 2) || (lo != null && lo.length() > 0);
            if (hasLocal || login == 1) {
                String name = p.getString("loginName", "");
                if (name == null || name.trim().length() == 0) name = "账号 1";
                String id = "a" + System.currentTimeMillis();
                try {
                    JSONObject o = new JSONObject();
                    o.put("id", id);
                    o.put("name", name);
                    acc.put(o);
                } catch (Exception ignored) {}
                p.edit().putString("accounts", acc.toString())
                        .putString("currentAccount", id)
                        .putString("claimed_" + id, lc == null ? "{}" : lc)
                        .putString("ownedTitles_" + id, lo == null ? "" : lo)
                        .putInt("ownedCount_" + id, p.getInt("ownedCount", 0))
                        .putLong("ownedAt_" + id, p.getLong("ownedAt", 0))
                        .putBoolean("acctMigrated", true).apply();
                return;
            }
        }
        p.edit().putBoolean("acctMigrated", true).apply();
    }

    public static JSONArray getAccounts(Context c) {
        ensureMigrated(c);
        return accountsRaw(c);
    }

    private static JSONObject findAccount(JSONArray acc, String id) {
        if (acc == null || id == null || id.length() == 0) return null;
        for (int i = 0; i < acc.length(); i++) {
            JSONObject o = acc.optJSONObject(i);
            if (o != null && id.equals(o.optString("id", ""))) return o;
        }
        return null;
    }

    public static String getCurrentAccountId(Context c) {
        ensureMigrated(c);
        return sp(c).getString("currentAccount", "");
    }

    public static String getAccountName(Context c, String id) {
        ensureMigrated(c);
        JSONObject o = findAccount(accountsRaw(c), id);
        return o == null ? "" : o.optString("name", "");
    }

    public static String getCurrentAccountName(Context c) {
        String id = getCurrentAccountId(c);
        return id.length() == 0 ? "" : getAccountName(c, id);
    }

    public static void setCurrentAccount(Context c, String id) {
        ensureMigrated(c);
        sp(c).edit().putString("currentAccount", id == null ? "" : id).apply();
    }

    public static String getPendingAccount(Context c) { return sp(c).getString("pendingAccount", ""); }
    public static void setPendingAccount(Context c, String id) { sp(c).edit().putString("pendingAccount", id == null ? "" : id).apply(); }

    private static void renameAccount(Context c, JSONArray acc, JSONObject o, String name) {
        try {
            if (name == null || name.length() == 0 || name.equals(o.optString("name", ""))) return;
            o.put("name", name);
            saveAccounts(c, acc);
        } catch (Exception ignored) {}
    }

    /**
     * 探测到「已登录」时调用：
     *  - 有 pendingAccount（用户在「切换账号」里选了某个已有账号）→ 绑定到它（除非登录昵称明显是另一个账号）
     *  - 否则：当前账号还在就沿用（并更新昵称）；current 为空但昵称能对上已存账号就复用；都不行就新建一个账号
     */
    public static synchronized void onLoginSuccess(Context c, String displayName) {
        ensureMigrated(c);
        SharedPreferences p = sp(c);
        String nm = displayName == null ? "" : displayName.trim();
        JSONArray acc = accountsRaw(c);
        String pending = p.getString("pendingAccount", "");
        String id = "";
        if (pending.length() > 0) {
            JSONObject t = findAccount(acc, pending);
            if (t != null) {
                String tn = t.optString("name", "");
                boolean same = nm.length() == 0 || tn.length() == 0 || tn.equalsIgnoreCase(nm) || tn.startsWith("账号 ");
                if (same) {
                    id = pending;
                    if (nm.length() > 0) renameAccount(c, acc, t, nm);
                }
            }
        }
        if (id.length() == 0) {
            String cur = p.getString("currentAccount", "");
            JSONObject ct = cur.length() > 0 ? findAccount(acc, cur) : null;
            if (ct != null) {
                String cn = ct.optString("name", "");
                // 昵称明显是另一个账号时不覆盖旧账号，按昵称新建/复用（防止直接换号登录把两个账号的记录混在一起）
                boolean reuse = nm.length() == 0 || cn.length() == 0 || cn.equalsIgnoreCase(nm) || cn.startsWith("账号 ");
                if (reuse) {
                    id = cur;
                    if (nm.length() > 0) renameAccount(c, acc, ct, nm);
                }
            }
            if (id.length() == 0) {
                if (nm.length() > 0) {
                    for (int i = 0; i < acc.length(); i++) {
                        JSONObject o = acc.optJSONObject(i);
                        if (o != null && nm.equalsIgnoreCase(o.optString("name", ""))) { id = o.optString("id", ""); break; }
                    }
                }
                if (id.length() == 0) {
                    id = "a" + System.currentTimeMillis() + acc.length();
                    try {
                        JSONObject o = new JSONObject();
                        o.put("id", id);
                        o.put("name", nm.length() > 0 ? nm : "账号 " + (acc.length() + 1));
                        acc.put(o);
                    } catch (Exception ignored) {}
                    saveAccounts(c, acc);
                }
            }
        }
        SharedPreferences.Editor e = p.edit().putInt("login", 1).putString("currentAccount", id).remove("pendingAccount");
        if (nm.length() > 0) e.putString("loginName", nm);
        e.apply();
    }

    /** 退出登录：清登录态；forgetCurrent=true 时同时解除当前账号绑定（账号列表和领取记录都保留）。 */
    public static void logout(Context c, boolean forgetCurrent) {
        ensureMigrated(c);
        SharedPreferences.Editor e = sp(c).edit().putInt("login", 0).putString("loginName", "").remove("pendingAccount");
        if (forgetCurrent) e.putString("currentAccount", "");
        e.apply();
    }

    // ---------- 已领取记录（按当前账号隔离） {"<offerId>": {"t": 毫秒, "title": "...", "st": "claimed"|"existed"}} ----------
    private static String claimedKey(Context c) {
        ensureMigrated(c);
        String id = sp(c).getString("currentAccount", "");
        return id.length() == 0 ? null : "claimed_" + id;
    }

    public static JSONObject getClaimed(Context c) {
        String key = claimedKey(c);
        if (key == null) return new JSONObject();
        try { return new JSONObject(sp(c).getString(key, "{}")); }
        catch (Exception e) { return new JSONObject(); }
    }

    public static void markClaimed(Context c, String id, String title, String st) {
        if (id == null || id.length() == 0) return;
        String key = claimedKey(c);
        if (key == null) return;   // 没有绑定账号时不记（避免污染下一个账号）
        JSONObject o = getClaimed(c);
        long now = System.currentTimeMillis();
        // 记录不再 30 天过期：历史限免页要用它标「已入库 / 本 App 领取」
        try {
            JSONObject v = new JSONObject();
            v.put("t", now);
            v.put("title", title == null ? "" : title);
            v.put("st", st);
            o.put(id, v);
        } catch (Exception ignored) {}
        sp(c).edit().putString(key, o.toString()).apply();
    }

    public static String claimedStatus(Context c, String id) {
        if (getLogin(c) != 1) return "";   // 未登录时不把历史领取记录当作「已领取」
        JSONObject v = getClaimed(c).optJSONObject(id);
        return v == null ? "" : v.optString("st", "");
    }

    // ---------- 免费游戏列表缓存（电脑 + 安卓手游 + 其他限免 合并存） ----------
    public static String getGamesJson(Context c) { return sp(c).getString("games", "[]"); }
    public static long getGamesAt(Context c) { return sp(c).getLong("gamesAt", 0); }

    public static void setGamesJson(Context c, String json) {
        sp(c).edit().putString("games", json).putLong("gamesAt", System.currentTimeMillis()).apply();
    }

    // ---------- 运行日志（最多保留 80 行） ----------
    public static synchronized void log(Context c, String line) {
        if (line == null || line.length() == 0) return;
        String ts = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(new Date());
        SharedPreferences p = sp(c);
        String old = p.getString("log", "");
        String[] lines = old.split("\n");
        StringBuilder sb = new StringBuilder();
        int start = Math.max(0, lines.length - 79);
        for (int i = start; i < lines.length; i++) {
            if (lines[i].length() > 0) sb.append(lines[i]).append('\n');
        }
        sb.append(ts).append("  ").append(line);
        p.edit().putString("log", sb.toString()).apply();
    }

    public static String getLog(Context c) { return sp(c).getString("log", ""); }
    public static void clearLog(Context c) { sp(c).edit().remove("log").apply(); }

    // ---------- 已经通知过 / 处理过的免费游戏 id（按账号保存，避免切换账号后互相影响通知去重） ----------
    private static final String SCOPE_MIGRATED = "accountScopedPrefsMigrated";

    /** 老版本把上次运行 / 结果详情 / 通知去重存在全局 key；首次升级时归到当时的当前账号，避免切号串数据。 */
    private static synchronized void ensureScopedPrefsMigrated(Context c) {
        SharedPreferences p = sp(c);
        if (p.getBoolean(SCOPE_MIGRATED, false)) return;
        ensureMigrated(c);
        String id = p.getString("currentAccount", "");
        if (id == null || id.length() == 0) return;
        SharedPreferences.Editor e = p.edit();
        if (id != null && id.length() > 0) {
            if (!p.contains("lastRunAt_" + id) && p.contains("lastRunAt"))
                e.putLong("lastRunAt_" + id, p.getLong("lastRunAt", 0));
            if (!p.contains("lastRunSummary_" + id) && p.contains("lastRunSummary"))
                e.putString("lastRunSummary_" + id, p.getString("lastRunSummary", ""));
            if (!p.contains("lastResult_" + id) && p.contains("lastResult"))
                e.putString("lastResult_" + id, p.getString("lastResult", ""));
            if (!p.contains("knownIds_" + id) && p.contains("knownIds"))
                e.putString("knownIds_" + id, p.getString("knownIds", ""));
        }
        e.remove("lastRunAt").remove("lastRunSummary").remove("lastResult").remove("knownIds")
                .putBoolean(SCOPE_MIGRATED, true).apply();
    }

    private static String scopedSuffix(Context c) {
        ensureMigrated(c);
        ensureScopedPrefsMigrated(c);
        String id = sp(c).getString("currentAccount", "");
        return (id == null || id.length() == 0) ? "_anon" : "_" + id;
    }

    public static String getKnownIds(Context c) {
        return sp(c).getString("knownIds" + scopedSuffix(c), "");
    }
    public static void setKnownIds(Context c, String v) {
        sp(c).edit().putString("knownIds" + scopedSuffix(c), v == null ? "" : v).apply();
    }

    // ---------- 上次运行摘要（按账号保存） ----------
    public static void setLastRun(Context c, String summary) {
        String sfx = scopedSuffix(c);
        sp(c).edit().putLong("lastRunAt" + sfx, System.currentTimeMillis())
                .putString("lastRunSummary" + sfx, summary == null ? "" : summary).apply();
    }
    public static long getLastRunAt(Context c) { return sp(c).getLong("lastRunAt" + scopedSuffix(c), 0); }
    public static String getLastRunSummary(Context c) { return sp(c).getString("lastRunSummary" + scopedSuffix(c), ""); }

    // ---------- 我拥有的游戏（从 Epic 订单历史同步来的游戏名，每行一个；按当前账号隔离） ----------
    private static String ownedSuffix(Context c) {
        ensureMigrated(c);
        String id = sp(c).getString("currentAccount", "");
        return id.length() == 0 ? null : "_" + id;
    }

    public static String getOwnedTitles(Context c) {
        String s = ownedSuffix(c);
        return s == null ? "" : sp(c).getString("ownedTitles" + s, "");
    }
    public static long getOwnedAt(Context c) {
        String s = ownedSuffix(c);
        return s == null ? 0 : sp(c).getLong("ownedAt" + s, 0);
    }
    public static int getOwnedCount(Context c) {
        String s = ownedSuffix(c);
        return s == null ? 0 : sp(c).getInt("ownedCount" + s, 0);
    }

    public static void setOwnedTitles(Context c, String titles, int count) {
        String s = ownedSuffix(c);
        if (s == null) return;
        sp(c).edit()
                .putString("ownedTitles" + s, titles == null ? "" : titles)
                .putInt("ownedCount" + s, count)
                .putLong("ownedAt" + s, System.currentTimeMillis())
                .apply();
    }

    // ---------- 「不领取」选择（按账号保存；全局未登录时也记在 _anon 下，避免刷新丢失）----------
    private static String skipKey(Context c) {
        ensureMigrated(c);
        String id = sp(c).getString("currentAccount", "");
        return "skipped_" + (id == null || id.length() == 0 ? "_anon" : id);
    }

    private static JSONArray skippedArray(Context c) {
        try { return new JSONArray(sp(c).getString(skipKey(c), "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    public static boolean isSkipped(Context c, String id) {
        if (id == null || id.length() == 0) return false;
        JSONArray a = skippedArray(c);
        for (int i = 0; i < a.length(); i++) if (id.equals(a.optString(i, ""))) return true;
        return false;
    }

    /** 当前账号所有手动设为「不领取」的条目 id 集合（列表渲染时一次读取，避免每行重复解析 JSON）。 */
    public static java.util.Set<String> getSkippedIds(Context c) {
        java.util.Set<String> out = new java.util.HashSet<>();
        JSONArray a = skippedArray(c);
        for (int i = 0; i < a.length(); i++) {
            String s = a.optString(i, "");
            if (s.length() > 0) out.add(s);
        }
        return out;
    }

    public static void setSkipped(Context c, String id, boolean skipped) {
        if (id == null || id.length() == 0) return;
        JSONArray a = skippedArray(c);
        JSONArray out = new JSONArray();
        for (int i = 0; i < a.length(); i++) {
            String s = a.optString(i, "");
            if (s.length() > 0 && !id.equals(s)) out.put(s);
        }
        if (skipped) out.put(id);
        sp(c).edit().putString(skipKey(c), out.toString()).apply();
    }

    // ---------- 已入库判断（合并「本 App 领取记录」+ 同步到的 Epic 订单历史标题）----------
    public static java.util.Set<String> ownedNormSet(Context c) {
        java.util.Set<String> set = new java.util.HashSet<>();
        String ot = getOwnedTitles(c);
        if (ot == null || ot.length() == 0) return set;
        for (String line : ot.split("\n")) {
            String n = History.norm(line);
            if (n.length() > 0) set.add(n);
        }
        return set;
    }

    /** 该标题是否已经在 Epic 库里（按当前账号同步到的订单记录模糊匹配）。 */
    public static boolean isOwnedInLibrary(Context c, String title) {
        return isOwnedInLibrary(c, title, "");
    }

    /** 带条目类型判断：extra / deal 会额外尝试保守的标题包含匹配，其余类型只做精确匹配。 */
    public static boolean isOwnedInLibrary(Context c, String title, String kind) {
        if (title == null || title.length() == 0) return false;
        java.util.Set<String> set = ownedNormSet(c);
        if (set.isEmpty()) return false;
        return History.matchesForKind(title, kind, set);
    }

    // ---------- 每个条目最近一次领取结果 / 未领取原因（按账号保存）----------
    private static String resultsKey(Context c) {
        ensureMigrated(c);
        String id = sp(c).getString("currentAccount", "");
        return id == null || id.length() == 0 ? null : "results_" + id;
    }

    public static JSONObject getGameResults(Context c) {
        String k = resultsKey(c);
        if (k == null) return new JSONObject();
        try { return new JSONObject(sp(c).getString(k, "{}")); }
        catch (Exception e) { return new JSONObject(); }
    }

    public static void setGameResult(Context c, String id, String title, String st, String text) {
        if (id == null || id.length() == 0) return;
        String k = resultsKey(c);
        if (k == null) return;
        JSONObject o = getGameResults(c);
        try {
            JSONObject v = new JSONObject();
            v.put("t", System.currentTimeMillis());
            v.put("title", title == null ? "" : title);
            v.put("st", st == null ? "" : st);
            v.put("text", text == null ? "" : text);
            o.put(id, v);
            sp(c).edit().putString(k, o.toString()).apply();
        } catch (Exception ignored) {}
    }

    public static JSONObject getGameResult(Context c, String id) {
        if (id == null || id.length() == 0) return null;
        return getGameResults(c).optJSONObject(id);
    }

    // ---------- 历史限免页「当前免费列表」上次刷新时间（固定间隔刷新，不频繁请求）----------
    public static long getHistoryLiveAt(Context c) { return sp(c).getLong("historyLiveAt", 0); }
    public static void setHistoryLiveAt(Context c, long t) { sp(c).edit().putLong("historyLiveAt", t).apply(); }

    // ---------- 最近一次领取结果详情（通知点开后展示）----------
    public static void setLastResult(Context c, String json) {
        sp(c).edit().putString("lastResult" + scopedSuffix(c), json == null ? "" : json).apply();
    }

    public static String getLastResult(Context c) {
        return sp(c).getString("lastResult" + scopedSuffix(c), "");
    }

    // ---------- 账号会话 Cookie 快照（切换账号时尝试自动登录；只存在本机私有存储）----------
    public static String getCookieSnapshot(Context c, String accountId) {
        if (accountId == null || accountId.length() == 0) return "";
        return sp(c).getString("cookies_" + accountId, "");
    }

    public static void setCookieSnapshot(Context c, String accountId, String json) {
        if (accountId == null || accountId.length() == 0) return;
        if (json == null || json.length() == 0 || json.equals("{}")) {
            sp(c).edit().remove("cookies_" + accountId).apply();
        } else {
            sp(c).edit().putString("cookies_" + accountId, json).apply();
        }
    }

    /** 清除单个账号：删除账号条目、该账号的登录 Cookie 快照及在本机的全部领取记录。 */
    public static synchronized void deleteAccount(Context c, String accountId) {
        if (accountId == null || accountId.length() == 0) return;
        ensureMigrated(c);
        SharedPreferences p = sp(c);
        JSONArray acc = accountsRaw(c);
        JSONArray out = new JSONArray();
        for (int i = 0; i < acc.length(); i++) {
            JSONObject o = acc.optJSONObject(i);
            if (o == null) continue;
            if (accountId.equals(o.optString("id", ""))) continue;
            out.put(o);
        }
        SharedPreferences.Editor e = p.edit();
        e.putString("accounts", out.toString());
        String[] prefixes = {"cookies_", "claimed_", "ownedTitles_", "ownedCount_", "ownedAt_", "skipped_",
                "results_", "lastRunAt_", "lastRunSummary_", "lastResult_", "knownIds_"};
        for (String k : p.getAll().keySet()) {
            if (k == null) continue;
            for (String prefix : prefixes) {
                if (k.equals(prefix + accountId)) {
                    e.remove(k);
                    break;
                }
            }
        }
        if (accountId.equals(p.getString("currentAccount", ""))) {
            e.putInt("login", 0).putString("loginName", "").putString("currentAccount", "");
        }
        if (accountId.equals(p.getString("pendingAccount", ""))) e.remove("pendingAccount");
        if (accountId.equals(p.getString("autoRunAccount", ""))) e.remove("autoRunAccount");
        e.apply();
    }

    /** 清除所有已保存账号、登录 Cookie 快照及这些账号的本机记录；保留自动领取开关、免费游戏缓存和日志。 */
    public static void clearAllAccounts(Context c) {
        SharedPreferences p = sp(c);
        SharedPreferences.Editor e = p.edit();
        for (String k : p.getAll().keySet()) {
            if (k == null) continue;
            if (k.startsWith("cookies_") || k.startsWith("claimed_") || k.startsWith("ownedTitles_")
                    || k.startsWith("ownedCount_") || k.startsWith("ownedAt_") || k.startsWith("skipped_")
                    || k.startsWith("results_") || k.startsWith("lastRunAt_") || k.startsWith("lastRunSummary_")
                    || k.startsWith("lastResult_") || k.startsWith("knownIds_")) {
                e.remove(k);
            }
        }
        e.putString("accounts", "[]")
                .putInt("login", 0)
                .putString("loginName", "")
                .putString("currentAccount", "")
                .remove("pendingAccount")
                .apply();
    }
}