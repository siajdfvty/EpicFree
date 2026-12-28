package com.epicfree.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把一次领取的结果整理成「详情页」数据并存到 Prefs.lastResult：
 * 已领取 / 已入库的条目，以及没有领到的条目和原因。通知点开后由 ResultActivity 展示。
 */
public final class Results {
    private Results() {}

    public static JSONObject save(Context c, String summary, String syncNote, List<Game> runGames) {
        JSONObject root = new JSONObject();
        try {
            Map<String, Game> cachedMap = new LinkedHashMap<>();
            for (Game g : Game.listFromJson(Prefs.getGamesJson(c))) {
                if (g == null || g.id == null || g.id.length() == 0) continue;
                if (g.isCurrent()) cachedMap.put(g.id, g);
            }
            Map<String, Game> runMap = new LinkedHashMap<>();
            if (runGames != null) {
                for (Game g : runGames) {
                    if (g != null && g.id != null && g.id.length() > 0) runMap.put(g.id, g);
                }
            }
            // 保持主页顺序（电脑 → 手游 → 其他限免），本次队列里独有的条目放后面
            Map<String, Game> all = new LinkedHashMap<>(cachedMap);
            for (Map.Entry<String, Game> e : runMap.entrySet()) {
                if (!all.containsKey(e.getKey())) all.put(e.getKey(), e.getValue());
            }
            // 更新本次实际处理过的条目的最近结果（包括同步后确认已入库的）
            for (Map.Entry<String, Game> e : runMap.entrySet()) {
                Game rg = e.getValue();
                String st = rg.status == null ? "" : rg.status;
                if (st.length() == 0 || "running".equals(st) || "notrun".equals(st)) continue;
                if (st.length() > 0 && "existed".equals(Prefs.claimedStatus(c, rg.id)) && !"skipped".equals(st)) {
                    Prefs.setGameResult(c, rg.id, rg.title, "existed", "已入库（Epic 库已确认）");
                } else if ("claimed".equals(st) || "existed".equals(st)) {
                    Prefs.setGameResult(c, rg.id, rg.title, st, rg.statusText == null ? "" : rg.statusText);
                } else if ("skipped".equals(st)) {
                    Prefs.setGameResult(c, rg.id, rg.title, "skipped", rg.statusText == null ? "" : rg.statusText);
                } else if ("submitted".equals(st)) {
                    Prefs.setGameResult(c, rg.id, rg.title, "pending", rg.statusText == null ? "" : rg.statusText);
                } else {
                    Prefs.setGameResult(c, rg.id, rg.title, "failed", rg.statusText == null ? "" : rg.statusText);
                }
            }

            boolean logged = Prefs.getLogin(c) == 1;
            JSONArray items = new JSONArray();
            for (Map.Entry<String, Game> e : all.entrySet()) {
                String id = e.getKey();
                Game cached = e.getValue();
                Game rg = runMap.get(id);
                String st, reason;
                String csNow = logged ? Prefs.claimedStatus(c, id) : "";
                if ("existed".equals(csNow) && (rg == null || !"skipped".equals(rg.status))) {
                    // 同步 Epic 库后确认已入库（即使之前自动流程里失败/超时，也以库为准）
                    st = "existed";
                    reason = "已入库（Epic 库已确认）";
                } else if (rg != null && rg.status != null && rg.status.length() > 0 && !"running".equals(rg.status)) {
                    String rs = rg.status;
                    if ("notrun".equals(rs)) {
                        st = "notrun";
                        reason = rg.statusText == null || rg.statusText.length() == 0 ? "流程提前中止，未尝试" : rg.statusText;
                    } else if ("claimed".equals(rs) || "existed".equals(rs)) {
                        st = "claimed";
                        reason = rg.statusText == null || rg.statusText.length() == 0 ? "领取成功" : rg.statusText;
                    } else if ("skipped".equals(rs)) {
                        st = "skipped";
                        reason = rg.statusText == null || rg.statusText.length() == 0 ? "已跳过" : rg.statusText;
                    } else if ("submitted".equals(rs)) {
                        st = "pending";
                        reason = rg.statusText == null || rg.statusText.length() == 0 ? "已提交领取，等待库同步确认" : rg.statusText;
                    } else {
                        st = "failed";
                        reason = rg.statusText == null || rg.statusText.length() == 0 ? "未完成" : rg.statusText;
                    }
                } else {
                    String cs = logged ? Prefs.claimedStatus(c, id) : "";
                    JSONObject gr = logged ? Prefs.getGameResult(c, id) : null;
                    String gst = gr == null ? "" : gr.optString("st", "");
                    String gtx = gr == null ? "" : gr.optString("text", "");
                    if ("existed".equals(cs)) { st = "existed"; reason = "已在 Epic 库中"; }
                    else if ("claimed".equals(cs)) { st = "claimed"; reason = "本 App 已领取"; }
                    else if (Prefs.isSkipped(c, id)) {
                        st = "unclaimed";
                        String auto = "";
                        if ("skipped".equals(gst) && gtx.length() > 0) {
                            auto = gtx.endsWith("，已跳过") ? gtx.substring(0, gtx.length() - 4) : gtx;
                        }
                        reason = auto.length() > 0 ? "已设为不领取（" + auto + "）" : "已手动设为不领取";
                    }
                    else if (logged && cached.hardRegionBlocked()) { st = "skipped"; reason = "当前账号所在地区不可领，已跳过"; }
                    else if ("skipped".equals(gst)) { st = "skipped"; reason = gtx.length() > 0 ? gtx : "已跳过"; }
                    else if ("pending".equals(gst)) { st = "pending"; reason = gtx.length() > 0 ? gtx : "已提交领取，等待库同步确认"; }
                    else if ("failed".equals(gst)) { st = "failed"; reason = gtx.length() > 0 ? gtx : "未完成"; }
                    else if ("claimed".equals(gst) || "existed".equals(gst)) {
                        st = gst.equals("existed") ? "existed" : "claimed";
                        reason = gtx.length() > 0 ? gtx : "已领取";
                    } else { st = "unclaimed"; reason = "尚未领取"; }
                }
                JSONObject it = new JSONObject();
                it.put("id", id);
                it.put("title", rg != null && rg.title != null && rg.title.length() > 0 ? rg.title : cached.title);
                it.put("kind", cached.kind == null ? (rg != null && rg.kind != null ? rg.kind : "pc") : cached.kind);
                String img = cached.image != null && cached.image.length() > 0 ? cached.image : (rg != null && rg.image != null ? rg.image : "");
                String url = cached.url != null && cached.url.length() > 0 ? cached.url : (rg != null && rg.url != null ? rg.url : "");
                String direct = cached.directUrl != null && cached.directUrl.length() > 0 ? cached.directUrl : (rg != null && rg.directUrl != null ? rg.directUrl : "");
                it.put("image", img);
                it.put("url", url);
                it.put("directUrl", direct);
                it.put("st", st);
                it.put("reason", reason == null ? "" : reason);
                items.put(it);
            }
            root.put("time", (runGames == null && Prefs.getLastRunAt(c) > 0) ? Prefs.getLastRunAt(c) : System.currentTimeMillis());
            root.put("summary", summary == null ? "" : summary);
            root.put("sync", syncNote == null ? "" : syncNote);
            root.put("items", items);
            Prefs.setLastResult(c, root.toString());
        } catch (Exception e) {
            Prefs.log(c, "保存本次领取结果失败：" + e.getClass().getSimpleName() + " " + e.getMessage());
        }
        return root;
    }
}