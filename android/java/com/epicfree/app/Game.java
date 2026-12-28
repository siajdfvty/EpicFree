package com.epicfree.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 一期免费条目（电脑游戏 / 安卓手游 / 其他限免礼包）。 */
public class Game {
    public String id = "";
    public String title = "";
    public String slug = "";
    public String url = "";
    public String image = "";
    public String currency = "CNY";
    public double originalPrice = 0;
    public long startMs = 0;
    public long endMs = 0;
    public boolean upcoming = false;
    /** pc = 电脑游戏（Epic 每周喜加一）；mobile = 安卓手游；extra = 其他限免（礼包 / DLC / 附加内容） */
    public String kind = "pc";
    public String platform = "";
    /** 该账号所在地区（国区）可能不可领（礼品有国家/地区黑名单） */
    public boolean regionBlocked = false;
    /** 手游的直接下单链接（/purchase?offers=1-...），没有就为空，走商品页「获取」流程 */
    public String directUrl = "";
    /** 该条目最近一次被实时接口确认存在的时间（用于让探测失败时的「其他限免」缓存不会无限期保留） */
    public long seenMs = 0;

    /** 本次运行的临时状态，不持久化 */
    public transient String status = "";
    public transient String statusText = "";

    public boolean isPc() { return kind == null || kind.length() == 0 || "pc".equals(kind); }

    /**
     * 是否可以直接按地区标记静态跳过。
     * 电脑周免的 regionBlocked 只是「国区可能不可领」的提示，可能受 CN 接口波动或账号实际区域影响，
     * 必须让领取流程打开商店页确认：In Library 记已入库，页面确实地区不可用再跳过并设为不领取。
     */
    public boolean hardRegionBlocked() { return regionBlocked && !isPc(); }

