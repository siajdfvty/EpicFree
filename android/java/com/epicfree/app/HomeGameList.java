package com.epicfree.app;

import android.graphics.drawable.GradientDrawable;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 主页免费游戏列表渲染与单行「领取 / 不领取」就地切换。
 * 从 MainActivity 拆出，避免 Activity 同时承担页面状态与列表渲染细节。
 */
final class HomeGameList {
    private final MainActivity a;
    private final LinearLayout listPc, listMobile, listExtra, listDeal;
    private final TextView tvPcHeader, tvMobileHeader, tvExtraHeader, tvDealHeader, tvGamesUpdated;
    private List<Game> games = new ArrayList<>();
    private int todoCount = 0;

    HomeGameList(MainActivity a) {
        this.a = a;
        listPc = a.findViewById(R.id.listPc);
        listMobile = a.findViewById(R.id.listMobile);
        listExtra = a.findViewById(R.id.listExtra);
        listDeal = a.findViewById(R.id.listDeal);
        tvPcHeader = a.findViewById(R.id.tvPcHeader);
        tvMobileHeader = a.findViewById(R.id.tvMobileHeader);
        tvExtraHeader = a.findViewById(R.id.tvExtraHeader);
        tvDealHeader = a.findViewById(R.id.tvDealHeader);
        tvGamesUpdated = a.findViewById(R.id.tvGamesUpdated);
    }

    List<Game> games() { return games; }
    int todoCount() { return todoCount; }
    void setUpdatedText(String text) { tvGamesUpdated.setText(text); }

