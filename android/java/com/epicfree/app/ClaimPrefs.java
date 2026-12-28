package com.epicfree.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 账号级领取数据：已领取记录、不领取选择、上次运行/结果、通知去重、已同步的 Epic 库标题。
 * 全部按当前账号隔离；未绑定账号时部分数据落在 _anon。
 */
final class ClaimPrefs {
    private ClaimPrefs() {}

    // ---------- 已领取记录 {"<offerId>": {"t": 毫秒, "title": "...", "st": "claimed"|"existed"}} ----------
    private static String claimedKey(Context c) {
        String id = AccountStore.activeAccountId(c);
        return id == null ? null : "claimed_" + id;
    }

    static JSONObject getClaimed(Context c) {
        String key = claimedKey(c);
        if (key == null) return new JSONObject();
        try { return new JSONObject(Prefs.sp(c).getString(key, "{}")); }
        catch (Exception e) { return new JSONObject(); }
    }

    static synchronized void markClaimed(Context c, String id, String title, String st) {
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
        } catch (Exception e) {
            Prefs.log(c, "记录领取状态失败：" + e.getClass().getSimpleName());
        }
        Prefs.sp(c).edit().putString(key, o.toString()).apply();
    }

    static String claimedStatus(Context c, String id) {
        if (AccountStore.getLogin(c) != 1) return "";   // 未登录时不把历史领取记录当作「已领取」
        JSONObject v = getClaimed(c).optJSONObject(id);
        return v == null ? "" : v.optString("st", "");
    }

    // ---------- 我拥有的游戏（从 Epic 订单历史同步来的游戏名，每行一个） ----------
    private static String ownedSuffix(Context c) {
        String id = AccountStore.activeAccountId(c);
        return id == null ? null : "_" + id;
    }

    static String getOwnedTitles(Context c) {
        String s = ownedSuffix(c);
        return s == null ? "" : Prefs.sp(c).getString("ownedTitles" + s, "");
    }

    static long getOwnedAt(Context c) {
        String s = ownedSuffix(c);
        return s == null ? 0 : Prefs.sp(c).getLong("ownedAt" + s, 0);
    }

    static int getOwnedCount(Context c) {
        String s = ownedSuffix(c);
        return s == null ? 0 : Prefs.sp(c).getInt("ownedCount" + s, 0);
    }

    static void setOwnedTitles(Context c, String titles, int count) {
        String s = ownedSuffix(c);
        if (s == null) return;
        Prefs.sp(c).edit()
                .putString("ownedTitles" + s, titles == null ? "" : titles)
                .putInt("ownedCount" + s, count)
                .putLong("ownedAt" + s, System.currentTimeMillis())
                .apply();
    }

    // ---------- 「不领取」选择（按账号保存；未登录时记在 _anon 下） ----------
    private static String skipKey(Context c) {
        String id = AccountStore.activeAccountId(c);
        return "skipped_" + (id == null ? "_anon" : id);
    }

    private static JSONArray skippedArray(Context c) {
        try { return new JSONArray(Prefs.sp(c).getString(skipKey(c), "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    static boolean isSkipped(Context c, String id) {
        if (id == null || id.length() == 0) return false;
        JSONArray a = skippedArray(c);
        for (int i = 0; i < a.length(); i++) if (id.equals(a.optString(i, ""))) return true;
        return false;
    }

    static java.util.Set<String> getSkippedIds(Context c) {
        java.util.Set<String> out = new java.util.HashSet<>();
        JSONArray a = skippedArray(c);
        for (int i = 0; i < a.length(); i++) {
            String s = a.optString(i, "");
            if (s.length() > 0) out.add(s);
        }
        return out;
    }

    static synchronized void setSkipped(Context c, String id, boolean skipped) {
        if (id == null || id.length() == 0) return;
        JSONArray a = skippedArray(c);
        JSONArray out = new JSONArray();
        for (int i = 0; i < a.length(); i++) {
            String s = a.optString(i, "");
            if (s.length() > 0 && !id.equals(s)) out.put(s);
        }
        if (skipped) out.put(id);
        Prefs.sp(c).edit().putString(skipKey(c), out.toString()).apply();
    }

    // ---------- 已入库判断（合并本 App 领取记录 + 同步到的 Epic 订单标题） ----------
    static java.util.Set<String> ownedNormSet(Context c) {
        java.util.Set<String> set = new java.util.HashSet<>();
        String ot = getOwnedTitles(c);
        if (ot == null || ot.length() == 0) return set;
        for (String line : ot.split("\n")) {
            String n = History.norm(line);
            if (n.length() > 0) set.add(n);
        }
        return set;
    }

    static boolean isOwnedInLibrary(Context c, String title, String kind) {
        if (title == null || title.length() == 0) return false;
        java.util.Set<String> set = ownedNormSet(c);
        if (set.isEmpty()) return false;
        return History.matchesForKind(title, kind, set);
    }

    // ---------- 每个条目最近一次领取结果 / 未领取原因 ----------
    private static String resultsKey(Context c) {
        String id = AccountStore.activeAccountId(c);
        return id == null ? null : "results_" + id;
    }

    static JSONObject getGameResults(Context c) {
        String k = resultsKey(c);
        if (k == null) return new JSONObject();
        try { return new JSONObject(Prefs.sp(c).getString(k, "{}")); }
        catch (Exception e) { return new JSONObject(); }
    }

    static synchronized void setGameResult(Context c, String id, String title, String st, String text) {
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
            Prefs.sp(c).edit().putString(k, o.toString()).apply();
        } catch (Exception e) {
            Prefs.log(c, "记录本次领取结果失败：" + e.getClass().getSimpleName());
        }
    }

    static JSONObject getGameResult(Context c, String id) {
        if (id == null || id.length() == 0) return null;
        return getGameResults(c).optJSONObject(id);
    }

    // ---------- 通知去重 / 上次运行 / 结果详情（按账号后缀保存） ----------
    static String getKnownIds(Context c) {
        return Prefs.sp(c).getString("knownIds" + AccountStore.scopeSuffix(c), "");
    }

    static void setKnownIds(Context c, String v) {
        Prefs.sp(c).edit().putString("knownIds" + AccountStore.scopeSuffix(c), v == null ? "" : v).apply();
    }

    static void setLastRun(Context c, String summary) {
        String sfx = AccountStore.scopeSuffix(c);
        Prefs.sp(c).edit().putLong("lastRunAt" + sfx, System.currentTimeMillis())
                .putString("lastRunSummary" + sfx, summary == null ? "" : summary).apply();
    }

    static long getLastRunAt(Context c) { return Prefs.sp(c).getLong("lastRunAt" + AccountStore.scopeSuffix(c), 0); }
    static String getLastRunSummary(Context c) { return Prefs.sp(c).getString("lastRunSummary" + AccountStore.scopeSuffix(c), ""); }

    static void setLastResult(Context c, String json) {
        Prefs.sp(c).edit().putString("lastResult" + AccountStore.scopeSuffix(c), json == null ? "" : json).apply();
    }

    static String getLastResult(Context c) {
        return Prefs.sp(c).getString("lastResult" + AccountStore.scopeSuffix(c), "");
    }
}