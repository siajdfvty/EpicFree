package com.epicfree.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

/** 通知渠道与通知构建。 */
public final class Notifier {
    public static final String CH_PROGRESS = "progress";
    public static final String CH_RESULT = "result";
    public static final int ID_PROGRESS = 1001;
    public static final int ID_RESULT = 1002;
    public static final int ID_ACTION = 1003;

    private Notifier() {}

    public static void ensureChannels(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel p = new NotificationChannel(CH_PROGRESS, c.getString(R.string.channel_progress), NotificationManager.IMPORTANCE_LOW);
            p.setShowBadge(false);
            nm.createNotificationChannel(p);
            NotificationChannel r = new NotificationChannel(CH_RESULT, c.getString(R.string.channel_result), NotificationManager.IMPORTANCE_DEFAULT);
            r.setShowBadge(true);
            nm.createNotificationChannel(r);
        }
    }

    private static PendingIntent openMain(Context c) {
        Intent i = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, 1, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent openClaim(Context c) {
        Intent i = new Intent(c, ClaimActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(c, 2, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent openResult(Context c) {
        Intent i = new Intent(c, ResultActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, 3, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** 进度通知点击：进入只观察后台领取任务的运行界面，不新建领取任务。 */
    private static PendingIntent openClaimObserver(Context c) {
        Intent i = new Intent(c, ClaimActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        i.putExtra(ClaimActivity.EXTRA_OBSERVE, true);
        return PendingIntent.getActivity(c, 4, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static Notification.Builder nb(Context c, String ch) {
        return new Notification.Builder(c, ch)
                .setSmallIcon(R.drawable.ic_stat)
                .setColor(c.getColor(R.color.accent));
    }

    public static Notification progress(Context c, String text) {
        ensureChannels(c);
        Notification.Builder b = nb(c, CH_PROGRESS)
                .setContentTitle(c.getString(R.string.notif_title_app))
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openClaimObserver(c));
        return b.build();
    }

    public static void updateProgress(Context c, String text) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(ID_PROGRESS, progress(c, text));
        } catch (Exception e) { Util.warn("Notifier", e); }
    }

    public static void result(Context c, String title, String text, boolean openClaim) {
        try {
            ensureChannels(c);
            Notification.Builder b = nb(c, CH_RESULT)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setAutoCancel(true)
                    .setContentIntent(openClaim ? openClaim(c) : openMain(c));
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(ID_RESULT, b.build());
        } catch (Exception e) { Util.warn("Notifier", e); }
    }

    /** 领取结束通知：点开进入「上一次领取结果」详情页，看领取了哪些、没领到的原因 */
    public static void resultDetailed(Context c, String title, String text) {
        try {
            ensureChannels(c);
            Notification.Builder b = nb(c, CH_RESULT)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text + "\n" + c.getString(R.string.notif_detail_hint)))
                    .setOnlyAlertOnce(true)
                    .setAutoCancel(true)
                    .setContentIntent(openResult(c));
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(ID_RESULT, b.build());
        } catch (Exception e) { Util.warn("Notifier", e); }
    }

    /** 领取结束后的统一结果通知（领取页与后台服务共用）。 */
    public static void resultForRun(Context c, String summary, int claimed, int existed, int failed, int pending, String syncNote) {
        String body = c.getString(R.string.notif_run_prefix) + summary
                + (syncNote != null && syncNote.length() > 0 ? c.getString(R.string.notif_run_sep) + syncNote : "");
        if (claimed > 0 || existed > 0 || pending > 0) {
            resultDetailed(c, c.getString(R.string.notif_run_title, summary), body);
        } else if (failed > 0) {
            resultDetailed(c, c.getString(R.string.notif_run_unfinished), body + c.getString(R.string.notif_run_unfinished_hint));
        }
    }

    /** 已知 id 列表只保留最近 300 条，避免长期使用后无上限增长。 */
    private static final int KNOWN_MAX = 300;

    private static String trimKnownCsv(String csv) {
        if (csv == null || csv.length() == 0) return "";
        java.util.ArrayList<String> ids = new java.util.ArrayList<>();
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (String part : csv.split(",")) {
            String s = part.trim();
            if (s.length() > 0 && seen.add(s)) ids.add(s);
        }
        StringBuilder sb = new StringBuilder();
        int from = Math.max(0, ids.size() - KNOWN_MAX);
        for (int i = from; i < ids.size(); i++) {
            if (sb.length() > 0) sb.append(',');
            sb.append(ids.get(i));
        }
        return sb.toString();
    }

    /** 发现需要发人工操作通知（验证码 / 登录失效等）。 */
    public static void actionNeeded(Context c, String text) {
        try {
            ensureChannels(c);
            Notification.Builder b = nb(c, CH_RESULT)
                    .setContentTitle(c.getString(R.string.notif_action_title))
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setAutoCancel(true)
                    .setContentIntent(openClaim(c));
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(ID_ACTION, b.build());
        } catch (Exception e) { Util.warn("Notifier", e); }
    }

    public static void cancelAction(Context c) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(ID_ACTION);
        } catch (Exception e) { Util.warn("Notifier", e); }
    }

    private static boolean isKnown(CharSequence knownCsv, String id) {
        // 兼容旧格式（首项前可能没有逗号、末项后没有逗号），统一补齐两边分隔符再判断
        return ("," + knownCsv + ",").contains("," + id + ",");
    }

    /** 把当前正在免费的条目标记为「已知」，不弹通知（后台自动领取用：领到会单独发结果通知）。 */
    public static void markKnown(Context c, java.util.List<Game> games) {
        try {
            if (games == null || games.isEmpty()) return;
            String known = Prefs.getKnownIds(c);
            StringBuilder all = new StringBuilder(known);
            boolean changed = false;
            for (Game g : games) {
                if (g == null || !g.isCurrent() || g.id == null || g.id.length() == 0) continue;
                if (isKnown(all, g.id)) continue;
                all.append(',').append(g.id);
                changed = true;
            }
            if (changed) Prefs.setKnownIds(c, trimKnownCsv(all.toString()));
        } catch (Exception e) { Util.warn("Notifier", e); }
    }

    /** 发现有新一期免费游戏可领时提醒一次（同一款游戏只提醒一次；已领取过的不再提醒）。 */
    public static void announceNewGames(Context c, java.util.List<Game> games) {
        try {
            if (games == null || games.isEmpty()) return;
            // 没给通知权限就先不记「已知」，等用户允许后再提醒
            if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) return;
            String known = Prefs.getKnownIds(c);
            StringBuilder all = new StringBuilder(known);
            StringBuilder names = new StringBuilder();
            int fresh = 0;
            for (Game g : games) {
                if (g == null || !g.isCurrent() || g.id == null || g.id.length() == 0) continue;
                if (isKnown(all, g.id)) continue;
                all.append(',').append(g.id);
                if (Prefs.claimedStatus(c, g.id).length() > 0) continue; // 已经领过：只记 id，不提醒
                fresh++;
                if (fresh <= 4) {
                    if (names.length() > 0) names.append("、");
                    names.append(g.title == null || g.title.length() == 0 ? c.getString(R.string.notif_default_game) : g.title);
                }
            }
            if (all.length() == known.length()) return;
            Prefs.setKnownIds(c, trimKnownCsv(all.toString()));
            if (fresh == 0) return;
            if (fresh > 4) names.append(" 等 ").append(fresh).append(" 个");
            result(c, c.getString(R.string.notif_new_games_title), c.getString(R.string.notif_new_games_body, names.toString()), false);
        } catch (Exception e) { Util.warn("Notifier", e); }
    }
}