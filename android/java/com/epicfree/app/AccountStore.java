package com.epicfree.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 账号与登录会话存储：多账号列表、当前/待切换账号、登录状态、Cookie 快照、账号级数据清理。
 * 原 Prefs 中的账号相关逻辑整体迁到这里，Prefs 保留同名静态入口转发。
 */
final class AccountStore {
    private AccountStore() {}

    // ---------- 登录状态：-1 未知 / 0 未登录 / 1 已登录 ----------
    static int getLogin(Context c) { return Prefs.sp(c).getInt("login", -1); }
    static String getLoginName(Context c) { return Prefs.sp(c).getString("loginName", ""); }

    /** ok=true 时把当前登录绑定到账号；ok=false 只清登录态，不删当前账号的领取记录。 */
    static void setLogin(Context c, boolean ok, String name) {
        if (ok) { onLoginSuccess(c, name); return; }
        // 注意：不动 pendingAccount（切换账号时登录页会先探测到未登录，不能因此把目标账号丢掉）
        SharedPreferences.Editor e = Prefs.sp(c).edit().putInt("login", 0).putString("loginName", "");
        e.apply();
    }

    // ---------- 多账号：accounts = [{id, name}] ----------
    private static JSONArray accountsRaw(Context c) {
        try { return new JSONArray(Prefs.sp(c).getString("accounts", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    private static void saveAccounts(Context c, JSONArray a) {
        Prefs.sp(c).edit().putString("accounts", a.toString()).apply();
    }

    /** 老版本（单账号）数据迁移：把旧 claimed / ownedTitles 归到第一个账号下。 */
    static synchronized void ensureMigrated(Context c) {
        SharedPreferences p = Prefs.sp(c);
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
                } catch (Exception e) {
                    Prefs.log(c, "迁移旧账号记录失败：" + e.getClass().getSimpleName());
                }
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

    static JSONArray getAccounts(Context c) {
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

    static String getCurrentAccountId(Context c) {
        ensureMigrated(c);
        return Prefs.sp(c).getString("currentAccount", "");
    }

    static String getAccountName(Context c, String id) {
        ensureMigrated(c);
        JSONObject o = findAccount(accountsRaw(c), id);
        return o == null ? "" : o.optString("name", "");
    }

    static String getCurrentAccountName(Context c) {
        String id = getCurrentAccountId(c);
        return id.length() == 0 ? "" : getAccountName(c, id);
    }

    static void setCurrentAccount(Context c, String id) {
        ensureMigrated(c);
        Prefs.sp(c).edit().putString("currentAccount", id == null ? "" : id).apply();
    }

    static String getPendingAccount(Context c) { return Prefs.sp(c).getString("pendingAccount", ""); }
    static void setPendingAccount(Context c, String id) { Prefs.sp(c).edit().putString("pendingAccount", id == null ? "" : id).apply(); }

    private static final java.util.regex.Pattern PLACEHOLDER_NAME =
            java.util.regex.Pattern.compile("^账号 \\d+$");

    private static boolean isPlaceholderName(String name) {
        return name != null && PLACEHOLDER_NAME.matcher(name).matches();
    }

    /** 该账号是否已有本机记录或登录快照；占位名账号一旦有数据，就不能再被另一个昵称自动认领改名，否则两个账号会混在一起。 */
    private static boolean hasAccountData(Context c, String id) {
        if (id == null || id.length() == 0) return false;
        SharedPreferences p = Prefs.sp(c);
        String[] prefixes = {"cookies_", "claimed_", "ownedTitles_", "ownedCount_", "ownedAt_", "skipped_",
                "results_", "lastRunAt_", "lastRunSummary_", "lastResult_", "knownIds_"};
        for (String prefix : prefixes) {
            if (p.contains(prefix + id)) return true;
        }
        return false;
    }

    private static void renameAccount(Context c, JSONArray acc, JSONObject o, String name) {
        try {
            if (name == null || name.length() == 0 || name.equals(o.optString("name", ""))) return;
            o.put("name", name);
            saveAccounts(c, acc);
        } catch (Exception e) {
            Prefs.log(c, "重命名账号失败：" + e.getClass().getSimpleName());
        }
    }

    /**
     * 探测到「已登录」时调用：
     *  - 有 pendingAccount → 绑定到它（除非登录昵称明显是另一个账号）
     *  - 否则沿用当前账号 / 按昵称复用 / 新建账号
     */
    static synchronized void onLoginSuccess(Context c, String displayName) {
        ensureMigrated(c);
        SharedPreferences p = Prefs.sp(c);
        String nm = displayName == null ? "" : displayName.trim();
        JSONArray acc = accountsRaw(c);
        String pending = p.getString("pendingAccount", "");
        String id = "";
        if (pending.length() > 0) {
            JSONObject t = findAccount(acc, pending);
            if (t != null) {
                String tn = t.optString("name", "");
                boolean same = nm.length() == 0 || tn.length() == 0 || tn.equalsIgnoreCase(nm)
                        || (isPlaceholderName(tn) && !hasAccountData(c, pending));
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
                // 昵称明显是另一个账号时不覆盖旧账号，按昵称新建/复用（防止直接换号登录把两个账号的记录混在一起）；
                // 占位名只在还没有记录/快照时允许改名认领
                boolean reuse = nm.length() == 0 || cn.length() == 0 || cn.equalsIgnoreCase(nm)
                        || (isPlaceholderName(cn) && !hasAccountData(c, cur));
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
                    } catch (Exception e) {
                        Prefs.log(c, "创建账号记录失败：" + e.getClass().getSimpleName());
                    }
                    saveAccounts(c, acc);
                }
            }
        }
        SharedPreferences.Editor e = p.edit().putInt("login", 1).putString("currentAccount", id).remove("pendingAccount");
        if (nm.length() > 0) e.putString("loginName", nm);
        e.apply();
    }

    /** 退出登录：清登录态；forgetCurrent=true 时同时解除当前账号绑定（账号列表和领取记录都保留）。 */
    static void logout(Context c, boolean forgetCurrent) {
        ensureMigrated(c);
        SharedPreferences.Editor e = Prefs.sp(c).edit().putInt("login", 0).putString("loginName", "").remove("pendingAccount");
        if (forgetCurrent) e.putString("currentAccount", "");
        e.apply();
    }

    // ---------- 按账号隔离的 key 后缀 ----------
    private static final String SCOPE_MIGRATED = "accountScopedPrefsMigrated";

    /** 老版本把上次运行 / 结果详情 / 通知去重存在全局 key；首次升级时归到当时的当前账号。 */
    static synchronized void ensureScopedPrefsMigrated(Context c) {
        SharedPreferences p = Prefs.sp(c);
        if (p.getBoolean(SCOPE_MIGRATED, false)) return;
        ensureMigrated(c);
        String id = p.getString("currentAccount", "");
        if (id == null || id.length() == 0) return;
        SharedPreferences.Editor e = p.edit();
        if (!p.contains("lastRunAt_" + id) && p.contains("lastRunAt"))
            e.putLong("lastRunAt_" + id, p.getLong("lastRunAt", 0));
        if (!p.contains("lastRunSummary_" + id) && p.contains("lastRunSummary"))
            e.putString("lastRunSummary_" + id, p.getString("lastRunSummary", ""));
        if (!p.contains("lastResult_" + id) && p.contains("lastResult"))
            e.putString("lastResult_" + id, p.getString("lastResult", ""));
        if (!p.contains("knownIds_" + id) && p.contains("knownIds"))
            e.putString("knownIds_" + id, p.getString("knownIds", ""));
        e.remove("lastRunAt").remove("lastRunSummary").remove("lastResult").remove("knownIds")
                .putBoolean(SCOPE_MIGRATED, true).apply();
    }

    /** 当前账号的 key 后缀；未绑定账号时返回 "_anon"。 */
    static String scopeSuffix(Context c) {
        ensureMigrated(c);
        ensureScopedPrefsMigrated(c);
        String id = Prefs.sp(c).getString("currentAccount", "");
        return (id == null || id.length() == 0) ? "_anon" : "_" + id;
    }

    /** 当前账号 id；未绑定账号时返回 null（用于只认已绑定账号的记录）。 */
    static String activeAccountId(Context c) {
        ensureMigrated(c);
        String id = Prefs.sp(c).getString("currentAccount", "");
        return (id == null || id.length() == 0) ? null : id;
    }

    // ---------- 账号会话 Cookie 快照 ----------
    static String getCookieSnapshot(Context c, String accountId) {
        if (accountId == null || accountId.length() == 0) return "";
        return Prefs.sp(c).getString("cookies_" + accountId, "");
    }

    static void setCookieSnapshot(Context c, String accountId, String json) {
        if (accountId == null || accountId.length() == 0) return;
        if (json == null || json.length() == 0 || json.equals("{}")) {
            Prefs.sp(c).edit().remove("cookies_" + accountId).apply();
        } else {
            Prefs.sp(c).edit().putString("cookies_" + accountId, json).apply();
        }
    }

    /** 清除单个账号：删除账号条目、该账号的登录 Cookie 快照及在本机的全部领取记录。 */
    static synchronized void deleteAccount(Context c, String accountId) {
        if (accountId == null || accountId.length() == 0) return;
        ensureMigrated(c);
        SharedPreferences p = Prefs.sp(c);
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
    static void clearAllAccounts(Context c) {
        SharedPreferences p = Prefs.sp(c);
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