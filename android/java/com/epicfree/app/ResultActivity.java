package com.epicfree.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 通知点开后展示上一次领取结果：领取 / 已入库的条目，以及没领到的条目和原因。 */
public class ResultActivity extends Activity {
    private TextView tvMeta;
    private LinearLayout list;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_result);
        tvMeta = findViewById(R.id.tvResultMeta);
        list = findViewById(R.id.listResult);
        findViewById(R.id.btnResultBack).setOnClickListener(v -> finish());
        render();
    }

    private void render() {
        list.removeAllViews();
        String raw = Prefs.getLastResult(this);
        if ((raw == null || raw.length() == 0) && Prefs.getLastRunAt(this) > 0) {
            Results.save(this, Prefs.getLastRunSummary(this), "", null);
            raw = Prefs.getLastResult(this);
        }
        JSONObject root = null;
        try { root = new JSONObject(raw); } catch (Exception e) { Util.warn("ResultActivity", e); }
        if (root == null || root.optJSONArray("items") == null) {
            tvMeta.setText("还没有领取记录。完成一次领取后，通知点开会显示详细结果。");
            return;
        }
        // 兼容上一版保存的旧详情（没有封面/商城链接）：用缓存列表重建一次
        JSONArray oldItems = root.optJSONArray("items");
        JSONObject first = oldItems != null && oldItems.length() > 0 ? oldItems.optJSONObject(0) : null;
        if (first != null && !first.has("image")) {
            Results.save(this, root.optString("summary", ""), root.optString("sync", ""), null);
            try { root = new JSONObject(Prefs.getLastResult(this)); } catch (Exception e) { Util.warn("ResultActivity", e); }
        }
        long time = root.optLong("time", 0);
        String summary = root.optString("summary", "");
        String sync = root.optString("sync", "");
        StringBuilder meta = new StringBuilder();
        if (time > 0) meta.append(MainActivity.fmtTime(time, "MM-dd HH:mm"));
        if (summary.length() > 0) { if (meta.length() > 0) meta.append(" · "); meta.append(summary); }
        if (sync.length() > 0) meta.append("\n").append(sync);
        tvMeta.setText(meta.toString());

        JSONArray items = root.optJSONArray("items");
        List<JSONObject> got = new ArrayList<>();
        List<JSONObject> miss = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o == null) continue;
            String st = o.optString("st", "");
            if ("claimed".equals(st) || "existed".equals(st)) got.add(o);
            else miss.add(o);
        }

        addSection("已领取 / 已入库（" + got.size() + " 个）");
        if (got.isEmpty()) addEmpty("本次没有领取或确认入库的条目");
        for (JSONObject o : got) addRow(o, true);

        addSection("没有领取（" + miss.size() + " 个）");
        if (miss.isEmpty()) addEmpty("全部都已领取");
        for (JSONObject o : miss) addRow(o, false);
    }

    private void addSection(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(getColor(R.color.text));
        tv.setTextSize(15);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(2), dp(10), 0, dp(6));
        list.addView(tv);
    }

    private void addEmpty(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(getColor(R.color.sub));
        tv.setTextSize(12);
        tv.setPadding(dp(2), dp(2), 0, dp(8));
        list.addView(tv);
    }

    private void addRow(JSONObject o, boolean owned) {
        String title = o.optString("title", "");
        String st = o.optString("st", "");
        String reason = o.optString("reason", "");
        String image = o.optString("image", "");
        String url = o.optString("url", "");
        String direct = o.optString("directUrl", "");

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.bg_card_small);
        row.setPadding(dp(10), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rp.bottomMargin = dp(8);
        row.setLayoutParams(rp);
        // 点条目进入该游戏的商城页面
        row.setClickable(true);
        row.setOnClickListener(v -> openStore(url, direct, title));

        ImageView icon = new ImageView(this);
        icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        icon.setBackgroundResource(R.drawable.bg_card_small);
        icon.setClipToOutline(true);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(50), dp(50));
        ip.rightMargin = dp(10);
        row.addView(icon, ip);
        if (image != null && image.length() > 0) ImageLoader.load(this, icon, image);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvTitle = new TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextColor(getColor(R.color.text));
        tvTitle.setTextSize(14);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        texts.addView(tvTitle);

        TextView tvReason = new TextView(this);
        String prefix = "notrun".equals(st) ? "未尝试：" : ("pending".equals(st) ? "状态：" : "未领取原因：");
        tvReason.setText(owned ? (reason.length() == 0 ? "已领取" : reason) : prefix + (reason.length() == 0 ? "未知" : reason));
        tvReason.setTextColor(getColor(owned ? R.color.sub : R.color.orange));
        tvReason.setTextSize(12);
        tvReason.setPadding(0, dp(3), 0, 0);
        texts.addView(tvReason);
        row.addView(texts);

        TextView badge = new TextView(this);
        String label;
        int color;
        if ("existed".equals(st)) { label = "已入库"; color = R.color.green; }
        else if ("claimed".equals(st)) { label = "已领取"; color = R.color.green; }
        else if ("skipped".equals(st)) { label = "已跳过"; color = R.color.orange; }
        else if ("pending".equals(st)) { label = "待确认"; color = R.color.orange; }
        else if ("notrun".equals(st)) { label = "未尝试"; color = R.color.orange; }
        else if ("failed".equals(st)) { label = "未完成"; color = R.color.red; }
        else { label = "未领取"; color = R.color.red; }
        badge.setText(label);
        badge.setTextColor(getColor(R.color.btn_primary_fg));
        badge.setTextSize(11);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setGravity(Gravity.CENTER);
        badge.setBackgroundResource(R.drawable.bg_chip);
        badge.setPadding(dp(10), dp(4), dp(10), dp(4));
        if (badge.getBackground() instanceof GradientDrawable) {
            ((GradientDrawable) badge.getBackground().mutate()).setColor(getColor(color));
        }
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bp.leftMargin = dp(10);
        row.addView(badge, bp);

        list.addView(row);
    }

    private void openStore(String url, String directUrl, String title) {
        String u = url;
        if ((u == null || u.length() == 0) && directUrl != null && directUrl.length() > 0) u = directUrl;
        if (u == null || u.length() == 0) {
            Toast.makeText(this, "这个条目没有商城页面链接", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = new Intent(this, StoreWebActivity.class);
        i.putExtra(StoreWebActivity.EXTRA_URL, u);
        i.putExtra(StoreWebActivity.EXTRA_FALLBACK_URL, Web.searchUrl(title));
        startActivity(i);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}