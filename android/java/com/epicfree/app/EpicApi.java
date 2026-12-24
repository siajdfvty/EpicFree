package com.epicfree.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Epic 免费游戏公开接口（无需登录即可查询当周 / 即将开始的免费游戏）。 */
public final class EpicApi {
    private static final String FREE_API =
            "https://store-site-backend-static-ipv4.ak.epicgames.com/freeGamesPromotions?locale=zh-CN&country=%s&allowCountries=%s";

    private EpicApi() {}

    public static String httpGet(String urlStr, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", Web.DESKTOP_UA);
        c.setRequestProperty("Accept", "application/json,text/plain,*/*");
        c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String body = "";
        if (in != null) {
            try {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                body = new String(bo.toByteArray(), StandardCharsets.UTF_8);
            } finally {
                try { in.close(); } catch (Exception ignored) {}
            }
        }
        c.disconnect();
        if (code != 200) throw new Exception("HTTP " + code);
        return body;
    }

    /** 先查国区，查不到数据再查美区。 */
    public static List<Game> fetchFreeGames(int timeoutMs) throws Exception {
        List<Game> cn = null;
        Exception err = null;
        try {
            cn = parse(httpGet(String.format(FREE_API, "CN", "CN"), timeoutMs));
        } catch (Exception e) {
            err = e;
        }
        if (cn != null && !cn.isEmpty()) return cn;
        try {
            List<Game> us = parse(httpGet(String.format(FREE_API, "US", "US"), timeoutMs));
            if (us != null && !us.isEmpty()) return us;
        } catch (Exception e) {
            if (err == null) err = e;
        }
        if (cn != null) return cn;
        throw err != null ? err : new Exception("接口没有返回数据");
    }

    public static List<Game> parse(String json) throws Exception {
        JSONObject root = new JSONObject(json);
        JSONObject data = root.optJSONObject("data");
        JSONObject store = null;
        if (data != null) {
            JSONObject cat = data.optJSONObject("Catalog");
            if (cat != null) store = cat.optJSONObject("searchStore");
            if (store == null) {
                JSONObject sf = data.optJSONObject("Storefront");
                if (sf != null) store = sf.optJSONObject("StoreSearchStore");
            }
        }
        List<Game> out = new ArrayList<>();
        if (store == null) return out;
        JSONArray els = store.optJSONArray("elements");
        if (els == null) els = store.optJSONArray("results");
        if (els == null) return out;

        long now = System.currentTimeMillis();
        for (int i = 0; i < els.length(); i++) {
            JSONObject e = els.optJSONObject(i);
            if (e == null) continue;
            Game g = new Game();
            g.id = e.optString("id", "");
            g.title = e.optString("title", "");
            g.slug = pickSlug(e);
            if (g.slug.length() == 0) continue;
            g.url = "https://store.epicgames.com/en-US/p/" + g.slug;
            g.image = pickImage(e);
            JSONObject price = e.optJSONObject("price");
            if (price != null) {
                JSONObject tp = price.optJSONObject("totalPrice");
                if (tp != null) {
                    g.originalPrice = tp.optLong("originalPrice", 0) / 100.0;
                    g.currency = tp.optString("currencyCode", "CNY");
                }
            }
            JSONObject promo = e.optJSONObject("promotions");
            long[] win = findFreeWindow(promo, "promotionalOffers", now, true);
            if (win != null) {
                g.startMs = win[0];
                g.endMs = win[1];
                g.upcoming = false;
            } else {
                win = findFreeWindow(promo, "upcomingPromotionalOffers", now, false);
                if (win == null) continue; // 不是免费活动（只是普通打折或从未免费）
                g.startMs = win[0];
                g.endMs = win[1];
                g.upcoming = true;
            }
            // 去重
            boolean dup = false;
            for (Game x : out) if (x.id.equals(g.id)) { dup = true; break; }
            if (!dup) out.add(g);
        }

        Collections.sort(out, new Comparator<Game>() {
            @Override public int compare(Game a, Game b) {
                if (a.upcoming != b.upcoming) return a.upcoming ? 1 : -1;
                if (a.upcoming) return Long.compare(a.startMs, b.startMs);
                return Long.compare(a.endMs, b.endMs);
            }
        });
        return out;
    }

    /**
     * 在 promotions 里找 discountPercentage == 0 的档期。
     * current=true 时要求 now 落在 [start, end)；false 时要求 start > now。
     */
    private static long[] findFreeWindow(JSONObject promo, String key, long now, boolean current) {
        if (promo == null) return null;
        JSONArray groups = promo.optJSONArray(key);
        if (groups == null) return null;
        for (int i = 0; i < groups.length(); i++) {
            JSONObject grp = groups.optJSONObject(i);
            if (grp == null) continue;
            JSONArray offers = grp.optJSONArray("promotionalOffers");
            if (offers == null) continue;
            for (int k = 0; k < offers.length(); k++) {
                JSONObject o = offers.optJSONObject(k);
                if (o == null) continue;
                JSONObject ds = o.optJSONObject("discountSetting");
                if (ds == null || ds.optInt("discountPercentage", -1) != 0) continue;
                long st = parseTime(o.optString("startDate", ""));
                long en = parseTime(o.optString("endDate", ""));
                if (st <= 0 || en <= st) continue;
                if (current ? (now >= st && now < en) : (st > now)) return new long[]{st, en};
            }
        }
        return null;
    }

    private static String pickSlug(JSONObject e) {
        try {
            JSONObject cn = e.optJSONObject("catalogNs");
            if (cn != null) {
                JSONArray m = cn.optJSONArray("mappings");
                if (m != null && m.length() > 0) {
                    String s = m.optJSONObject(0).optString("pageSlug", "");
                    if (okSlug(s)) return s;
                }
            }
            JSONArray om = e.optJSONArray("offerMappings");
            if (om != null && om.length() > 0) {
                String s = om.optJSONObject(0).optString("pageSlug", "");
                if (okSlug(s)) return s;
            }
            String ps = e.optString("productSlug", "");
            if (okSlug(ps)) {
                int slash = ps.indexOf('/');
                return slash > 0 ? ps.substring(0, slash) : ps;
            }
            String us = e.optString("urlSlug", "");
            if (okSlug(us)) return us;
        } catch (Exception ignored) {}
        return "";
    }

    private static boolean okSlug(String s) {
        return s != null && s.length() > 0 && !s.equals("[]") && !s.equals("null") && !s.equals("-") && !s.endsWith("/home");
    }

    private static String pickImage(JSONObject e) {
        try {
            JSONArray imgs = e.optJSONArray("keyImages");
            if (imgs == null) return "";
            String[] prefer = {"OfferImageWide", "DieselStoreFrontWide", "DieselStoreFrontTall", "OfferImageTall", "Thumbnail"};
            for (String type : prefer) {
                for (int i = 0; i < imgs.length(); i++) {
                    JSONObject im = imgs.optJSONObject(i);
                    if (im != null && type.equals(im.optString("type", ""))) return im.optString("url", "");
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    public static long parseTime(String s) {
        if (s == null || s.length() == 0) return 0;
        try { return Instant.parse(s).toEpochMilli(); } catch (Exception ignored) {}
        try { return OffsetDateTime.parse(s).toInstant().toEpochMilli(); } catch (Exception ignored) {}
        return 0;
    }
}