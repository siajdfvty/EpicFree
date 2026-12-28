package com.epicfree.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

/**
 * 「历史限免」数据：三部分合并——assets/free_history.json 内置历史、本机 App 私有存储里的自动归档、
 * 当前缓存的免费列表。每次刷新/合并列表时会把 PC 周免、安卓手游写入本地归档，换期后仍留在历史页。
 * 同时按「我的 Epic 订单记录」+「本 App 领取记录」判断每款是已入库还是没接住。
 */
public final class History {
    public static final int ENDED = 0;
    public static final int CURRENT = 1;
    public static final int UPCOMING = 2;

    private static final long DAY = 24L * 3600 * 1000;
    /** 本地自动归档在 App 私有 SharedPreferences 里的 key（全局一份，不随账号隔离，也不随清空账号删除） */
    private static final String ARCHIVE_KEY = "historyArchive";
    private static List<Item> sBundled;
    private static String sUpdated = "";

    private History() {}

    public static final class Item {
        public String title = "";
        public long startMs = 0;
        public long endMs = 0;
        public String img = "";
        /** 商城商品页链接（当期实时列表合并进来的有精确链接；老历史条目为空，由页面用商店搜索页兜底） */
        public String url = "";
        /** 0 = 电脑游戏；1 = 安卓手游喜加一 */
        public int kind = 0;

        // 运行时状态，不落盘
        public int state = ENDED;
        public boolean owned = false;
        public boolean ownedLocal = false;
        public boolean ownedRemote = false;

        Item copy() {
            Item x = new Item();
            x.title = title; x.startMs = startMs; x.endMs = endMs; x.img = img; x.url = url; x.kind = kind;
            return x;
        }
    }

    // ---------------- 资源读取 ----------------

