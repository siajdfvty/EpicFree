package com.epicfree.app;

import android.app.AlertDialog;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/** 主页面「切换账号 / 清除账号 / 清除全部登录 Cookie」相关对话框与流程。 */
final class AccountDialogs {
    private AccountDialogs() {}

    static void showSwitchDialog(final MainActivity a) {
        final JSONArray accs = Prefs.getAccounts(a);
        final String cur = Prefs.getCurrentAccountId(a);
        final int login = Prefs.getLogin(a);

        final LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(a.dp(20), a.dp(4), a.dp(12), a.dp(8));
        final AlertDialog[] dlgRef = new AlertDialog[1];

        for (int i = 0; i < accs.length(); i++) {
            JSONObject o = accs.optJSONObject(i);
            if (o == null) continue;
            final String id = o.optString("id", "");
            if (id.length() == 0) continue;
            final String name = o.optString("name", "账号");
            String tag = "";
            if (id.equals(cur)) tag = login == 1 ? "（当前登录）" : "（上次使用）";

            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            TextView tvName = new TextView(a);
            tvName.setText(name + tag);
            tvName.setTextSize(16);
            tvName.setTextColor(a.getColor(R.color.text));
            tvName.setSingleLine(true);
            tvName.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tvName.setPadding(0, a.dp(12), a.dp(6), a.dp(12));
            setSelectableBackground(a, tvName);
            tvName.setOnClickListener(v -> {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                confirmSwitchAccount(a, id);
            });
            row.addView(tvName, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvDel = new TextView(a);
            tvDel.setText("✕");
            tvDel.setTextSize(18);
            tvDel.setTextColor(a.getColor(R.color.red));
            tvDel.setGravity(Gravity.CENTER);
            tvDel.setContentDescription(a.getString(R.string.acct_delete_desc, name));
            setSelectableBorderlessBackground(a, tvDel);
            tvDel.setOnClickListener(v -> confirmDeleteAccount(a, id, name, dlgRef[0]));
            row.addView(tvDel, new LinearLayout.LayoutParams(a.dp(44), a.dp(44)));
            box.addView(row);
        }

        TextView other = dialogActionRow(a, a.getString(R.string.acct_login_other));
        other.setOnClickListener(v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            startLoginNewAccount(a);
        });
        box.addView(other);

        TextView clearAll = dialogActionRow(a, a.getString(R.string.acct_clear_all_cookies));
        clearAll.setOnClickListener(v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            confirmClearAllCookies(a);
        });
        box.addView(clearAll);