    void render(List<Game> list) {
        games = list == null ? new ArrayList<>() : list;
        listPc.removeAllViews();
        listMobile.removeAllViews();
        listExtra.removeAllViews();
        listDeal.removeAllViews();
        todoCount = 0;
        LayoutInflater inf = LayoutInflater.from(a);
        long now = System.currentTimeMillis();
        final boolean logged = Prefs.getLogin(a) == 1;
        // 一次渲染只读取一次 SharedPreferences 快照，避免每行重复解析 claimed / results / ownedTitles
        final Set<String> skippedIds = Prefs.getSkippedIds(a);
        final JSONObject claimedMap = logged ? Prefs.getClaimed(a) : new JSONObject();
        final JSONObject resultsMap = logged ? Prefs.getGameResults(a) : new JSONObject();
        final Set<String> ownedSet = logged ? Prefs.ownedNormSet(a) : new HashSet<>();
        final Set<String> pcConflictKeys = logged ? History.pcConflictKeys(games) : new HashSet<>();
        int nPc = 0, nMobile = 0, nExtra = 0, nDeal = 0;
        for (Game g : games) {
            boolean cur = g.isCurrent();
            boolean soon = g.upcoming && g.startMs > now && g.startMs - now <= 8L * 24 * 3600 * 1000;
            if (!cur && !soon) continue;
            boolean isExtra = "extra".equals(g.kind);
            boolean isMobile = "mobile".equals(g.kind);
            boolean isDeal = "deal".equals(g.kind);
            LinearLayout target;
            if (isDeal) { target = listDeal; nDeal++; }
            else if (isExtra) { target = listExtra; nExtra++; }
            else if (isMobile) { target = listMobile; nMobile++; }
            else { target = listPc; nPc++; }

            View row = inf.inflate(R.layout.item_game, target, false);
            // 点整行用应用内浏览器打开该游戏的商店页面（右侧按钮/外部浏览器按钮各自处理点击，不会冲突）
            row.setClickable(true);
            row.setOnClickListener(v -> a.openGameInApp(g));
            // 「外部浏览器」文字按钮：用系统外部浏览器打开该游戏的商店页面
            row.findViewById(R.id.btnGameExternal).setOnClickListener(v -> {
                Prefs.log(a, "外部浏览器打开：" + g.title);
                Web.openExternalBrowser(a, g);
            });
            ImageLoader.load(a, (ImageView) row.findViewById(R.id.ivGameIcon), g.image);
            ((TextView) row.findViewById(R.id.tvGameTitle)).setText(g.title);
            String sub;
            if (g.upcoming) {
                sub = "即将开始 · " + MainActivity.fmtTime(g.startMs, "MM-dd HH:mm") + " 起免费";
            } else if (isExtra) {
                sub = "限时喜加一 · 限时免费" + (g.regionBlocked ? " · 国区账号可能不可领" : "");
            } else if (isDeal) {
                sub = "发行商限免 · -100%" + (g.endMs > now ? " · 截止 " + MainActivity.fmtTime(g.endMs, "MM-dd HH:mm") : "")
                        + (g.originalPrice > 0 ? " · 原价 " + MainActivity.fmtPrice(g) : "")
                        + (g.regionBlocked ? " · 国区账号可能不可领" : "");
            } else {
                String lead = isMobile ? "安卓手游 · " : "";
                sub = lead + "截止 " + MainActivity.fmtTime(g.endMs, "MM-dd HH:mm") + (g.originalPrice > 0 ? " · 原价 " + MainActivity.fmtPrice(g) : "")
                        + (g.regionBlocked ? " · 国区账号可能不可领" : "");
            }
            ((TextView) row.findViewById(R.id.tvGameSub)).setText(sub);

            final boolean skipped = skippedIds.contains(g.id);
            JSONObject claimedRow = logged ? claimedMap.optJSONObject(g.id) : null;
            String st = claimedRow == null ? "" : claimedRow.optString("st", "");   // 未登录不显示上一个账号的「已领取」
            final boolean owned = cur && logged && (st.length() > 0
                    || History.matchesRemoteForGame(g, ownedSet, pcConflictKeys));
            // 地区不可领只在登录后识别并显示（未登录不预判）；PC 周免仅提示「可能不可领」，按商店页实际状态识别
            final boolean blocked = cur && logged && g.hardRegionBlocked();

            // 未领取原因（登录后按最近一次结果 / 手动不领取 / 地区限制 / 尚未领取显示）
            String reason = "";
            int reasonColor = R.color.orange;
            if (cur && !g.upcoming && !owned) {
                if (skipped) {
                    String auto = autoSkipReason(logged ? resultsMap.optJSONObject(g.id) : null);
                    reason = auto.length() > 0 ? "已设为不领取（" + auto + "）" : "已手动设为不领取";
                } else if (blocked) {
                    reason = "当前账号所在地区不可领，已自动跳过";
                } else if (logged) {
                    JSONObject gr = resultsMap.optJSONObject(g.id);
                    if (gr != null) {
                        String rst = gr.optString("st", "");
                        String rtx = gr.optString("text", "");
                        if (("skipped".equals(rst) || "failed".equals(rst) || "pending".equals(rst)) && rtx.length() > 0) {
                            reason = rtx;
                            if ("failed".equals(rst)) reasonColor = R.color.red;
                        }
                    }
                    if (reason.length() == 0) reason = "尚未领取";
                } else {
                    reason = "尚未领取（登录后自动识别并领取）";
                }
            }
            TextView tvReason = row.findViewById(R.id.tvGameReason);
            if (reason.length() > 0) {
                tvReason.setVisibility(View.VISIBLE);
                tvReason.setText("未领取原因：" + reason);
                tvReason.setTextColor(a.getColor(reasonColor));
            } else {
                tvReason.setVisibility(View.GONE);
            }

            // 合并后的单个按钮：已入库=绿色，领取=蓝色，不领取=红色（即将开始/已结束/地区不可领=灰色）
            TextView chip = row.findViewById(R.id.tvGameChip);
            String label;
            int bg, fg;
            if (g.upcoming) { label = "即将开始"; bg = R.color.chip_off_bg; fg = R.color.chip_off_fg; }
            else if (!cur) { label = "已结束"; bg = R.color.chip_off_bg; fg = R.color.chip_off_fg; }
            else if (owned) { label = "已入库"; bg = R.color.green; fg = R.color.btn_primary_fg; }
            else if (blocked) { label = "地区不可领"; bg = R.color.chip_off_bg; fg = R.color.chip_off_fg; }
            else if (skipped) { label = "不领取"; bg = R.color.red; fg = R.color.btn_primary_fg; }
            else { label = "领取"; bg = R.color.accent; fg = R.color.btn_primary_fg; }
            chip.setText(label);
            chip.setTextColor(a.getColor(fg));
            if (chip.getBackground() instanceof GradientDrawable) {
                ((GradientDrawable) chip.getBackground().mutate()).setColor(a.getColor(bg));
            }
            if (cur && !g.upcoming && !owned && !blocked) {
                if (!skipped) todoCount++;
                chip.setOnClickListener(v -> {
                    boolean ns = !Prefs.isSkipped(a, g.id);
                    Prefs.setSkipped(a, g.id, ns);
                    todoCount = ns ? Math.max(0, todoCount - 1) : todoCount + 1;
                    // 只就地更新这一行的按钮和未领取原因，不重建整个列表，避免点击后延迟和列表跳动
                    applyToggleState(g, ns, chip, tvReason, logged);
                    a.resetClaimButton();
                    new Thread(() -> Prefs.log(a, (ns ? "选择不领取：" : "恢复领取：") + g.title)).start();
                });
            } else if (owned) {
                chip.setOnClickListener(v -> a.toast("「" + g.title + "」已在 Epic 库中"));
            } else if (blocked) {
                chip.setOnClickListener(v -> a.toast("「" + g.title + "」在当前账号所在地区不可领，已自动跳过"));
            } else {
                chip.setOnClickListener(null);
            }

            target.addView(row);
        }
        addEmptyHint(listPc, nPc);
        addEmptyHint(listMobile, nMobile);
        addEmptyHint(listExtra, nExtra);
        addEmptyHint(listDeal, nDeal);
        tvPcHeader.setText("电脑游戏（PC） · " + nPc + " 个");
        tvMobileHeader.setText("安卓手游 · " + nMobile + " 个");
        tvExtraHeader.setText("限时喜加一（其他限免礼包 / DLC） · " + nExtra + " 个");
        tvDealHeader.setText("发行商限免（-100%） · " + nDeal + " 个");
        a.resetClaimButton();
        long at = Prefs.getGamesAt(a);
        tvGamesUpdated.setText(at > 0 ? "更新于 " + MainActivity.fmtTime(at, "MM-dd HH:mm") + " · 每天 00:07 / 12:07 自动检查" : "");
    }