    private static synchronized void ensureBundled(Context c) {
        if (sBundled != null) return;
        List<Item> out = new ArrayList<>();
        try {
            String raw = Util.readAsset(c, "free_history.json");
            if (raw.isEmpty()) { sBundled = out; return; }
            JSONObject root = new JSONObject(raw);
            sUpdated = root.optString("updated", "");
            JSONArray arr = root.optJSONArray("items");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONArray a = arr.optJSONArray(i);
                    if (a == null || a.length() < 3) continue;
                    Item it = new Item();
                    it.title = a.optString(0, "");
                    it.startMs = a.optLong(1, 0);
                    it.endMs = a.optLong(2, 0);
                    it.img = a.optString(3, "");
                    it.kind = a.optInt(4, 0);   // 旧数据没有第 5 项：按电脑游戏处理
                    if (it.title.length() > 0 && it.startMs > 0 && it.endMs > it.startMs) out.add(it);
                }
            }
        } catch (Exception e) { Util.warn("History", e); }
        sBundled = out;
    }

    public static String bundledUpdated(Context c) {
        ensureBundled(c);
        return sUpdated;
    }

    /** 历史页显示的「数据更新到」：内置数据日期和本地归档里最新一条的开始日期取较新的。 */
    public static String latestUpdated(Context c) {
        ensureBundled(c);
        String best = sUpdated == null ? "" : sUpdated;
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA);
        fmt.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        for (Item it : loadArchive(c)) {
            if (it.startMs <= 0) continue;
            String d = fmt.format(new Date(it.startMs));
            if (d.compareTo(best) > 0) best = d;
        }
        return best;
    }

    // ---------------- 本地自动归档（App 私有存储） ----------------

    /**
     * 把当前免费列表里的 PC 周免、安卓手游写入本地历史归档。
     * 不归档还没开始的档期（避免 Mystery Game 占位标题污染历史）、礼包/DLC（extra）和发行商限免（deal）。
     * 去重：同类别 + 标题（归一化后按同名规则）+ 开始时间相差不超过 4 天。
     *
     * @return 新增或补全字段的条数；没有变化时不写盘
     */
    static synchronized int archive(Context c, List<Game> games) {
        if (games == null || games.isEmpty()) return 0;
        List<Item> archived = loadArchive(c);
        long now = System.currentTimeMillis();
        int changed = 0;
        for (Game g : games) {
            if (!eligibleForArchive(g, now)) continue;
            int kind = "mobile".equals(g.kind) ? 1 : 0;
            String nt = norm(g.title);
            Item same = findSame(archived, kind, nt, g.startMs);
            if (same != null) {
                boolean dirty = false;
                if (isEmpty(same.img) && !isEmpty(g.image)) { same.img = g.image; dirty = true; }
                if (isEmpty(same.url) && !isEmpty(g.url)) { same.url = g.url; dirty = true; }
                if (dirty) changed++;
            } else {
                Item it = new Item();
                it.title = g.title.trim();
                it.startMs = g.startMs;
                it.endMs = g.endMs;
                it.img = g.image == null ? "" : g.image;
                it.url = g.url == null ? "" : g.url;
                it.kind = kind;
                archived.add(it);
                changed++;
            }
        }
        if (changed > 0) saveArchive(c, archived);
        return changed;
    }

    private static boolean eligibleForArchive(Game g, long now) {
        if (g == null || g.title == null || g.title.trim().length() == 0) return false;
        if ("extra".equals(g.kind) || "deal".equals(g.kind)) return false;
        if (!(g.isPc() || "mobile".equals(g.kind))) return false;
        if (g.startMs <= 0 || g.endMs <= g.startMs) return false;
        // 只归档已经开始的条目；即将开始的占位档期等真正上线后的刷新再记
        return g.startMs <= now;
    }

    private static boolean isEmpty(String s) { return s == null || s.length() == 0; }

    private static boolean isValidItem(Item it) {
        return it != null && !isEmpty(it.title) && it.startMs > 0 && it.endMs > it.startMs;
    }

    static synchronized List<Item> loadArchive(Context c) {
        List<Item> out = new ArrayList<>();
        try {
            String raw = Prefs.sp(c).getString(ARCHIVE_KEY, "");
            if (raw == null || raw.length() == 0) return out;
            JSONObject root = new JSONObject(raw);
            JSONArray arr = root.optJSONArray("items");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONArray a = arr.optJSONArray(i);
                if (a == null || a.length() < 3) continue;
                Item it = new Item();
                it.title = a.optString(0, "");
                it.startMs = a.optLong(1, 0);
                it.endMs = a.optLong(2, 0);
                it.img = a.optString(3, "");
                it.url = a.optString(4, "");
                it.kind = a.optInt(5, 0);
                if (isValidItem(it)) out.add(it);
            }
        } catch (Exception e) { Util.warn("History", e); }
        return out;
    }

    private static void saveArchive(Context c, List<Item> list) {
        try {
            JSONArray arr = new JSONArray();
            for (Item it : list) {
                JSONArray a = new JSONArray();
                a.put(it.title);
                a.put(it.startMs);
                a.put(it.endMs);
                a.put(it.img == null ? "" : it.img);
                a.put(it.url == null ? "" : it.url);
                a.put(it.kind);
                arr.put(a);
            }
            JSONObject root = new JSONObject();
            root.put("v", 1);
            root.put("items", arr);
            Prefs.sp(c).edit().putString(ARCHIVE_KEY, root.toString()).apply();
        } catch (Exception e) { Util.warn("History", e); }
    }

    /** 本地归档测试/诊断用：当前归档条数。 */
    static int archiveCount(Context c) {
        return loadArchive(c).size();
    }

    /** 归档或实时合并时判断「是否同一条限免」：同类别 + 起始时间相差 ≤4 天 + 标题同名规则。 */
    private static Item findSame(List<Item> list, int kind, String normTitle, long startMs) {
        if (list == null || startMs <= 0) return null;
        for (Item it : list) {
            if (it == null || it.kind != kind) continue;
            if (Math.abs(it.startMs - startMs) > 4 * DAY) continue;
            if (sameTitleLoose(norm(it.title), normTitle)) return it;
        }
        return null;
    }

    /** 把本地归档合并进列表：内置/已有条目同一条时只补空字段，不覆盖已有起止时间和封面。 */
    static void mergeArchivedInto(List<Item> list, List<Item> archive) {
        if (list == null || archive == null) return;
        for (Item it : archive) {
            if (!isValidItem(it)) continue;
            Item same = findSame(list, it.kind, norm(it.title), it.startMs);
            if (same != null) {
                if (isEmpty(same.img) && !isEmpty(it.img)) same.img = it.img;
                if (isEmpty(same.url) && !isEmpty(it.url)) same.url = it.url;
            } else {
                list.add(it.copy());
            }
        }
    }

    // ---------------- 构建列表 ----------------

    public static boolean hasSync(Context c) {
        return Prefs.getOwnedAt(c) > 0;
    }

    /** 内置历史 + 本地自动归档 + 本机缓存/即时的免费游戏列表 → 排好序、算好状态的条目（按开始时间倒序：最新在最上面）。 */
    public static List<Item> build(Context c) {
        ensureBundled(c);
        long now = System.currentTimeMillis();
        List<Item> list = new ArrayList<>(sBundled.size() + 16);
        for (Item t : sBundled) list.add(t.copy());

        // 0. 合并本地自动归档：以前刷新时记下的 PC 周免 / 安卓手游，换期后仍保留
        mergeArchivedInto(list, loadArchive(c));

        // 1. 合并实时列表（当期 / 即将开始）：标题一致、同类别且档期接近的，用实时接口的起止时间和封面覆盖
        //    「其他限免礼包（extra）」不进历史，只留在主页的当期列表
        List<Game> live = Game.listFromJson(Prefs.getGamesJson(c));
        // 兼容旧版升级：先把缓存里已经开始的当期条目补记进本地归档，再合并展示
        archive(c, live);
        for (Game g : live) {
            if (g == null || g.title == null || g.title.length() == 0 || g.startMs <= 0 || g.endMs <= g.startMs) continue;
            if ("extra".equals(g.kind) || "deal".equals(g.kind)) continue;
            int gk = "mobile".equals(g.kind) ? 1 : 0;
            String nt = norm(g.title);
            Item same = findSame(list, gk, nt, g.startMs);
            if (same != null) {
                same.startMs = g.startMs;
                same.endMs = g.endMs;
                if (g.image != null && g.image.length() > 0) same.img = g.image;
                if (g.url != null && g.url.length() > 0) same.url = g.url;
            } else {
                Item it = new Item();
                it.title = g.title;
                it.startMs = g.startMs;
                it.endMs = g.endMs;
                it.img = g.image == null ? "" : g.image;
                it.url = g.url == null ? "" : g.url;
                it.kind = gk;
                list.add(it);
            }
        }

        // 2. 我的库：Epic 订单历史（同步得到）+ 本 App 的领取记录
        boolean synced = hasSync(c);
        Set<String> remote = new HashSet<>();
        String ot = Prefs.getOwnedTitles(c);
        if (ot != null && ot.length() > 0) {
            for (String line : ot.split("\n")) {
                String n = norm(line);
                if (n.length() > 0) remote.add(n);
            }
        }
        Set<String> local = new HashSet<>();
        JSONObject claimed = Prefs.getClaimed(c);
        Iterator<String> ks = claimed.keys();
        while (ks.hasNext()) {
            JSONObject v = claimed.optJSONObject(ks.next());
            if (v != null) {
                String n = norm(v.optString("title", ""));
                if (n.length() > 0) local.add(n);
            }
        }
        for (Game g : live) {
            if (g != null && g.id != null && Prefs.claimedStatus(c, g.id).length() > 0) {
                String n = norm(g.title);
                if (n.length() > 0) local.add(n);
            }
        }

        for (Item it : list) {
            String nt = norm(it.title);
            it.ownedLocal = matches(nt, local);
            it.ownedRemote = synced && matches(nt, remote);
            it.owned = it.ownedLocal || it.ownedRemote;
            it.state = now < it.startMs ? UPCOMING : (now < it.endMs ? CURRENT : ENDED);
        }

        Collections.sort(list, new Comparator<Item>() {
            @Override public int compare(Item a, Item b) {
                return Long.compare(b.startMs, a.startMs);
            }
        });
        return list;
    }

    // ---------------- 标题归一化 & 匹配 ----------------

    /**
     * 合并实时列表与内置历史时的同名判断：完全相等、去掉版本后缀后相等，
     * 或短标题长度至少 10 个字符且按完整词被长标题包含（避免 "Control" 误吞 "Control 2" 这类短标题）。
     */
    static boolean sameTitleLoose(String a, String b) {
        if (a == null || b == null) return false;
        if (a.equals(b)) return true;
        String ab = baseTitle(a), bb = baseTitle(b);
        if (ab.length() > 0 && ab.equals(bb)) return true;
        String shorter = a.length() <= b.length() ? a : b;
        String longer = a.length() <= b.length() ? b : a;
        if (shorter.length() < 10) return false;
        return (" " + longer + " ").contains(" " + shorter + " ");
    }

    /** 去掉当前周期手游标题末尾的平台标记（避免「Calico（Android）」对不上订单里的「Calico」）。 */
    private static String stripPlatformSuffix(String s) {
        if (s == null) return "";
        String t = s.trim();
        String lower = t.toLowerCase(Locale.ROOT);
        String[] suffixes = {"（android）", "（ios）", "(android)", "(ios)"};
        for (String suffix : suffixes) {
            if (lower.endsWith(suffix)) {
                return t.substring(0, t.length() - suffix.length()).trim();
            }
        }
        return t;
    }

    /** 小写、去重音、去标点、& → and、压缩空格，便于「Epic 订单里的名字」和「历史里的名字」模糊对上。 */
    public static String norm(String s) {
        if (s == null) return "";
        s = stripPlatformSuffix(s);
        String x;
        try { x = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", ""); }
        catch (Exception e) { x = s; }
        x = x.toLowerCase(Locale.ROOT).replace("&", " and ")
                // 撇号直接去掉而不是变空格，让 Collector's Edition 归一化成 collectors edition，能对上基础版后缀表
                .replace("'", "").replace("\u2019", "").replace("\u2018", "").replace("`", "").replace("\u02BC", "");
        x = x.replaceAll("[^\\p{L}\\p{N}]+", " ");
        return x.trim().replaceAll("\\s+", " ");
    }

    /**
     * 可安全忽略的版本后缀（长后缀必须排在短后缀前面，例如先去掉 digital deluxe edition 再去掉 deluxe edition）。
     * 只剥离版本尾缀，不做任意包含匹配，避免「Tomb Raider」误命中「Rise of the Tomb Raider」。
     */
    private static final String[] EDITION_SUFFIXES = new String[]{
            "game of the year edition", "goty edition", "digital deluxe edition",
            "deluxe edition", "ultimate edition", "complete edition", "definitive edition",
            "gold edition", "enhanced edition", "premium edition", "collectors edition",
            "collector edition", "anniversary edition", "day one edition",
            "standard edition", "digital edition", "launch edition"
    };

    private static String baseTitle(String normalized) {
        if (normalized == null || normalized.length() == 0) return "";
        String s = normalized;
        boolean stripped = true;
        while (stripped) {
            stripped = false;
            for (String suffix : EDITION_SUFFIXES) {
                if (s.length() > suffix.length() + 1 && s.endsWith(" " + suffix)) {
                    s = s.substring(0, s.length() - suffix.length() - 1).trim();
                    stripped = true;
                    break;
                }
            }
        }
        return s;
    }

    /** 归一化后的历史标题，是否命中「我拥有的游戏」集合（完全相等，或去掉标准/豪华等版本后缀后相等）。 */
    public static boolean matches(String nt, Set<String> owned) {
        if (nt == null || nt.length() == 0 || owned == null || owned.isEmpty()) return false;
        if (owned.contains(nt)) return true;
        String ntBase = baseTitle(nt);
        if (ntBase.length() == 0) return false;
        for (String o : owned) {
            if (o == null || o.length() == 0) continue;
            if (ntBase.equals(baseTitle(o))) return true;
        }
        return false;
    }

    /**
     * extra / deal 条目的保守补充匹配：精确匹配失败后，仅当「完整条目名」按词边界包含在订单标题中才命中。
     * 要求条目名足够长（≥10 字符，且至少 2 个词或 ≥14 字符），避免把基础游戏短标题误当成礼包 / DLC。
     * 参数均需先经过 norm()。
     */
    public static boolean matchesLoose(String nt, Set<String> owned) {
        if (nt == null || nt.length() < 10 || owned == null || owned.isEmpty()) return false;
        int words = 1;
        for (int i = 0; i < nt.length(); i++) if (nt.charAt(i) == ' ') words++;
        if (words < 2 && nt.length() < 14) return false;
        String needle = " " + nt + " ";
        for (String o : owned) {
            if (o == null || o.length() <= nt.length()) continue;
            if ((" " + o + " ").contains(needle)) return true;
        }
        return false;
    }

    /**
     * 按条目类型判断是否已在 Epic 库中：
     * PC / 手游沿用精确匹配（手游标题的平台后缀已在 norm 中去掉）；
     * extra / deal 额外允许保守的「订单标题包含完整条目名」匹配，仅用于主页 / 同步对账，不进历史页。
     */
    public static boolean matchesForKind(String title, String kind, Set<String> owned) {
        String nt = norm(title);
        if (matches(nt, owned)) return true;
        return ("extra".equals(kind) || "deal".equals(kind)) && matchesLoose(nt, owned);
    }

    /** 同名歧义比较键：忽略平台后缀与版本后缀后的标题，用来判断当期是否同时存在 PC 与手游条目。 */
    public static String conflictKey(String title) {
        String n = norm(title);
        String b = baseTitle(n);
        return b.length() > 0 ? b : n;
    }

    /** 当前列表里 PC 条目的比较键集合（用于同名 PC / 手游歧义保护）。 */
    public static Set<String> pcConflictKeys(List<Game> games) {
        Set<String> keys = new HashSet<>();
        if (games == null) return keys;
        for (Game g : games) {
            if (g == null || !g.isPc()) continue;
            String k = conflictKey(g.title);
            if (k.length() > 0) keys.add(k);
        }
        return keys;
    }

    /**
     * 按条目判断远程订单标题匹配（已入库）：
     * 手游条目若当前列表同时存在同名 PC 条目，则不靠订单标题猜（只认本机 claimedStatus），避免把安卓版误标已入库并跳过；
     * 其余沿用 matchesForKind（PC / 手游严格匹配，extra / deal 保守包含匹配）。
     */
    public static boolean matchesRemoteForGame(Game g, Set<String> owned, Set<String> pcConflictKeys) {
        if (g == null) return false;
        if ("mobile".equals(g.kind) && pcConflictKeys != null && !pcConflictKeys.isEmpty()
                && pcConflictKeys.contains(conflictKey(g.title))) {
            return false;
        }
        return matchesForKind(g.title, g.kind, owned);
    }

    /** 某毫秒时间在指定时区的年份 */
    public static int yearOf(long ms) {
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"), Locale.CHINA);
        cal.setTimeInMillis(ms);
        return cal.get(Calendar.YEAR);
    }
}