        ScrollView sv = new ScrollView(a);
        sv.addView(box);
        AlertDialog dlg = new AlertDialog.Builder(a)
                .setTitle(a.getString(R.string.acct_switch_title))
                .setView(sv)
                .create();
        dlgRef[0] = dlg;
        dlg.show();
    }

    private static void setSelectableBackground(MainActivity a, TextView v) {
        try {
            TypedValue tv = new TypedValue();
            if (a.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) {
                v.setBackgroundResource(tv.resourceId);
            }
        } catch (Exception e) {
            Prefs.log(a, "设置列表项背景失败：" + e.getClass().getSimpleName());
        }
    }

    private static void setSelectableBorderlessBackground(MainActivity a, TextView v) {
        try {
            TypedValue tv = new TypedValue();
            if (a.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)) {
                v.setBackgroundResource(tv.resourceId);
            }
        } catch (Exception e) {
            Prefs.log(a, "设置无边界按钮背景失败：" + e.getClass().getSimpleName());
        }
    }

    private static TextView dialogActionRow(MainActivity a, String text) {
        TextView tv = new TextView(a);
        tv.setText(text);
        tv.setTextSize(16);
        tv.setTextColor(a.getColor(R.color.text));
        tv.setPadding(0, a.dp(14), 0, a.dp(14));
        setSelectableBackground(a, tv);
        return tv;
    }

    private static void confirmSwitchAccount(final MainActivity a, final String id) {
        final String name = Prefs.getAccountName(a, id);
        final String cur = Prefs.getCurrentAccountId(a);
        final int login = Prefs.getLogin(a);
        if (id.equals(cur) && login == 1) { a.toast(a.getString(R.string.acct_already_current, name)); return; }
        new AlertDialog.Builder(a)
                .setTitle(a.getString(R.string.acct_switch_confirm_title, name))
                .setMessage(a.getString(R.string.acct_switch_confirm_msg, name))
                .setNegativeButton(a.getString(R.string.acct_cancel), null)
                .setPositiveButton(a.getString(R.string.acct_continue), (d2, w2) -> {
                    CookieStore.snapshotCurrentAccount(a);
                    a.clearCookiesThen(() -> {
                        Scheduler.stopResume(a, "已切换账号，已取消中断续跑");
                        Prefs.logout(a, true);
                        Prefs.setPendingAccount(a, id);
                        String snap = Prefs.getCookieSnapshot(a, id);
                        if (snap != null && snap.length() > 0 && !CookieStore.hasIdSession(snap)) {
                            // 旧版快照只存了商店会话，没有 /id 账号中心会话：切过去仍会被要求登录，清掉让用户重新登录一次
                            Prefs.setCookieSnapshot(a, id, "");
                            Prefs.log(a, "切换账号：「" + name + "」的旧登录快照缺少账号中心会话，请重新登录一次");
                            a.refreshUi();
                            a.toast(a.getString(R.string.acct_expired_need_relogin, name));
                            a.openLogin();
                        } else if (snap != null && snap.length() > 0) {
                            CookieStore.restore(a, snap, restored -> {
                                Prefs.log(a, "切换账号：准备登录「" + name + "」" + (restored ? "（已恢复登录快照，正在验证自动登录）" : "（快照恢复失败，打开登录页）"));
                                a.refreshUi();
                                if (restored) {
                                    a.stopProbeAndRecycle();
                                    a.toast(a.getString(R.string.acct_auto_login_trying, name));
                                    android.content.Intent i = new android.content.Intent(a, StoreWebActivity.class);
                                    // 直接打开商店免费页验证登录态（实测比走 /auth/login 的 SSO 跳转可靠：
                                    // 后者容易被 Epic 登录页的人机验证/改密流程挡回登录表单，Cookie 明明有效也要求重新登录）
                                    i.putExtra(StoreWebActivity.EXTRA_URL, Web.STORE_FREE_URL);
                                    i.putExtra(StoreWebActivity.EXTRA_AUTO_LOGIN, true);
                                    a.startActivity(i);
                                } else {
                                    a.openLogin();
                                }
                            });
                        } else {
                            Prefs.log(a, "切换账号：准备登录「" + name + "」（没有可用登录快照，打开登录页）");
                            a.refreshUi();
                            a.openLogin();
                        }
                    });
                }).show();
    }

    private static void startLoginNewAccount(MainActivity a) {
        CookieStore.snapshotCurrentAccount(a);
        a.clearCookiesThen(() -> {
            Scheduler.stopResume(a, "已切换账号，已取消中断续跑");
            Prefs.logout(a, true);
            Prefs.setPendingAccount(a, "");
            Prefs.log(a, "切换账号：准备登录新账号");
            a.refreshUi();
            a.openLogin();
        });
    }

    private static void confirmDeleteAccount(final MainActivity a, final String id, final String name, final AlertDialog parent) {
        final boolean isCurrent = id.equals(Prefs.getCurrentAccountId(a));
        String msg = a.getString(isCurrent ? R.string.acct_confirm_delete_current : R.string.acct_confirm_delete_other, name);
        new AlertDialog.Builder(a)
                .setTitle(a.getString(R.string.acct_confirm_delete_title, name))
                .setMessage(msg)
                .setNegativeButton(a.getString(R.string.acct_cancel), null)
                .setPositiveButton(a.getString(R.string.acct_delete), (d, w) -> {
                    if (parent != null && parent.isShowing()) parent.dismiss();
                    deleteSingleAccount(a, id, name, isCurrent);
                }).show();
    }

    private static void deleteSingleAccount(final MainActivity a, final String id, final String name, final boolean isCurrent) {
        if (isCurrent) {
            a.stopProbeAndRecycle();
            a.clearCookiesThen(() -> {
                Scheduler.stopResume(a, "已清除当前账号，已取消中断续跑");
                Prefs.deleteAccount(a, id);
                a.autoSyncAttemptedAccount = "";
                a.lastLoginSig = a.loginSignature();
                Prefs.log(a, "已清除账号「" + name + "」（含登录快照和本机领取记录）");
                a.refreshUi();
                a.refreshGames(true, "清除账号后自动刷新本期免费内容");
                a.toast(a.getString(R.string.acct_deleted, name));
                if (!a.isFinishing() && !a.isDestroyed()) showSwitchDialog(a);
            });
        } else {
            Prefs.deleteAccount(a, id);
            Prefs.log(a, "已清除账号「" + name + "」（含登录快照和本机领取记录）");
            a.refreshUi();
            a.toast(a.getString(R.string.acct_deleted, name));
            showSwitchDialog(a);
        }
    }

    private static void confirmClearAllCookies(final MainActivity a) {
        new AlertDialog.Builder(a)
                .setTitle(a.getString(R.string.acct_clear_all_cookies))
                .setMessage(a.getString(R.string.acct_clear_all_confirm_msg))
                .setNegativeButton(a.getString(R.string.acct_cancel), null)
                .setPositiveButton(a.getString(R.string.acct_clear_all_btn), (d, w) -> clearAllLoginCookies(a)).show();
    }

    private static void clearAllLoginCookies(final MainActivity a) {
        a.clearCookiesThen(() -> {
            Scheduler.stopResume(a, "已清除全部登录 Cookie，已取消中断续跑");
            Prefs.clearAllAccounts(a);
            a.autoSyncAttemptedAccount = "";
            Prefs.log(a, "已清除全部登录 Cookie（退出当前账号，删除全部登录快照、已保存账号及其本机记录）");
            a.lastLoginSig = a.loginSignature();
            a.refreshUi();
            a.refreshGames(true, "清除全部登录 Cookie 后自动刷新本期免费内容");
            a.toast(a.getString(R.string.acct_clear_all_done));
        });
    }
}