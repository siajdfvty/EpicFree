package com.epicfree.app;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.Map;

/** 领取页的条目行 / 状态标签绘制（与 Activity 生命周期无关，便于复用与阅读）。 */
final class ClaimUi {
    private ClaimUi() {}

    static String kindTitle(String kind) {
        if ("mobile".equals(kind)) return "安卓手游";
        if ("extra".equals(kind)) return "限时喜加一（其他限免礼包 / DLC）";
        if ("deal".equals(kind)) return "发行商限免（-100%）";
        return "电脑游戏（PC）";
    }

    static String subtitle(Game g) {
        StringBuilder sb = new StringBuilder();
        if ("mobile".equals(g.kind)) sb.append("安卓手游 · ");
        else if ("extra".equals(g.kind)) sb.append("限时喜加一 · ");
        else if ("deal".equals(g.kind)) sb.append("发行商限免 · -100% · ");
        if (g.endMs > 0) sb.append("截止 ").append(MainActivity.fmtTime(g.endMs, "MM-dd HH:mm"));
        if (g.originalPrice > 0) sb.append(" · 原价 ").append(MainActivity.fmtPrice(g));
        if (("extra".equals(g.kind) || "deal".equals(g.kind)) && g.regionBlocked) sb.append(" · 国区账号可能不可领");
        return sb.toString();
    }

    static void renderRows(Activity a, LinearLayout listGames, List<Game> games, Map<String, TextView> chips) {
        listGames.removeAllViews();
        chips.clear();
        LayoutInflater inf = LayoutInflater.from(a);
        String lastKind = "";
        for (Game g : games) {
            String k = g.kind == null ? "pc" : g.kind;
            if (!k.equals(lastKind)) {
                lastKind = k;
                TextView head = new TextView(a);
                head.setText(kindTitle(k));
                head.setTextColor(a.getColor(R.color.text));
                head.setTextSize(13);
                head.setTypeface(Typeface.DEFAULT_BOLD);
                head.setPadding(Util.dp(a, 4), Util.dp(a, 6), 0, Util.dp(a, 4));
                listGames.addView(head);
            }
            View row = inf.inflate(R.layout.item_game, listGames, false);
            // 领取进度行不需要「外部浏览器」按钮，隐藏并避免误触
            row.findViewById(R.id.btnGameExternal).setVisibility(View.GONE);
            ImageLoader.load(a, (ImageView) row.findViewById(R.id.ivGameIcon), g.image);
            ((TextView) row.findViewById(R.id.tvGameTitle)).setText(g.title);
            ((TextView) row.findViewById(R.id.tvGameSub)).setText(subtitle(g));
            TextView chip = row.findViewById(R.id.tvGameChip);
            chips.put(g.id, chip);
            paintChip(chip, g.status, g.statusText);
            listGames.addView(row);
        }
    }

    static void paintChip(TextView chip, String status, String text) {
        int bg = R.color.chip_off_bg, fg = R.color.chip_off_fg;
        String label;
        if (Protocol.S_CLAIMED.equals(status)) { label = "已领取"; bg = R.color.chip_ok_bg; fg = R.color.chip_ok_fg; }
        else if (Protocol.S_EXISTED.equals(status)) { label = "已在库中"; bg = R.color.chip_ok_bg; fg = R.color.chip_ok_fg; }
        else if (Protocol.S_SKIPPED.equals(status)) { label = "已跳过"; }
        else if (Protocol.S_PENDING.equals(status) || Protocol.S_SUBMITTED.equals(status)) {
            label = (text == null || text.length() == 0) ? "待确认" : text;
            bg = R.color.chip_wait_bg;
            fg = R.color.chip_wait_fg;
        }
        else if (Protocol.S_NOTRUN.equals(status)) { label = "未尝试"; }
        else if (Protocol.S_RUNNING.equals(status)) {
            label = (text == null || text.length() == 0) ? "进行中" : text;
            bg = R.color.chip_wait_bg;
            fg = R.color.chip_wait_fg;
        }
        else if (status != null && status.length() > 0) {
            label = (text == null || text.length() == 0) ? "未完成" : text;
            bg = R.color.chip_err_bg;
            fg = R.color.chip_err_fg;
        }
        else { label = "等待中"; }
        chip.setText(label);
        android.content.Context c = chip.getContext();
        chip.setTextColor(c.getColor(fg));
        if (chip.getBackground() instanceof GradientDrawable) {
            ((GradientDrawable) chip.getBackground().mutate()).setColor(c.getColor(bg));
        }
    }
}