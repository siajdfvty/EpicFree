package com.epicfree.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

/**
 * 「历史限免」数据：assets/free_history.json 里是 2018 年以来 Epic 送过的全部免费游戏（标题、起止时间、封面），
 * 再和本机缓存的当期列表合并；同时按「我的 Epic 订单记录」+「本 App 领取记录」判断每款是已入库还是没接住。
 */
public final class History {
    public static final int ENDED = 0;
    public static final int CURRENT = 1;
    public static final int UPCOMING = 2;

    private static final long DAY = 24L * 3600 * 1000;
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
            InputStream in = c.getApplicationContext().getAssets().open("free_history.json");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            JSONObject root = new JSONObject(new String(bo.toByteArray(), StandardCharsets.UTF_8));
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
        } catch (Exception ignored) {}
        sBundled = out;
    }

    public static String bundledUpdated(Context c) {
        ensureBundled(c);
        return sUpdated;
    }

    // ---------------- 构建列表 ----------------

    public static boolean hasSync(Context c) {
        return Prefs.getOwnedAt(c) > 0;
    }

    /** 内置历史 + 本机缓存/即时的免费游戏列表 → 排好序、算好状态的条目（按开始时间倒序：最新在最上面）。 */
    public static List<Item> build(Context c) {
        ensureBundled(c);
        long now = System.currentTimeMillis();
        List<Item> list = new ArrayList<>(sBundled.size() + 8);
        for (Item t : sBundled) list.add(t.copy());

        // 1. 合并实时列表（当期 / 即将开始）：标题一致、同类别且档期接近的，用实时接口的起止时间和封面覆盖
        //    「其他限免礼包（extra）」不进历史，只留在主页的当期列表
        List<Game> live = Game.listFromJson(Prefs.getGamesJson(c));
        for (Game g : live) {
            if (g == null || g.title == null || g.title.length() == 0 || g.startMs <= 0 || g.endMs <= g.startMs) continue;
            if ("extra".equals(g.kind) || "deal".equals(g.kind)) continue;
            int gk = "mobile".equals(g.kind) ? 1 : 0;
            String nt = norm(g.title);
            Item same = null;
            for (Item it : list) {
                if (it.kind != gk) continue;
                if (Math.abs(it.startMs - g.startMs) > 4 * DAY) continue;
                String ni = norm(it.title);
                if (ni.equals(nt) || ni.contains(nt) || nt.contains(ni)) { same = it; break; }
            }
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

    /** 小写、去重音、去标点、& → and、压缩空格，便于「Epic 订单里的名字」和「历史里的名字」模糊对上。 */
    public static String norm(String s) {
        if (s == null) return "";
        String x;
        try { x = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", ""); }
        catch (Exception e) { x = s; }
        x = x.toLowerCase(Locale.ROOT).replace("&", " and ");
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

    /** 某毫秒时间在指定时区的年份 */
    public static int yearOf(long ms) {
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"), Locale.CHINA);
        cal.setTimeInMillis(ms);
        return cal.get(Calendar.YEAR);
    }
}