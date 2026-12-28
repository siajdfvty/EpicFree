package com.epicfree.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 本地存储入口：基础开关、定时/续跑状态、免费游戏缓存、日志。
 * 账号/登录 → AccountStore；按账号隔离的领取数据 → ClaimPrefs；这里保留同名静态转发保持调用方不变。
 */
public final class Prefs {
    private static final String NAME = "epicfree";
    private static volatile SharedPreferences testSp;

    private Prefs() {}

    /** 仅供纯 Java 逻辑测试替换存储实现；正式运行始终为 null。 */
    static void useTestPreferencesForTests(SharedPreferences sp) {
        testSp = sp;
    }

    public static SharedPreferences sp(Context c) {
        SharedPreferences test = testSp;
        if (test != null) return test;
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

    // ---------- 免费游戏列表缓存（电脑 + 安卓手游 + 其他限免 合并存） ----------
    public static String getGamesJson(Context c) { return sp(c).getString("games", "[]"); }
    public static long getGamesAt(Context c) { return sp(c).getLong("gamesAt", 0); }

    public static void setGamesJson(Context c, String json) {
        sp(c).edit().putString("games", json).putLong("gamesAt", System.currentTimeMillis()).apply();
    }

    /**
     * 读缓存 → 合并新数据 → 写回，整段加锁，避免 UI 线程与后台线程同时刷新列表时后写覆盖先写。
     * pc / extras 传 null 表示该类本次获取失败，沿用缓存中的对应类别。
     */
    public static synchronized java.util.List<Game> mergeAndSaveGames(Context c, java.util.List<Game> pc, java.util.List<Game> extras) {
        java.util.List<Game> merged = Game.merge(pc, extras, Game.listFromJson(getGamesJson(c)));
        sp(c).edit().putString("games", Game.listToJson(merged)).putLong("gamesAt", System.currentTimeMillis()).apply();
        // 每次刷新/合并都把 PC 周免、安卓手游写入本地历史归档，换期后仍留在历史限免页
        History.archive(c, merged);
        return merged;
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

    // ---------- 历史限免页「当前免费列表」上次刷新时间 ----------
    public static long getHistoryLiveAt(Context c) { return sp(c).getLong("historyLiveAt", 0); }
    public static void setHistoryLiveAt(Context c, long t) { sp(c).edit().putLong("historyLiveAt", t).apply(); }

    // ---------- 账号 / 登录 / Cookie 快照（转发 AccountStore） ----------
    public static int getLogin(Context c) { return AccountStore.getLogin(c); }
    public static String getLoginName(Context c) { return AccountStore.getLoginName(c); }
    public static void setLogin(Context c, boolean ok, String name) { AccountStore.setLogin(c, ok, name); }

    public static JSONArray getAccounts(Context c) { return AccountStore.getAccounts(c); }
    public static String getCurrentAccountId(Context c) { return AccountStore.getCurrentAccountId(c); }
    public static String getAccountName(Context c, String id) { return AccountStore.getAccountName(c, id); }
    public static String getCurrentAccountName(Context c) { return AccountStore.getCurrentAccountName(c); }
    public static void setCurrentAccount(Context c, String id) { AccountStore.setCurrentAccount(c, id); }
    public static String getPendingAccount(Context c) { return AccountStore.getPendingAccount(c); }
    public static void setPendingAccount(Context c, String id) { AccountStore.setPendingAccount(c, id); }

    public static void onLoginSuccess(Context c, String displayName) { AccountStore.onLoginSuccess(c, displayName); }
    public static void logout(Context c, boolean forgetCurrent) { AccountStore.logout(c, forgetCurrent); }

    public static String getCookieSnapshot(Context c, String accountId) { return AccountStore.getCookieSnapshot(c, accountId); }
    public static void setCookieSnapshot(Context c, String accountId, String json) { AccountStore.setCookieSnapshot(c, accountId, json); }
    public static void deleteAccount(Context c, String accountId) { AccountStore.deleteAccount(c, accountId); }
    public static void clearAllAccounts(Context c) { AccountStore.clearAllAccounts(c); }

    // ---------- 按账号隔离的领取记录（转发 ClaimPrefs） ----------
    public static JSONObject getClaimed(Context c) { return ClaimPrefs.getClaimed(c); }
    public static void markClaimed(Context c, String id, String title, String st) { ClaimPrefs.markClaimed(c, id, title, st); }
    public static String claimedStatus(Context c, String id) { return ClaimPrefs.claimedStatus(c, id); }

    public static String getOwnedTitles(Context c) { return ClaimPrefs.getOwnedTitles(c); }
    public static long getOwnedAt(Context c) { return ClaimPrefs.getOwnedAt(c); }
    public static int getOwnedCount(Context c) { return ClaimPrefs.getOwnedCount(c); }
    public static void setOwnedTitles(Context c, String titles, int count) { ClaimPrefs.setOwnedTitles(c, titles, count); }

    public static boolean isSkipped(Context c, String id) { return ClaimPrefs.isSkipped(c, id); }
    public static java.util.Set<String> getSkippedIds(Context c) { return ClaimPrefs.getSkippedIds(c); }
    public static void setSkipped(Context c, String id, boolean skipped) { ClaimPrefs.setSkipped(c, id, skipped); }

    public static java.util.Set<String> ownedNormSet(Context c) { return ClaimPrefs.ownedNormSet(c); }
    public static boolean isOwnedInLibrary(Context c, String title) { return ClaimPrefs.isOwnedInLibrary(c, title, ""); }
    public static boolean isOwnedInLibrary(Context c, String title, String kind) { return ClaimPrefs.isOwnedInLibrary(c, title, kind); }

    public static JSONObject getGameResults(Context c) { return ClaimPrefs.getGameResults(c); }
    public static void setGameResult(Context c, String id, String title, String st, String text) { ClaimPrefs.setGameResult(c, id, title, st, text); }
    public static JSONObject getGameResult(Context c, String id) { return ClaimPrefs.getGameResult(c, id); }

    public static String getKnownIds(Context c) { return ClaimPrefs.getKnownIds(c); }
    public static void setKnownIds(Context c, String v) { ClaimPrefs.setKnownIds(c, v); }

    public static void setLastRun(Context c, String summary) { ClaimPrefs.setLastRun(c, summary); }
    public static long getLastRunAt(Context c) { return ClaimPrefs.getLastRunAt(c); }
    public static String getLastRunSummary(Context c) { return ClaimPrefs.getLastRunSummary(c); }
    public static void setLastResult(Context c, String json) { ClaimPrefs.setLastResult(c, json); }
    public static String getLastResult(Context c) { return ClaimPrefs.getLastResult(c); }
}