    /** 点击「领取 / 不领取」后就地刷新当前行的按钮颜色、原因文字和一键领取数量。 */
    private void applyToggleState(Game g, boolean skipped, TextView chip, TextView tvReason, boolean logged) {
        chip.setText(skipped ? "不领取" : "领取");
        chip.setTextColor(a.getColor(R.color.btn_primary_fg));
        if (chip.getBackground() instanceof GradientDrawable) {
            ((GradientDrawable) chip.getBackground().mutate()).setColor(a.getColor(skipped ? R.color.red : R.color.accent));
        }
        String reason;
        int reasonColor = R.color.orange;
        if (skipped) {
            String auto = autoSkipReason(logged ? Prefs.getGameResult(a, g.id) : null);
            reason = auto.length() > 0 ? "已设为不领取（" + auto + "）" : "已手动设为不领取";
        } else if (logged) {
            reason = "";
            JSONObject gr = Prefs.getGameResult(a, g.id);
            if (gr != null) {
                String rst = gr.optString("st", "");
                String rtx = gr.optString("text", "");
                if (("skipped".equals(rst) || "failed".equals(rst) || "pending".equals(rst)) && rtx.length() > 0) {
                    reason = rtx;
                    if ("failed".equals(rst)) reasonColor = R.color.red;
                }
            }
            if (reason.length() == 0) reason = "尚未领取";
        } else {
            reason = "尚未领取（登录后自动识别并领取）";
        }
        tvReason.setVisibility(View.VISIBLE);
        tvReason.setText("未领取原因：" + reason);
        tvReason.setTextColor(a.getColor(reasonColor));
    }

    /** 自动跳过（需要基础游戏 / 地区平台不可用）并已设为「不领取」的简短原因；没有这类结果返回空串。 */
    private static String autoSkipReason(JSONObject gr) {
        if (gr == null || !"skipped".equals(gr.optString("st", ""))) return "";
        String t = gr.optString("text", "");
        if (t.endsWith("，已跳过")) t = t.substring(0, t.length() - 4);
        return t;
    }

    private void addEmptyHint(LinearLayout parent, int count) {
        if (count > 0) return;
        TextView tv = new TextView(a);
        tv.setText("本期暂无");
        tv.setTextColor(a.getColor(R.color.sub));
        tv.setTextSize(12);
        tv.setPadding(0, Util.dp(a, 4), 0, Util.dp(a, 10));
        parent.addView(tv);
    }
}