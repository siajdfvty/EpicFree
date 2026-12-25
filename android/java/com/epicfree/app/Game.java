package com.epicfree.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    /** 本次运行的临时状态，不持久化 */
    public transient String status = "";
    public transient String statusText = "";

    public boolean isPc() { return kind == null || kind.length() == 0 || "pc".equals(kind); }

    public boolean isCurrent() {
        if ("extra".equals(kind)) return true;   // 列表本身来自商店「当前免费」专区，没有公开起止时间
        long n = System.currentTimeMillis();
        return !upcoming && startMs > 0 && endMs > startMs && n >= startMs && n < endMs;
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
        } catch (Exception ignored) {}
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
        for (Game g : all) {
            if (!g.isCurrent()) continue;
            if (logged && Prefs.claimedStatus(ctx, g.id).length() > 0) continue;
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
        return new ArrayList<>(map.values());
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
        } catch (Exception ignored) {}
        return out;
    }
}