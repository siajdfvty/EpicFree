package com.epicfree.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.Locale;

/** 本地存储：开关、登录状态、领取记录、免费游戏缓存、日志。 */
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

    // ---------- 登录状态：-1 未知 / 0 未登录 / 1 已登录 ----------
    public static int getLogin(Context c) { return sp(c).getInt("login", -1); }
    public static String getLoginName(Context c) { return sp(c).getString("loginName", ""); }

    public static void setLogin(Context c, boolean ok, String name) {
        SharedPreferences.Editor e = sp(c).edit().putInt("login", ok ? 1 : 0);
        if (ok && name != null && name.length() > 0) e.putString("loginName", name);
        if (!ok) e.putString("loginName", "");
        e.apply();
    }

    // ---------- 已领取记录 {"<offerId>": {"t": 毫秒, "title": "...", "st": "claimed"|"existed"}} ----------
    public static JSONObject getClaimed(Context c) {
        try { return new JSONObject(sp(c).getString("claimed", "{}")); }
        catch (Exception e) { return new JSONObject(); }
    }

    public static void markClaimed(Context c, String id, String title, String st) {
        if (id == null || id.length() == 0) return;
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
        sp(c).edit().putString("claimed", o.toString()).apply();
    }

    public static String claimedStatus(Context c, String id) {
        JSONObject v = getClaimed(c).optJSONObject(id);
        return v == null ? "" : v.optString("st", "");
    }

    // ---------- 免费游戏列表缓存 ----------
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

    // ---------- 已经通知过 / 处理过的免费游戏 id（逗号分隔，避免同一款游戏重复提醒） ----------
    public static String getKnownIds(Context c) { return sp(c).getString("knownIds", ""); }
    public static void setKnownIds(Context c, String v) { sp(c).edit().putString("knownIds", v == null ? "" : v).apply(); }

    // ---------- 上次运行摘要 ----------
    public static void setLastRun(Context c, String summary) {
        sp(c).edit().putLong("lastRunAt", System.currentTimeMillis()).putString("lastRunSummary", summary == null ? "" : summary).apply();
    }
    public static long getLastRunAt(Context c) { return sp(c).getLong("lastRunAt", 0); }
    public static String getLastRunSummary(Context c) { return sp(c).getString("lastRunSummary", ""); }

    // ---------- 我拥有的游戏（从 Epic 订单历史同步来的游戏名，每行一个） ----------
    public static String getOwnedTitles(Context c) { return sp(c).getString("ownedTitles", ""); }
    public static long getOwnedAt(Context c) { return sp(c).getLong("ownedAt", 0); }
    public static int getOwnedCount(Context c) { return sp(c).getInt("ownedCount", 0); }

    public static void setOwnedTitles(Context c, String titles, int count) {
        sp(c).edit()
                .putString("ownedTitles", titles == null ? "" : titles)
                .putInt("ownedCount", count)
                .putLong("ownedAt", System.currentTimeMillis())
                .apply();
    }
}