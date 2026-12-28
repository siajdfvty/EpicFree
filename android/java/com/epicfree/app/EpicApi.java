package com.epicfree.app;

import android.net.Uri;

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
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Epic 公开数据接口（与 EpicAutoClaim 完全一致，全部为匿名只读查询）：
 *  1) 官方周免  freeGamesPromotions（CN + US 两个口径合并；只在 US 口径出现的条目标 regionBlocked）
 *  2) 手游限免  egs-platform-service discover/home 的 freeGame 货架（US + CN 两个口径合并）
 *  3) 0 元促销  store.epicgames.com/graphql 的 searchStore(onSale + 价格区间 [0,0])（CN + US + HK 三个口径合并）
 *  4) Epic 加码好礼  epic-extras 活动页 HTML 内嵌的 offers
 * 2)~4) 由隐藏 WebView 在商店同源页面里 fetch（见 ExtrasProbe / assets/extras_probe.js），本类只负责组装请求与解析回传结果。
 */
public final class EpicApi {
    public static final String FREE_GAMES_API =
            "https://store-site-backend-static-ipv4.ak.epicgames.com/freeGamesPromotions"
                    + "?locale=zh-CN&country=CN&allowCountries=CN";
    public static final String FREE_GAMES_US_API =
            "https://store-site-backend-static-ipv4.ak.epicgames.com/freeGamesPromotions"
                    + "?locale=zh-CN&country=US&allowCountries=US";

    public static final String STORE_BASE = "https://store.epicgames.com/en-US";

    /** 0 元促销查询：与 EpicAutoClaim 的 SALES_QUERY 一致。 */
    public static final String SALES_QUERY = "query searchStoreQuery($count: Int, $start: Int, $country: String!) {"
            + " Catalog { searchStore(onSale: true, priceRange: \"[0, 0]\", count: $count, start: $start,"
            + " sortBy: \"currentPrice\", sortDir: \"ASC\", country: $country) { elements {"
            + " title description offerType productSlug countriesBlacklist categories { path }"
            + " offerMappings { pageSlug pageType }"
            + " catalogNs { mappings(pageType: \"productHome\") { pageSlug pageType } }"
            + " keyImages { type url }"
            + " price(country: $country) { totalPrice { discountPrice originalPrice currencyCode fmtPrice { originalPrice } } lineOffers { appliedRules { endDate } } }"
            + " promotions { promotionalOffers { promotionalOffers { startDate endDate discountSetting { discountPercentage } } } }"
            + " } paging { count total } } } }";

    public static final String SALES_COUNTRY = "CN";

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/131.0.0.0 Safari/537.36";

    private EpicApi() {}

    public static class BridgeResult {
        public final List<Game> games = new ArrayList<>();
        public final List<String> errors = new ArrayList<>();
        public String salesErr = "";
        public String mobileErr = "";
        public String extrasErr = "";
    }

