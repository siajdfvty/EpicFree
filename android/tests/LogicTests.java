package com.epicfree.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 纯 Java 逻辑回归测试（不依赖 Android 运行时，不启动模拟器）。
 * 覆盖：标题归一化 / 版本后缀匹配、条目前缀与地区限制判断、协议常量、汇总文案、
 * 账号迁移 / 登录绑定 / 多账号隔离 / 删除与清空 / 按账号存储的领取记录。
 */
public final class LogicTests {
    private static int passed = 0;
    private static int failed = 0;

    private static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("  PASS  " + name); }
        else { failed++; System.out.println("  FAIL  " + name); }
    }

    private static void eq(String name, Object actual, Object expected) {
        boolean ok = actual == null ? expected == null : actual.equals(expected);
        if (!ok) System.out.println("        actual=" + actual + " expected=" + expected);
        check(name, ok);
    }

    public static void main(String[] args) {
        System.out.println("== History 标题归一化 / 匹配 ==");
        eq("norm 去平台后缀", History.norm("Calico（Android）"), "calico");
        eq("norm & -> and", History.norm("Tom & Jerry"), "tom and jerry");
        eq("norm 去重音标点", History.norm("  Á  Game!!  "), "a game");
        eq("norm 撇号收藏版归一化", History.norm("Game Collector's Edition"), "game collectors edition");
        eq("norm 弯撇号只去撇号不加空格", History.norm("Collector’s Edition"), "collectors edition");
        check("matches 带撇号收藏版命中基础版", History.matches(History.norm("Game Collector's Edition"), set("game")));
        check("matches 版本后缀：终极版命中基础版", History.matches(History.norm("Control Ultimate Edition"), set("control")));
        check("matches 反向不误判：Tomb Raider 不命中 Rise", !History.matches(History.norm("Rise of the Tomb Raider"), set("tomb raider")));
        check("matchesLoose 长礼包名按词包含命中", History.matchesLoose(History.norm("World of Tanks Bonus Pack"), set("world of tanks bonus pack deluxe")));
        check("matchesLoose 短标题不命中", !History.matchesLoose(History.norm("Control"), set("control ultimate edition")));
        check("sameTitleLoose 短标题包含不误配", !History.sameTitleLoose("control", "control 2"));
        check("sameTitleLoose 长标题按词包含命中", History.sameTitleLoose("the outer worlds spacers choice edition", "the outer worlds"));
        check("conflictKey 去版本后缀", "control".equals(History.conflictKey("Control Ultimate Edition")));
        check("pcConflictKeys 仅收 PC", History.pcConflictKeys(Arrays.asList(game("pc", "Control"), game("mobile", "Calico"))).contains("control")
                && History.pcConflictKeys(Arrays.asList(game("pc", "Control"), game("mobile", "Calico"))).size() == 1);

        System.out.println("== Game 标题 / slug / 去重 / 有效期 ==");
        eq("titleKey 去标点空格", Game.titleKey("Epic's  Game!"), "epicsgame");
        eq("slugKey 去查询串和斜杠", Game.slugKey("/en-US/p/control?foo=1"), "en-us");
        List<Game> src = new ArrayList<>();
        src.add(game("pc", "Control Ultimate Edition"));
        Game deal = game("deal", "Control Ultimate Edition");
        deal.slug = "p/control";
        src.add(deal);
        eq("dedupeCrossSource 剥离与周免重复的发行商限免", Game.dedupeCrossSource(src).size(), 1);
        long now = System.currentTimeMillis();
        Game extra = game("extra", "Extras");
        extra.endMs = now - 1000;
        check("isCurrent extra 过期下线", !extra.isCurrent());
        extra.endMs = now + 3600_000;
        check("isCurrent extra 未过期在线", extra.isCurrent());
        Game pc = game("pc", "Weekly");
        pc.startMs = now - 1000;
        pc.endMs = now + 3600_000;
        check("isCurrent pc 当期在线", pc.isCurrent());
        pc.upcoming = true;
        check("isCurrent pc 即将开始不算当期", !pc.isCurrent());
        Game mob = game("mobile", "Mobile");
        mob.endMs = now - 1;
        check("isCurrent mobile 过期下线", !mob.isCurrent());
        Game futureMob = game("mobile", "Future Mobile");
        futureMob.startMs = now + 3600_000;
        futureMob.endMs = now + 7200_000;
        futureMob.seenMs = now;
        check("isCurrent mobile 未来档期不算当期", !futureMob.isCurrent());
        Game futureDeal = game("deal", "Future Deal");
        futureDeal.startMs = now + 3600_000;
        futureDeal.endMs = now + 7200_000;
        futureDeal.seenMs = now;
        check("isCurrent deal 未来档期不算当期", !futureDeal.isCurrent());
        Game futureExtra = game("extra", "Future Extra");
        futureExtra.startMs = now + 3600_000;
        futureExtra.endMs = now + 7200_000;
        futureExtra.seenMs = now;
        check("isCurrent extra 未来档期不算当期", !futureExtra.isCurrent());
        Game fetchStartDeal = game("deal", "Fetch Time Start");
        fetchStartDeal.startMs = now + 60_000;
        fetchStartDeal.seenMs = now + 60_000;
        fetchStartDeal.endMs = now + 3600_000;
        check("isCurrent deal 抓取时刻 startMs 仍按结束时间判断", fetchStartDeal.isCurrent());
        Game blocked = game("extra", "CN Blocked");
        blocked.regionBlocked = true;
        check("hardRegionBlocked extra 静态跳过", blocked.hardRegionBlocked());
        Game pcBlocked = game("pc", "PC Blocked");
        pcBlocked.regionBlocked = true;
        check("hardRegionBlocked pc 不静态跳过", !pcBlocked.hardRegionBlocked());

        System.out.println("== EpicApi.parseTime ==");
        check("parseTime 合法 ISO", EpicApi.parseTime("2026-12-31T23:59:59.999Z") > 0);
        eq("parseTime 空串", EpicApi.parseTime(""), 0L);
        eq("parseTime 非法串", EpicApi.parseTime("not-a-date"), 0L);

        System.out.println("== EpicApi 未来档期过滤 ==");
        String pastIso = java.time.Instant.ofEpochMilli(now - 3600_000).toString();
        String futureIso = java.time.Instant.ofEpochMilli(now + 3600_000).toString();
        String futureEndIso = java.time.Instant.ofEpochMilli(now + 7200_000).toString();
        JSONObject futurePurchase = new JSONObject()
                .put("purchaseType", "Claim")
                .put("purchaseStateEffectiveDate", futureIso)
                .put("discount", new JSONObject().put("discountEndDate", futureEndIso));
        JSONObject futureMobileContent = new JSONObject()
                .put("title", "Future Mobile")
                .put("mapping", new JSONObject().put("slug", "future-mobile"))
                .put("purchase", new JSONArray().put(futurePurchase));
        JSONArray futureMobileOffers = new JSONArray().put(
                new JSONObject().put("content", futureMobileContent).put("cn", 1));
        check("parseMobileOffers 只有未来档期时跳过", EpicApi.parseMobileOffers(futureMobileOffers, "android", now).isEmpty());
        JSONObject activePurchase = new JSONObject()
                .put("purchaseType", "Claim")
                .put("purchaseStateEffectiveDate", pastIso)
                .put("discount", new JSONObject().put("discountEndDate", futureEndIso));
        JSONObject activeMobileContent = new JSONObject()
                .put("title", "Active Mobile")
                .put("mapping", new JSONObject().put("slug", "active-mobile"))
                .put("purchase", new JSONArray().put(activePurchase).put(futurePurchase));
        JSONArray activeMobileOffers = new JSONArray().put(
                new JSONObject().put("content", activeMobileContent).put("cn", 1));
        List<Game> parsedMobile = EpicApi.parseMobileOffers(activeMobileOffers, "android", now);
        check("parseMobileOffers 已开始档期保留且为当前可领",
                parsedMobile.size() == 1 && parsedMobile.get(0).startMs <= now && parsedMobile.get(0).isCurrent());

        JSONObject futureSale = new JSONObject()
                .put("op", 1500).put("dp", 0).put("o", "BASE_GAME").put("ps", "future-deal").put("t", "Future Deal")
                .put("om", new JSONArray().put(new JSONObject().put("pageSlug", "future-deal").put("pageType", "productHome")))
                .put("po", new JSONArray().put(new JSONArray().put(futureIso).put(futureEndIso).put(0)));
        check("parseSalesBridge 只有未来窗口时跳过",
                EpicApi.parseSalesBridge(new JSONArray().put(futureSale), now).isEmpty());
        JSONObject activeSale = new JSONObject()
                .put("op", 1500).put("dp", 0).put("o", "BASE_GAME").put("ps", "active-deal").put("t", "Active Deal")
                .put("om", new JSONArray().put(new JSONObject().put("pageSlug", "active-deal").put("pageType", "productHome")))
                .put("po", new JSONArray().put(new JSONArray().put(pastIso).put(futureEndIso).put(0)));
        List<Game> parsedSales = EpicApi.parseSalesBridge(new JSONArray().put(activeSale), now);
        check("parseSalesBridge 生效窗口保留且为当前可领",
                parsedSales.size() == 1 && parsedSales.get(0).isCurrent());

        System.out.println("== Protocol / ClaimTexts ==");
        check("isPaidLabel true", Protocol.isPaidLabel("paidlabel:US$1.99"));
        check("isPaidLabel false", !Protocol.isPaidLabel("post"));
        eq("summary 全零", ClaimTexts.summary(0, 0, 0, 0, 0, null), "没有处理任何游戏");
        eq("summary 混合", ClaimTexts.summary(1, 2, 1, 1, 1, "网络异常"), "成功领取 1 个，已在库中 2 个，跳过 1 个，提交待确认 1 个，未完成 1 个（网络异常）");
        eq("whatText 未知原样返回", ClaimTexts.whatText("other"), "other");

        testAccountAndClaimPrefs();
        testPlaceholderAccounts();
        testHistoryArchive();
        Prefs.useTestPreferencesForTests(null);

        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }

    private static void testAccountAndClaimPrefs() {
        System.out.println("== AccountStore 旧数据迁移 / 登录绑定 ==");
        FakePrefs fp = resetPrefs();
        fp.putString("claimed", "{\"old1\":{\"t\":1,\"title\":\"Old\",\"st\":\"claimed\"}}");
        fp.putString("ownedTitles", "Old Game");
        fp.putInt("ownedCount", 1);
        fp.putLong("ownedAt", 123L);
        fp.putInt("login", 1);
        fp.putString("loginName", "OldName");
        JSONArray acc = Prefs.getAccounts(null);
        eq("迁移：旧数据生成 1 个账号", acc.length(), 1);
        String oldId = acc.getJSONObject(0).optString("id", "");
        check("迁移：旧数据绑定为当前账号", oldId.length() > 0 && oldId.equals(Prefs.getCurrentAccountId(null)));
        check("迁移：claimed 已迁移", Prefs.getClaimed(null).has("old1"));
        eq("迁移：ownedTitles 已迁移", Prefs.getOwnedTitles(null), "Old Game");
        eq("迁移：ownedCount 已迁移", Prefs.getOwnedCount(null), 1);
        eq("迁移：ownedAt 已迁移", Prefs.getOwnedAt(null), 123L);
        eq("迁移：账号名取登录昵称", Prefs.getCurrentAccountName(null), "OldName");

        resetPrefs();
        Prefs.onLoginSuccess(null, "Alice");
        String idAlice = Prefs.getCurrentAccountId(null);
        eq("首次登录：创建 1 个账号", Prefs.getAccounts(null).length(), 1);
        eq("首次登录：登录态 1", Prefs.getLogin(null), 1);
        eq("首次登录：当前账号名", Prefs.getCurrentAccountName(null), "Alice");

        Prefs.setCurrentAccount(null, "");
        Prefs.onLoginSuccess(null, "Bob");
        String idBob = Prefs.getCurrentAccountId(null);
        eq("登录第二个账号：共 2 个账号", Prefs.getAccounts(null).length(), 2);
        check("登录第二个账号：id 不同", !idAlice.equals(idBob));

        Prefs.setPendingAccount(null, idAlice);
        Prefs.onLoginSuccess(null, "Alice");
        eq("pending 绑定回旧账号", Prefs.getCurrentAccountId(null), idAlice);
        eq("登录成功清除 pending", Prefs.getPendingAccount(null), "");
        eq("旧账号昵称更新", Prefs.getCurrentAccountName(null), "Alice");

        Prefs.onLoginSuccess(null, "Charlie");
        eq("不同昵称：新建第三个账号", Prefs.getAccounts(null).length(), 3);
        eq("不同昵称：绑定到新账号", Prefs.getCurrentAccountName(null), "Charlie");
        eq("不同昵称：旧账号仍保留", AccountStore.getAccountName(null, idAlice), "Alice");

        Prefs.logout(null, true);
        Prefs.onLoginSuccess(null, "Charlie");
        eq("同名账号：复用不新增", Prefs.getAccounts(null).length(), 3);
        eq("同名账号：绑定回原账号", Prefs.getCurrentAccountName(null), "Charlie");

        resetPrefs();
        Prefs.onLoginSuccess(null, "Alice");
        String accId = Prefs.getCurrentAccountId(null);
        Prefs.markClaimed(null, "g1", "G1", "claimed");
        Prefs.setLogin(null, false, "");
        eq("setLogin(false)：登录态清 0", Prefs.getLogin(null), 0);
        eq("setLogin(false)：保留当前账号绑定", Prefs.getCurrentAccountId(null), accId);
        eq("setLogin(false)：保留领取记录", Prefs.getClaimed(null).optJSONObject("g1").optString("st"), "claimed");
        eq("未登录 claimedStatus 返回空", Prefs.claimedStatus(null, "g1"), "");
        Prefs.sp(null).edit().putInt("login", 1).apply();
        eq("登录后 claimedStatus 返回状态", Prefs.claimedStatus(null, "g1"), "claimed");
        Prefs.setPendingAccount(null, "pending-x");
        Prefs.logout(null, false);
        eq("logout(false)：登录态清 0", Prefs.getLogin(null), 0);
        eq("logout(false)：清除 pending", Prefs.getPendingAccount(null), "");
        eq("logout(false)：保留当前账号", Prefs.getCurrentAccountId(null), accId);
        Prefs.logout(null, true);
        eq("logout(true)：解除当前账号", Prefs.getCurrentAccountId(null), "");

        System.out.println("== ClaimPrefs 多账号隔离 ==");
        resetPrefs();
        Prefs.onLoginSuccess(null, "Alice");
        String a = Prefs.getCurrentAccountId(null);
        Prefs.markClaimed(null, "ga", "A Game", "claimed");
        Prefs.setSkipped(null, "skipA", true);
        Prefs.setGameResult(null, "ga", "A Game", "failed", "原因A");
        Prefs.setLastRun(null, "A摘要");
        Prefs.setLastResult(null, "{\"a\":1}");
        Prefs.setKnownIds(null, "ka1,ka2");
        Prefs.setOwnedTitles(null, "Owned A\nOwned A2", 2);
        Prefs.logout(null, true);

        Prefs.onLoginSuccess(null, "Bob");
        String b = Prefs.getCurrentAccountId(null);
        eq("隔离：Bob claimed 为空", Prefs.getClaimed(null).length(), 0);
        check("隔离：Bob skipped 为空", Prefs.getSkippedIds(null).isEmpty());
        eq("隔离：Bob results 为空", Prefs.getGameResults(null).length(), 0);
        eq("隔离：Bob lastRunAt 为 0", Prefs.getLastRunAt(null), 0L);
        eq("隔离：Bob lastResult 为空", Prefs.getLastResult(null), "");
        eq("隔离：Bob knownIds 为空", Prefs.getKnownIds(null), "");
        eq("隔离：Bob ownedTitles 为空", Prefs.getOwnedTitles(null), "");
        eq("隔离：Bob ownedCount 为 0", Prefs.getOwnedCount(null), 0);
        Prefs.markClaimed(null, "gb", "B Game", "existed");
        Prefs.setSkipped(null, "skipB", true);
        Prefs.setGameResult(null, "gb", "B Game", "pending", "原因B");
        Prefs.setLastRun(null, "B摘要");
        Prefs.setLastResult(null, "{\"b\":1}");
        Prefs.setKnownIds(null, "kb");
        Prefs.setOwnedTitles(null, "Owned B", 1);

        Prefs.logout(null, true);
        Prefs.onLoginSuccess(null, "Alice");
        eq("切回 Alice：当前账号 id", Prefs.getCurrentAccountId(null), a);
        check("切回 Alice：claimed 保留", Prefs.getClaimed(null).has("ga"));
        check("切回 Alice：skipped 保留且不含 Bob", Prefs.isSkipped(null, "skipA") && !Prefs.isSkipped(null, "skipB"));
        eq("切回 Alice：results 保留", Prefs.getGameResult(null, "ga").optString("text"), "原因A");
        eq("切回 Alice：lastRun 保留", Prefs.getLastRunSummary(null), "A摘要");
        eq("切回 Alice：lastResult 保留", Prefs.getLastResult(null), "{\"a\":1}");
        eq("切回 Alice：knownIds 保留", Prefs.getKnownIds(null), "ka1,ka2");
        eq("切回 Alice：ownedTitles 保留", Prefs.getOwnedTitles(null), "Owned A\nOwned A2");
        eq("切回 Alice：ownedCount 保留", Prefs.getOwnedCount(null), 2);
        check("Bob 的 claimed 不混入 Alice", !Prefs.getClaimed(null).has("gb"));
        check("Bob 的 results 不混入 Alice", Prefs.getGameResult(null, "gb") == null);

        resetPrefs();
        Prefs.setSkipped(null, "anonOnly", true);
        check("未登录时 skip 存在 _anon", Prefs.isSkipped(null, "anonOnly"));
        Prefs.onLoginSuccess(null, "Alice");
        check("登录后不混入 _anon skip", !Prefs.isSkipped(null, "anonOnly"));
        Prefs.setSkipped(null, "aliceOnly", true);
        Prefs.logout(null, true);
        check("退出后 _anon skip 仍在且不含账号 skip", Prefs.isSkipped(null, "anonOnly") && !Prefs.isSkipped(null, "aliceOnly"));

        System.out.println("== 旧全局设置按账号迁移 ==");
        fp = resetPrefs();
        fp.putBoolean("acctMigrated", true);
        fp.putString("accounts", "[{\"id\":\"idX\",\"name\":\"X\"}]");
        fp.putString("currentAccount", "idX");
        fp.putLong("lastRunAt", 111L);
        fp.putString("lastRunSummary", "旧摘要");
        fp.putString("lastResult", "旧结果");
        fp.putString("knownIds", "k1,k2");
        eq("迁移：knownIds 归到当前账号", Prefs.getKnownIds(null), "k1,k2");
        eq("迁移：lastRunAt 归到当前账号", Prefs.getLastRunAt(null), 111L);
        eq("迁移：lastRunSummary 归到当前账号", Prefs.getLastRunSummary(null), "旧摘要");
        eq("迁移：lastResult 归到当前账号", Prefs.getLastResult(null), "旧结果");
        check("迁移：旧全局 key 已删除",
                !fp.contains("lastRunAt") && !fp.contains("lastRunSummary") && !fp.contains("lastResult") && !fp.contains("knownIds"));
        check("迁移：标记已置位", fp.getBoolean("accountScopedPrefsMigrated", false));

        System.out.println("== ClaimPrefs 记录读写细节 ==");
        resetPrefs();
        Prefs.onLoginSuccess(null, "Alice");
        Prefs.markClaimed(null, "g1", "Game One", "claimed");
        JSONObject c1 = Prefs.getClaimed(null).optJSONObject("g1");
        eq("claimed 标题", c1.optString("title"), "Game One");
        eq("claimed 状态", c1.optString("st"), "claimed");
        Prefs.markClaimed(null, "g1", "Game One 2", "existed");
        eq("claimed 覆盖更新", Prefs.getClaimed(null).optJSONObject("g1").optString("st"), "existed");
        Prefs.setSkipped(null, "g2", true);
        Prefs.setSkipped(null, "g2", true);
        eq("skipped 不重复写入", Prefs.getSkippedIds(null).size(), 1);
        check("skipped 包含 g2", Prefs.isSkipped(null, "g2"));
        Prefs.setSkipped(null, "g2", false);
        check("skipped 取消后移除", !Prefs.isSkipped(null, "g2") && Prefs.getSkippedIds(null).isEmpty());
        Prefs.setGameResult(null, "g3", "Game Three", "failed", "网络异常");
        JSONObject gr = Prefs.getGameResult(null, "g3");
        eq("gameResult st", gr.optString("st"), "failed");
        eq("gameResult text", gr.optString("text"), "网络异常");
        eq("gameResult 标题", gr.optString("title"), "Game Three");
        check("gameResult 未记录返回 null", Prefs.getGameResult(null, "nope") == null);
        Prefs.setLastResult(null, "result-json");
        eq("lastResult 读写", Prefs.getLastResult(null), "result-json");
        Prefs.setLastRun(null, "摘要");
        check("lastRun 写入时间", Prefs.getLastRunAt(null) > 0);
        eq("lastRun 摘要", Prefs.getLastRunSummary(null), "摘要");
        Prefs.setOwnedTitles(null, "Control Ultimate Edition\nCalico", 2);
        eq("ownedTitles 读回", Prefs.getOwnedTitles(null), "Control Ultimate Edition\nCalico");
        eq("ownedCount 读回", Prefs.getOwnedCount(null), 2);
        check("ownedAt 写入", Prefs.getOwnedAt(null) > 0);
        check("ownedNormSet 含归一化标题", Prefs.ownedNormSet(null).contains("control ultimate edition") && Prefs.ownedNormSet(null).contains("calico"));
        check("isOwnedInLibrary 命中拥有标题", Prefs.isOwnedInLibrary(null, "Control Ultimate Edition"));
        check("isOwnedInLibrary 未拥有不命中", !Prefs.isOwnedInLibrary(null, "Completely Different Game"));
        Prefs.setKnownIds(null, "k1");
        eq("knownIds 读写", Prefs.getKnownIds(null), "k1");

        System.out.println("== 删除单个账号 / 清空全部账号 ==");
        resetPrefs();
        Prefs.onLoginSuccess(null, "Alice");
        a = Prefs.getCurrentAccountId(null);
        Prefs.setCookieSnapshot(null, a, "{\"c\":1}");
        eq("cookie snapshot 读回", Prefs.getCookieSnapshot(null, a), "{\"c\":1}");
        Prefs.setCookieSnapshot(null, a, "{}");
        eq("cookie snapshot 传 {} 清空", Prefs.getCookieSnapshot(null, a), "");
        Prefs.logout(null, true);
        Prefs.onLoginSuccess(null, "Bob");
        b = Prefs.getCurrentAccountId(null);
        Prefs.setCookieSnapshot(null, b, "{\"c\":3}");
        Prefs.markClaimed(null, "gb", "B Game", "claimed");
        Prefs.setSkipped(null, "skipB", true);
        Prefs.setGameResult(null, "gb", "B Game", "skipped", "原因B");
        Prefs.setLastRun(null, "B摘要");
        Prefs.setLastResult(null, "B结果");
        Prefs.setKnownIds(null, "kb");
        Prefs.setOwnedTitles(null, "Owned B", 1);
        Prefs.logout(null, true);
        Prefs.onLoginSuccess(null, "Alice");
        Prefs.markClaimed(null, "ga", "A Game", "claimed");
        Prefs.setSkipped(null, "skipA", true);
        Prefs.setPendingAccount(null, b);
        Prefs.beginAutoRun(null, b, 2);
        Prefs.deleteAccount(null, b);
        eq("删号：只剩 Alice 一个账号", Prefs.getAccounts(null).length(), 1);
        eq("删号：删除非当前账号不影响登录态", Prefs.getLogin(null), 1);
        eq("删号：删除非当前账号不影响当前账号", Prefs.getCurrentAccountId(null), a);
        eq("删号：pendingAccount 清除", Prefs.getPendingAccount(null), "");
        eq("删号：autoRunAccount 清除", Prefs.getAutoRunAccount(null), "");
        eq("删号：Bob cookie 快照删除", Prefs.getCookieSnapshot(null, b), "");
        check("删号：Bob 记录 key 清除",
                !Prefs.sp(null).contains("claimed_" + b)
                        && !Prefs.sp(null).contains("skipped_" + b)
                        && !Prefs.sp(null).contains("results_" + b)
                        && !Prefs.sp(null).contains("lastRunAt_" + b)
                        && !Prefs.sp(null).contains("ownedTitles_" + b)
                        && !Prefs.sp(null).contains("knownIds_" + b));
        check("删号：Alice 记录保留", Prefs.getClaimed(null).has("ga") && Prefs.isSkipped(null, "skipA"));

        Prefs.setCookieSnapshot(null, a, "{\"c\":4}");
        Prefs.setGameResult(null, "ga", "A Game", "failed", "原因A");
        Prefs.setLastRun(null, "A摘要");
        Prefs.setLastResult(null, "A结果");
        Prefs.setKnownIds(null, "ka");
        Prefs.setOwnedTitles(null, "Owned A", 1);
        Prefs.setAuto(null, true);
        Prefs.setGamesJson(null, "[{\"id\":\"x\"}]");
        Prefs.log(null, "保留日志");
        Prefs.clearAllAccounts(null);
        eq("清全部：accounts 为空", Prefs.getAccounts(null).length(), 0);
        eq("清全部：login 清 0", Prefs.getLogin(null), 0);
        eq("清全部：loginName 清空", Prefs.getLoginName(null), "");
        eq("清全部：currentAccount 清空", Prefs.getCurrentAccountId(null), "");
        eq("清全部：cookie 快照删除", Prefs.getCookieSnapshot(null, a), "");
        check("清全部：账号记录 key 清除",
                !Prefs.sp(null).contains("claimed_" + a)
                        && !Prefs.sp(null).contains("skipped_" + a)
                        && !Prefs.sp(null).contains("results_" + a)
                        && !Prefs.sp(null).contains("lastRunAt_" + a)
                        && !Prefs.sp(null).contains("lastRunSummary_" + a)
                        && !Prefs.sp(null).contains("lastResult_" + a)
                        && !Prefs.sp(null).contains("knownIds_" + a)
                        && !Prefs.sp(null).contains("ownedTitles_" + a));
        check("清全部：保留自动领取开关", Prefs.isAuto(null));
        eq("清全部：保留游戏缓存", Prefs.getGamesJson(null), "[{\"id\":\"x\"}]");
        check("清全部：保留日志", Prefs.getLog(null).contains("保留日志"));
    }

    private static void testPlaceholderAccounts() {
        System.out.println("== 占位账号安全复用 ==");
        resetPrefs();
        Prefs.onLoginSuccess(null, "");
        String ph = Prefs.getCurrentAccountId(null);
        eq("空昵称创建占位账号", Prefs.getCurrentAccountName(null), "账号 1");
        Prefs.onLoginSuccess(null, "Alice");
        eq("无记录占位账号可被真实昵称认领", Prefs.getAccounts(null).length(), 1);
        eq("认领后昵称更新", Prefs.getCurrentAccountName(null), "Alice");
        eq("认领后仍是同一账号", Prefs.getCurrentAccountId(null), ph);

        resetPrefs();
        Prefs.onLoginSuccess(null, "");
        ph = Prefs.getCurrentAccountId(null);
        Prefs.markClaimed(null, "old-game", "Old Game", "claimed");
        Prefs.onLoginSuccess(null, "Bob");
        eq("有记录占位账号不被不同昵称覆盖：新建账号", Prefs.getAccounts(null).length(), 2);
        eq("有记录占位账号：当前变为新账号 Bob", Prefs.getCurrentAccountName(null), "Bob");
        check("有记录占位账号：Bob 不继承旧记录", !Prefs.getClaimed(null).has("old-game"));
        Prefs.setCurrentAccount(null, ph);
        check("有记录占位账号：原账号记录保留", Prefs.getClaimed(null).has("old-game"));
        eq("有记录占位账号：原账号名未改", Prefs.getAccountName(null, ph), "账号 1");

        resetPrefs();
        Prefs.onLoginSuccess(null, "");
        ph = Prefs.getCurrentAccountId(null);
        Prefs.setCookieSnapshot(null, ph, "{\"c\":[]}");
        Prefs.logout(null, true);
        Prefs.setPendingAccount(null, ph);
        Prefs.onLoginSuccess(null, "Charlie");
        eq("有快照占位账号 pending 不绑定到新昵称", Prefs.getAccounts(null).length(), 2);
        eq("有快照占位账号：新账号名 Charlie", Prefs.getCurrentAccountName(null), "Charlie");
        eq("有快照占位账号：pending 已清理", Prefs.getPendingAccount(null), "");
        check("有快照占位账号：旧快照仍归原占位账号", Prefs.getCookieSnapshot(null, ph).length() > 0);
    }

    private static void testHistoryArchive() {
        System.out.println("== 历史限免本地自动归档 ==");
        resetPrefs();
        long now = System.currentTimeMillis();
        long day = 24L * 3600 * 1000;

        Game pc = game("pc", "Monument Valley 3");
        pc.startMs = now - 20 * day;
        pc.endMs = now - 13 * day;
        pc.image = "https://img/mv3.jpg";
        pc.url = "https://store.epicgames.com/p/mv3";
        Game mob = game("mobile", "Calico（Android）");
        mob.startMs = now - day;
        mob.endMs = now + 6 * day;
        mob.image = "https://img/calico.jpg";
        mob.url = "https://store.epicgames.com/p/calico";
        Game extra = game("extra", "World of Tanks Bonus Pack");
        extra.startMs = now - day;
        extra.endMs = now + day;
        Game deal = game("deal", "Some Deal");
        deal.startMs = now - day;
        deal.endMs = now + day;
        Game future = game("pc", "Mystery Game 14");
        future.startMs = now + day;
        future.endMs = now + 7 * day;

        eq("归档：只记已开始的 PC/手游", History.archive(null, Arrays.asList(pc, mob, extra, deal, future)), 2);
        List<History.Item> arc = History.loadArchive(null);
        eq("归档：共 2 条", arc.size(), 2);
        check("归档：PC 标题/URL/图片保留", arc.get(0).title.equals("Monument Valley 3")
                && arc.get(0).url.equals(pc.url) && arc.get(0).img.equals(pc.image) && arc.get(0).kind == 0);
        check("归档：手游 kind=1", arc.get(1).title.equals("Calico（Android）") && arc.get(1).kind == 1);
        eq("归档：重复归档不新增", History.archive(null, Arrays.asList(pc, mob)), 0);
        eq("归档：重复后仍 2 条", History.archiveCount(null), 2);

        Game mobNextDay = game("mobile", "Calico（Android）");
        mobNextDay.startMs = mob.startMs + day;
        mobNextDay.endMs = mob.endMs + day;
        eq("归档：同标题同档期不重复", History.archive(null, Arrays.asList(mobNextDay)), 0);

        Game pcAgain = game("pc", "Monument Valley 3");
        pcAgain.startMs = pc.startMs + 10 * day;
        pcAgain.endMs = pc.endMs + 10 * day;
        eq("归档：同标题换期算新条目", History.archive(null, Arrays.asList(pcAgain)), 1);
        eq("归档：换期后 3 条", History.archiveCount(null), 3);

        Game sameTitlePc = game("pc", "Calico（Android）");
        sameTitlePc.startMs = mob.startMs;
        sameTitlePc.endMs = mob.endMs;
        eq("归档：同标题不同类别分开", History.archive(null, Arrays.asList(sameTitlePc)), 1);
        eq("归档：分类后 4 条", History.archiveCount(null), 4);

        // 刷新合并联动：换期后旧条目仍在归档里
        resetPrefs();
        Game week1 = game("pc", "Week One Game");
        week1.startMs = now - 8 * day;
        week1.endMs = now - day;
        week1.image = "img1";
        week1.url = "url1";
        Prefs.mergeAndSaveGames(null, Arrays.asList(week1), null);
        eq("刷新合并：归档写入当期 PC", History.archiveCount(null), 1);
        Game week2 = game("pc", "Week Two Game");
        week2.startMs = now - 3600_000L;
        week2.endMs = now + 6 * day;
        week2.image = "img2";
        week2.url = "url2";
        Prefs.mergeAndSaveGames(null, Arrays.asList(week2), null);
        List<History.Item> after = History.loadArchive(null);
        eq("换期刷新：归档保留旧条目并新增新条目", after.size(), 2);
        boolean hasOld = false, hasNew = false;
        for (History.Item it : after) {
            if (it.title.equals("Week One Game")) hasOld = true;
            if (it.title.equals("Week Two Game")) hasNew = true;
        }
        check("换期后归档仍含旧游戏", hasOld);
        check("换期后归档含新游戏", hasNew);

        // 内置 + 本地归档三路合并：同一条只补字段，不重复、不覆盖原档期
        List<History.Item> base = new ArrayList<>();
        History.Item bundled = new History.Item();
        bundled.title = "Control";
        bundled.startMs = now;
        bundled.endMs = now + 7 * day;
        base.add(bundled);
        History.Item archSame = new History.Item();
        archSame.title = "Control";
        archSame.startMs = now + day;
        archSame.endMs = now + 8 * day;
        archSame.img = "arc.jpg";
        archSame.url = "arc-url";
        archSame.kind = 0;
        History.Item archNew = new History.Item();
        archNew.title = "New Mobile Game（Android）";
        archNew.startMs = now - 2 * day;
        archNew.endMs = now + 5 * day;
        archNew.img = "new.jpg";
        archNew.url = "new-url";
        archNew.kind = 1;
        History.mergeArchivedInto(base, Arrays.asList(archSame, archNew));
        eq("三路合并：内置同条目不重复", base.size(), 2);
        check("三路合并：补全空 URL/封面", base.get(0).url.equals("arc-url") && base.get(0).img.equals("arc.jpg"));
        check("三路合并：原档期不被归档覆盖", base.get(0).startMs == now && base.get(0).endMs == now + 7 * day);
        check("三路合并：归档新条目保留类别", base.get(1).title.equals("New Mobile Game（Android）") && base.get(1).kind == 1);

        // 归档是全局的，不随账号清空删除
        Prefs.clearAllAccounts(null);
        eq("清空账号：本地归档保留", History.archiveCount(null), 2);
    }

    private static FakePrefs resetPrefs() {
        FakePrefs fp = new FakePrefs();
        Prefs.useTestPreferencesForTests(fp);
        return fp;
    }

    private static Set<String> set(String... xs) {
        return new HashSet<>(Arrays.asList(xs));
    }

    private static Game game(String kind, String title) {
        Game g = new Game();
        g.kind = kind;
        g.title = title;
        g.id = kind + ":" + title;
        return g;
    }
}