    /** 标题归一化：统一全角/半角、转小写并去掉空格和标点，避免同名漏判。 */
    public static String titleKey(String title) {
        if (title == null) return "";
        String s = title;
        try { s = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC); } catch (Exception e) { Util.warn("Game", e); }
        s = s.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c)) sb.append(c);
        }
        return sb.toString();
    }

    /** 页面 slug 归一化：去查询串、首尾斜杠，并只保留第一段路径。 */
    public static String slugKey(String slug) {
        if (slug == null) return "";
        String s = slug.trim().toLowerCase(Locale.ROOT);
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        int h = s.indexOf('#');
        if (h >= 0) s = s.substring(0, h);
        while (s.startsWith("/")) s = s.substring(1);
        int slash = s.indexOf('/');
        if (slash > 0) s = s.substring(0, slash);
        return s;
    }

    /** 跨来源去重：同一游戏同时出现在周免/手游/礼包与发行商限免时，保留前者，剔除发行商限免里的重复项。 */
    public static List<Game> dedupeCrossSource(List<Game> list) {
        if (list == null) return new ArrayList<>();
        if (list.isEmpty()) return list;
        Set<String> keepTitle = new HashSet<>();
        Set<String> keepSlug = new HashSet<>();
        for (Game g : list) {
            if (g == null || "deal".equals(g.kind)) continue;
            String tk = titleKey(g.title);
            String sk = slugKey(g.slug);
            if (tk.length() > 0) keepTitle.add(tk);
            if (sk.length() > 0) keepSlug.add(sk);
        }
        List<Game> out = new ArrayList<>();
        for (Game g : list) {
            if (g == null) continue;
            if ("deal".equals(g.kind)) {
                String tk = titleKey(g.title);
                String sk = slugKey(g.slug);
                if ((tk.length() > 0 && keepTitle.contains(tk))
                        || (sk.length() > 0 && keepSlug.contains(sk))) continue;
                if (tk.length() > 0) keepTitle.add(tk);
                if (sk.length() > 0) keepSlug.add(sk);
            }
            out.add(g);
        }
        return out;
    }

    public boolean isCurrent() {
        long n = System.currentTimeMillis();
        if ("extra".equals(kind)) {
            // Epic 加码好礼有活动截止时间（EpicAutoClaim 的 extrasEnd）；有截止时间就按截止时间判断
            // 不再要求 n >= startMs：部分来源的 startMs 只是抓取时刻，系统时钟往回调后不能因此把仍在有效期内的条目藏掉
            // endMs 可能早于 startMs（页面给出的截止日期已经过去），同样按截止时间判断，到点即下线
            if (notStartedYet(n)) return false;
            if (endMs > 0) return n < endMs;
            // 其他限免没有公开结束时间；实时确认过的条目最多保留 14 天，避免探测失败时旧缓存永久留在主页
            return seenMs <= 0 || n - seenMs <= 14L * 24 * 3600 * 1000;
        }
        if ("pc".equals(kind) || kind == null || kind.length() == 0) {
            // 官方周免的 startMs/endMs 是活动真实起止时间，仍要求已经开始
            return !upcoming && startMs > 0 && endMs > startMs && n >= startMs && n < endMs;
        }
        // deal（发行商限免）/ mobile（手游）：startMs 可能取自抓取时刻，只按结束时间判断是否仍在本期；
        // 但若 startMs 明确晚于抓取时刻（接口给出的未来档期），开始前不能算当前可领。
        if (notStartedYet(n)) return false;
        return !upcoming && endMs > 0 && n < endMs;
    }

    /** startMs 明确晚于抓取时刻 seenMs 且尚未到点：说明这是未来的预约档期，而不是抓取时刻的兜底值。 */
    private boolean notStartedYet(long now) {
        return startMs > 0 && now < startMs && startMs > seenMs;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("title", title);
            o.put("slug", slug);
            o.put("url", url);
            o.put("image", image);
            o.put("currency", currency);
            o.put("originalPrice", originalPrice);
            o.put("startMs", startMs);
            o.put("endMs", endMs);
            o.put("upcoming", upcoming);
            o.put("kind", kind == null ? "pc" : kind);
            o.put("platform", platform == null ? "" : platform);
            o.put("regionBlocked", regionBlocked);
            o.put("directUrl", directUrl == null ? "" : directUrl);
            o.put("seenMs", seenMs);
        } catch (Exception e) { Util.warn("Game", e); }
        return o;
    }

    public static Game fromJson(JSONObject o) {
        Game g = new Game();
        if (o == null) return g;
        g.id = o.optString("id", "");
        g.title = o.optString("title", "");
        g.slug = o.optString("slug", "");
        g.url = o.optString("url", "");
        g.image = o.optString("image", "");
        g.currency = o.optString("currency", "CNY");
        g.originalPrice = o.optDouble("originalPrice", 0);
        g.startMs = o.optLong("startMs", 0);
        g.endMs = o.optLong("endMs", 0);
        g.upcoming = o.optBoolean("upcoming", false);
        g.kind = o.optString("kind", "pc");
        g.platform = o.optString("platform", "");
        g.regionBlocked = o.optBoolean("regionBlocked", false);
        g.directUrl = o.optString("directUrl", "");
        g.seenMs = o.optLong("seenMs", 0);
        return g;
    }

    public static String listToJson(List<Game> list) {
        JSONArray a = new JSONArray();
        if (list != null) for (Game g : list) a.put(g.toJson());
        return a.toString();
    }

    /**
     * 当前正在免费、且本账号没有「已领取 / 已在库中」记录的条目。
     * 未登录时不套用任何账号的领取记录（修复：退出登录后仍提示「都已领取过」）。
     */
    public static List<Game> filterTodo(android.content.Context ctx, List<Game> all) {
        List<Game> todo = new ArrayList<>();
        if (all == null) return todo;
        boolean logged = Prefs.getLogin(ctx) == 1;
        Set<String> pcConflictKeys = logged ? History.pcConflictKeys(all) : new HashSet<>();
        Set<String> ownedSet = logged ? Prefs.ownedNormSet(ctx) : new HashSet<>();
        for (Game g : all) {
            if (!g.isCurrent()) continue;
            if (Prefs.isSkipped(ctx, g.id)) continue;   // 用户选择了「不领取」
            if (logged && g.hardRegionBlocked()) continue;    // 登录后确认当前账号所在地区不可领的礼包，自动跳过（PC 周免交给商店页实际确认）
            if (logged && (Prefs.claimedStatus(ctx, g.id).length() > 0
                    || History.matchesRemoteForGame(g, ownedSet, pcConflictKeys))) continue;
            todo.add(g);
        }
        return todo;
    }

    /**
     * 合并「电脑游戏（实时/缓存）」+「手游 & 其他限免（探测/缓存）」：同 id 以新数据为准，电脑在前、手游/礼包在后。
     * pc / extras 传 null 表示该类本次获取失败，沿用 cached 中对应类别的数据。
     */
    public static List<Game> merge(List<Game> pc, List<Game> extras, List<Game> cached) {
        Map<String, Game> map = new LinkedHashMap<>();
        if (pc != null) {
            for (Game g : pc) if (g != null && g.id != null && g.id.length() > 0) map.put(g.id, g);
        } else if (cached != null) {
            for (Game g : cached) if (g != null && g.isPc() && g.id != null && g.id.length() > 0) map.put(g.id, g);
        }
        if (extras != null) {
            for (Game g : extras) if (g != null && g.id != null && g.id.length() > 0) map.put(g.id, g);
        } else if (cached != null) {
            for (Game g : cached) if (g != null && !g.isPc() && g.id != null && g.id.length() > 0) map.put(g.id, g);
        }
        return dedupeCrossSource(new ArrayList<>(map.values()));
    }

    public static List<Game> listFromJson(String s) {
        List<Game> out = new ArrayList<>();
        if (s == null || s.length() == 0) return out;
        try {
            JSONArray a = new JSONArray(s);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) out.add(fromJson(o));
            }
        } catch (Exception e) { Util.warn("Game", e); }
        return out;
    }
}