    public static String httpGet(String urlStr, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setConnectTimeout(Math.min(timeoutMs, 15000));
        c.setReadTimeout(Math.min(timeoutMs, 20000));
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept", "application/json");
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
                try { in.close(); } catch (Exception e) { Util.warn("EpicApi", e); }
            }
        }
        c.disconnect();
        if (code != 200) throw new Exception("HTTP " + code);
        return body;
    }

    /** GraphQL 请求体（JSON 字符串）的 JS 字面量，供 assets/extras_probe.js 内嵌使用。 */
    public static String salesBodyLiteral() {
        try {
            JSONObject vars = new JSONObject();
            vars.put("count", 40);
            vars.put("start", 0);
            vars.put("country", SALES_COUNTRY);
            JSONObject body = new JSONObject();
            body.put("query", SALES_QUERY);
            body.put("variables", vars);
            return JSONObject.quote(body.toString());
        } catch (Exception e) {
            return "\"{}\"";
        }
    }

    // ------------------------------------------------------------------ 1) 官方周免（CN + US 合并）

    /** 官方周免：按 EpicAutoClaim 的 CN + US 口径合并；只在 US 结果里出现的标 regionBlocked。 */
    public static List<Game> fetchFreeGames(int timeoutMs) throws Exception {
        List<Game> out = new ArrayList<>();
        Exception cnErr = null;
        boolean cnOk = false;
        try {
            out.addAll(parseWeekly(httpGet(FREE_GAMES_API, timeoutMs)));
            cnOk = true;
        } catch (Exception e) {
            cnErr = e;
        }
        try {
            List<Game> us = parseWeekly(httpGet(FREE_GAMES_US_API, timeoutMs));
            Set<String> have = new HashSet<>();
            for (Game g : out) have.add(g.id);
            for (Game g : us) {
                if (have.contains(g.id)) continue;
                // 只有 CN 口径请求成功时，才能确认这是「US 独有、国区没有」的条目；
                // CN 接口偶发失败时不能把 US 返回的全部周免都误标成地区限制。
                if (cnOk) g.regionBlocked = true;
                out.add(g);
            }
        } catch (Exception e) {
            // 美区补拉失败不影响国区周免
            Util.warn("EpicApi", e);
        }
        if (!cnOk && out.isEmpty() && cnErr != null) throw cnErr;
        return out;
    }

    public static List<Game> parseWeekly(String json) throws Exception {
        List<Game> out = new ArrayList<>();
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
        if (store == null) return out;
        JSONArray arr = store.optJSONArray("elements");
        if (arr == null) arr = store.optJSONArray("results");
        if (arr == null) return out;

        long now = System.currentTimeMillis();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject el = arr.optJSONObject(i);
            if (el == null) continue;
            JSONObject promo = el.optJSONObject("promotions");
            if (promo == null) continue;

            long start = 0, end = 0;
            boolean freeNow = false, upcoming = false;
            JSONArray groups = promo.optJSONArray("promotionalOffers");
            for (int g = 0; groups != null && g < groups.length() && !freeNow; g++) {
                JSONObject grp = groups.optJSONObject(g);
                if (grp == null) continue;
                JSONArray offers = grp.optJSONArray("promotionalOffers");
                if (offers == null) continue;
                for (int k = 0; k < offers.length(); k++) {
                    JSONObject of = offers.optJSONObject(k);
                    if (of == null) continue;
                    JSONObject ds = of.optJSONObject("discountSetting");
                    if (ds == null || ds.optInt("discountPercentage", -1) != 0) continue;
                    long s = parseTime(of.optString("startDate", ""));
                    long e = parseTime(of.optString("endDate", ""));
                    if (s != 0 && e != 0 && s <= now && now <= e) {
                        freeNow = true;
                        start = s;
                        end = e;
                        break;
                    }
                }
            }
            if (!freeNow) {
                // 当前没有免费档期时，再读取尚未开始的免费档期（与 v1.4 一样显示「即将开始」）
                JSONArray upGroups = promo.optJSONArray("upcomingPromotionalOffers");
                for (int g = 0; upGroups != null && g < upGroups.length() && !upcoming; g++) {
                    JSONObject grp = upGroups.optJSONObject(g);
                    if (grp == null) continue;
                    JSONArray offers = grp.optJSONArray("promotionalOffers");
                    if (offers == null) continue;
                    for (int k = 0; k < offers.length(); k++) {
                        JSONObject of = offers.optJSONObject(k);
                        if (of == null) continue;
                        JSONObject ds = of.optJSONObject("discountSetting");
                        if (ds == null || ds.optInt("discountPercentage", -1) != 0) continue;
                        long s = parseTime(of.optString("startDate", ""));
                        long e = parseTime(of.optString("endDate", ""));
                        if (s > now && e > s) {
                            upcoming = true;
                            start = s;
                            end = e;
                            break;
                        }
                    }
                }
            }
            if (!freeNow && !upcoming) continue;

            String offerType = el.optString("offerType", "");
            boolean addon = isAddonType(offerType);

            String pageSlug = "";
            JSONObject catalogNs = el.optJSONObject("catalogNs");
            JSONArray cnMaps = catalogNs == null ? null : catalogNs.optJSONArray("mappings");
            JSONArray offMaps = el.optJSONArray("offerMappings");
            if (addon) pageSlug = firstPageSlug(offMaps, null);
            if (pageSlug.isEmpty()) pageSlug = firstPageSlug(cnMaps, "productHome");
            if (pageSlug.isEmpty()) pageSlug = firstPageSlug(offMaps, "productHome");
            if (pageSlug.isEmpty() && addon) pageSlug = firstPageSlug(offMaps, null);
            String productSlug = firstSegment(clean(el.optString("productSlug", "")));
            String urlSlug = clean(el.optString("urlSlug", ""));
            String slug = !pageSlug.isEmpty() ? pageSlug : (!productSlug.isEmpty() ? productSlug : urlSlug);
            if (slug.isEmpty()) continue;

            Game g = new Game();
            g.kind = "pc"; // 与 EpicAutoClaim 一样：官方周免统一归周免（PC），不按 offerType 拆到礼包
            g.platform = "pc";
            g.id = "weekly:" + slug;
            g.title = el.optString("title", "");
            g.startMs = start;
            g.endMs = end;
            g.slug = slug;
            g.url = STORE_BASE + "/p/" + slug;
            g.image = pickCover(el.optJSONArray("keyImages"));
            JSONObject price = el.optJSONObject("price");
            if (price != null) {
                JSONObject tp = price.optJSONObject("totalPrice");
                if (tp != null) {
                    g.originalPrice = tp.optLong("originalPrice", 0) / 100.0;
                    g.currency = tp.optString("currencyCode", "CNY");
                }
            }
            g.upcoming = upcoming;
            g.seenMs = now;
            // 同一 slug 去重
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

    // ------------------------------------------------------------------ 2) WebView 同源回传解析

    /** 解析 WebView（assets/extras_probe.js）回传的精简 JSON：sales / mobile / extras。 */
    public static BridgeResult parseBridge(String bridgeJson) {
        BridgeResult out = new BridgeResult();
        long now = System.currentTimeMillis();
        try {
            JSONObject root = new JSONObject(bridgeJson);
            out.salesErr = root.optString("salesErr", "");
            out.mobileErr = root.optString("mobileErr", "");
            out.extrasErr = root.optString("extrasErr", "");

            JSONArray sales = root.optJSONArray("sales");
            if (sales != null) {
                out.games.addAll(parseSalesBridge(sales, now));
            } else {
                out.errors.add("0 元促销（礼包/DLC/发行商）：" + (out.salesErr.isEmpty() ? "获取失败" : out.salesErr));
            }
            JSONArray mobile = root.optJSONArray("mobile");
            if (mobile != null) {
                out.games.addAll(parseMobileOffers(mobile, "android", now));
            } else {
                out.errors.add("手游限免：" + (out.mobileErr.isEmpty() ? "获取失败" : out.mobileErr));
            }
            JSONArray extras = root.optJSONArray("extras");
            if (extras != null) {
                List<Game> ex = parseExtrasBridge(extras, root.optString("extrasEnd", ""), now);
                Set<String> have = new HashSet<>();
                for (Game g : out.games) have.add(g.slug);
                for (Game g : ex) if (!have.contains(g.slug)) out.games.add(g);
            } else {
                out.errors.add("加码好礼：" + (out.extrasErr.isEmpty() ? "获取失败" : out.extrasErr));
            }
        } catch (Exception e) {
            out.errors.add("0 元促销/手游解析失败：" + e.getMessage());
        }
        return out;
    }

    static List<Game> parseExtrasBridge(JSONArray els, String endHint, long now) {
        List<Game> out = new ArrayList<>();
        if (els == null) return out;
        long end = extrasEndMs(endHint, now);
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < els.length(); i++) {
            JSONObject el = els.optJSONObject(i);
            if (el == null) continue;
            JSONArray cb = el.optJSONArray("cb");
            boolean blockedCN = false;
            if (cb != null) {
                for (int k = 0; k < cb.length(); k++) {
                    if ("CN".equalsIgnoreCase(cb.optString(k, ""))) { blockedCN = true; break; }
                }
            }
            String title = el.optString("t", "").trim();
            String slug = clean(el.optString("slug", ""));
            if (slug.isEmpty()) slug = clean(el.optString("cm", ""));
            if (title.isEmpty() || slug.isEmpty()) continue;
            if (!seen.add(slug)) continue;

            Game g = new Game();
            g.kind = "extra";
            g.platform = "pc";
            g.regionBlocked = blockedCN;
            g.id = "extra:" + slug;
            g.slug = slug;
            g.title = title;
            g.startMs = now;
            // end 为 0 表示页面没给出可解析的截止日期，按抓取后保留 14 天兜底；
            // 解析出的截止日期即使已经过去也照实保存，让过期条目自然下线，不能再续 14 天
            g.endMs = end > 0 ? end : now + 14L * 24 * 3600 * 1000;
            g.url = STORE_BASE + "/p/" + Uri.encode(slug);
            g.image = pickCover(el.optJSONArray("ki"));
            g.currency = "CNY";
            g.upcoming = false;
            g.seenMs = now;
            out.add(g);
        }
        return out;
    }

    static long extrasEndMs(String hint, long now) {
        try {
            if (hint == null) return 0L;
            Matcher m = Pattern.compile("(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*日").matcher(hint);
            if (!m.find()) return 0L;
            int mo = Integer.parseInt(m.group(1));
            int da = Integer.parseInt(m.group(2));
            if (mo < 1 || mo > 12 || da < 1 || da > 31) return 0L;
            TimeZone cst = TimeZone.getTimeZone("Asia/Shanghai");
            java.util.Calendar c = java.util.Calendar.getInstance(cst);
            c.setTimeInMillis(now);
            int yr = c.get(java.util.Calendar.YEAR);
            // 截止时间按当天 23:59:59.999 算，而不是当天 00:00（否则截止日前一天午夜就提前失效）
            long t = endOfDayMs(yr, mo, da, cst);
            if (t <= now) {
                // 页面只写「几月几日」不带年份：只有日期已经过去大半年（例如年底看到「1月8日」）才按明年算；
                // 刚过一两天的说明活动已经结束，返回已过去的时间让它自然过期，不能滚到明年再多挂一年
                if (now - t > 180L * 24 * 3600 * 1000) {
                    t = endOfDayMs(yr + 1, mo, da, cst);
                }
            }
            return t;
        } catch (Exception e) {
            return 0L;
        }
    }

    private static long endOfDayMs(int year, int month, int day, TimeZone tz) {
        java.util.Calendar c = java.util.Calendar.getInstance(tz);
        c.clear();
        c.set(year, month - 1, day, 23, 59, 59);
        c.set(java.util.Calendar.MILLISECOND, 999);
        return c.getTimeInMillis();
    }

    static List<Game> parseMobileOffers(JSONArray offers, String platform, long now) {
        List<Game> out = new ArrayList<>();
        if (offers == null) return out;
        String pName = "android".equals(platform) ? "Android" : "iOS";
        for (int k = 0; k < offers.length(); k++) {
            JSONObject off = offers.optJSONObject(k);
            JSONObject c = off == null ? null : off.optJSONObject("content");
            if (c == null) continue;
            JSONObject mapping = c.optJSONObject("mapping");
            String slug = mapping == null ? "" : mapping.optString("slug", "").trim();
            String title = c.optString("title", "").trim();
            if (slug.isEmpty() || title.isEmpty()) continue;

            JSONArray purchases = c.optJSONArray("purchase");
            if (purchases == null || purchases.length() == 0) continue;
            List<JSONObject> ordered = new ArrayList<>();
            for (int p = 0; p < purchases.length(); p++) {
                JSONObject po = purchases.optJSONObject(p);
                if (po != null) ordered.add(po);
            }
            Collections.sort(ordered, new Comparator<JSONObject>() {
                @Override public int compare(JSONObject a, JSONObject b) {
                    long ta = parseTime(a.optString("purchaseStateEffectiveDate", ""));
                    long tb = parseTime(b.optString("purchaseStateEffectiveDate", ""));
                    return ta < tb ? -1 : (ta > tb ? 1 : 0);
                }
            });
            int started = 0;
            for (JSONObject po : ordered) {
                if (parseTime(po.optString("purchaseStateEffectiveDate", "")) <= now) started++;
            }
            // 没有任何已生效档期时不能拿 purchase[0] 兜底：那可能是未来的预约档期，应等开始后再出现
            if (started == 0) continue;
            int idx = started - 1;
            JSONObject cur = ordered.get(idx);
            if (!"Claim".equals(cur.optString("purchaseType", ""))) continue;
            JSONObject next = idx + 1 < ordered.size() ? ordered.get(idx + 1) : null;

            long end = 0;
            JSONObject disc = cur.optJSONObject("discount");
            if (disc != null) end = parseTime(disc.optString("discountEndDate", ""));
            if (end == 0 && next != null) end = parseTime(next.optString("purchaseStateEffectiveDate", ""));
            // 接口给出了明确的结束时间且已经过期：直接丢弃，不再用兜底时间把它续命
            if (end > 0 && end <= now) continue;
            long start = parseTime(cur.optString("purchaseStateEffectiveDate", ""));
            if (start > now) continue;

            Game g = new Game();
            g.kind = "mobile";
            g.platform = platform;
            g.regionBlocked = off.optInt("cn", 1) == 0;
            g.id = "mobile:" + slug;
            g.slug = slug;
            g.title = title + "（" + pName + "）";
            g.startMs = start > 0 ? start : now;
            // 只有接口完全没给结束时间（end==0）时才用 7 天兜底，明确的时间保持原样
            g.endMs = end > 0 ? end : now + 7L * 24 * 3600 * 1000;
            g.url = STORE_BASE + "/p/" + slug;
            g.directUrl = "";
            String img = "";
            JSONObject media = c.optJSONObject("media");
            if (media != null) {
                JSONObject wide = media.optJSONObject("card16x9");
                if (wide != null) img = wide.optString("imageSrc", "");
                if (img.isEmpty()) {
                    JSONObject ic = media.optJSONObject("appIcon");
                    if (ic != null) img = ic.optString("imageSrc", "");
                }
            }
            g.image = img;
            g.currency = "CNY";
            g.upcoming = false;
            g.seenMs = now;
            out.add(g);
        }
        return out;
    }

    static List<Game> parseSalesBridge(JSONArray els, long now) {
        List<Game> out = new ArrayList<>();
        for (int i = 0; i < els.length(); i++) {
            JSONObject el = els.optJSONObject(i);
            if (el == null) continue;
            long orig = el.optLong("op", 0);
            long discPrice = el.optLong("dp", -1);
            if (orig <= 0 || discPrice != 0) continue;

            String offerType = el.optString("o", "");
            JSONArray offMaps = el.optJSONArray("om");
            JSONArray cnMaps = el.optJSONArray("cm");
            String slug = saleSlug(offerType, el.optString("ps", ""), offMaps, cnMaps);
            if (slug.isEmpty() || isMobileSlug(slug)) continue;

            long start = 0, end = 0;
            boolean activeWindow = false;
            boolean futureWindow = false;
            JSONArray po = el.optJSONArray("po");
            if (po != null) {
                for (int k = 0; k < po.length(); k++) {
                    JSONArray win = po.optJSONArray(k);
                    if (win == null || win.length() < 3) continue;
                    if (win.optInt(2, -1) != 0) continue;
                    long s = parseTime(win.optString(0, ""));
                    long e = parseTime(win.optString(1, ""));
                    if (s > now && e > s) { futureWindow = true; continue; }
                    if (s <= now && e > now) { start = s; end = e; activeWindow = true; break; }
                }
            }
            // 只有未来档期、当前没有生效窗口：先不显示，等促销真正开始后再由下次刷新纳入
            if (!activeWindow && futureWindow) continue;
            if (end == 0) end = parseTime(el.optString("re", ""));
            // 有明确结束时间且已过期：直接丢弃；只有完全拿不到结束时间时才用 3 天兜底
            if (end > 0 && end <= now) continue;
            if (end == 0) end = now + 3L * 24 * 3600 * 1000;
            if (start <= 0) start = now - 60_000L;

            Game g = new Game();
            g.regionBlocked = el.optInt("cn", 1) == 0;
            if ("BASE_GAME".equals(offerType)) g.kind = "deal";
            else if ("BUNDLE".equals(offerType)) g.kind = "extra";
            else g.kind = "extra";
            g.platform = "pc";
            g.id = "sale:" + slug;
            g.slug = slug;
            g.title = el.optString("t", "");
            g.startMs = start;
            g.endMs = end;
            g.url = STORE_BASE + "/p/" + slug;
            g.image = pickCover(el.optJSONArray("ki"));
            g.originalPrice = orig / 100.0;
            String cur = el.optString("cur", "");
            g.currency = cur.isEmpty() ? "CNY" : cur;
            g.upcoming = false;
            g.seenMs = now;
            out.add(g);
        }
        return out;
    }

    // ------------------------------------------------------------------ 工具方法（与 EpicAutoClaim 一致）

    private static String saleSlug(String offerType, String productSlug, JSONArray offMaps, JSONArray cnMaps) {
        if (isAddonType(offerType)) {
            String s = firstPageSlug(offMaps, null);
            if (!s.isEmpty()) return s;
        }
        String s = firstPageSlug(cnMaps, "productHome");
        if (!s.isEmpty()) return s;
        s = firstPageSlug(offMaps, "productHome");
        if (!s.isEmpty()) return s;
        s = firstSegment(clean(productSlug));
        if (!s.isEmpty()) return s;
        return firstPageSlug(offMaps, null);
    }

    private static boolean isAddonType(String offerType) {
        if (offerType == null) return false;
        String t = offerType.toUpperCase(Locale.ROOT);
        return t.contains("DLC") || t.contains("ADD_ON") || t.contains("ADDON")
                || t.contains("CONSUMABLE") || t.contains("VIRTUAL") || t.contains("SUB");
    }

    private static boolean isMobileSlug(String slug) {
        return slug != null && slug.matches("(?i).*-(android|ios)-[0-9a-f]{6}$");
    }

    private static String firstPageSlug(JSONArray maps, String pageType) {
        if (maps == null) return "";
        for (int i = 0; i < maps.length(); i++) {
            JSONObject m = maps.optJSONObject(i);
            if (m == null) continue;
            if (pageType != null && !pageType.equals(m.optString("pageType", ""))) continue;
            String s = clean(m.optString("pageSlug", ""));
            if (!s.isEmpty()) return s;
        }
        return "";
    }

    private static String firstSegment(String s) {
        if (s == null) return "";
        int i = s.indexOf('/');
        return i > 0 ? s.substring(0, i) : s;
    }

    private static String pickCover(JSONArray imgs) {
        String tall = "", thumb = "", wide = "";
        if (imgs == null) return "";
        for (int j = 0; j < imgs.length(); j++) {
            JSONObject im = imgs.optJSONObject(j);
            if (im == null) continue;
            String type = im.optString("type", "");
            String url = im.optString("url", "");
            if (url.isEmpty()) continue;
            if ("OfferImageTall".equals(type) && tall.isEmpty()) tall = url;
            else if ("Thumbnail".equals(type) && thumb.isEmpty()) thumb = url;
            else if (("OfferImageWide".equals(type) || "DieselStoreFrontWide".equals(type)) && wide.isEmpty()) wide = url;
        }
        return !tall.isEmpty() ? tall : (!thumb.isEmpty() ? thumb : wide);
    }

    private static String clean(String s) {
        if (s == null) return "";
        s = s.trim();
        if (s.equals("[]") || s.equals("null") || s.equals("/home")) return "";
        return s;
    }

    public static long parseTime(String s) {
        if (s == null || s.length() == 0) return 0;
        try { return Instant.parse(s).toEpochMilli(); } catch (Exception e) { Util.warn("EpicApi", e); }
        try { return OffsetDateTime.parse(s).toInstant().toEpochMilli(); } catch (Exception e) { Util.warn("EpicApi", e); }
        try {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            Date d = f.parse(s);
            return d == null ? 0 : d.getTime();
        } catch (Exception e) { Util.warn("EpicApi", e); }
        return 0;
    }
}