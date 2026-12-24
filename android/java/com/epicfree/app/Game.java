package com.epicfree.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 一期免费游戏条目。 */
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

    /** 本次运行的临时状态，不持久化 */
    public transient String status = "";
    public transient String statusText = "";

    public boolean isCurrent() {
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
        return g;
    }

    public static String listToJson(List<Game> list) {
        JSONArray a = new JSONArray();
        if (list != null) for (Game g : list) a.put(g.toJson());
        return a.toString();
    }

    /** 当前正在免费、且本机没有「已领取 / 已在库中」记录的条目 */
    public static List<Game> filterTodo(android.content.Context ctx, List<Game> all) {
        List<Game> todo = new ArrayList<>();
        if (all == null) return todo;
        for (Game g : all) {
            if (!g.isCurrent()) continue;
            if (Prefs.claimedStatus(ctx, g.id).length() == 0) todo.add(g);
        }
        return todo;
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