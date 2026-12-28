package com.epicfree.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import java.util.Locale;

/**
 * 国产系统「自启动」权限检测与跳转。
 * Android 没有统一的自启动权限 API：vivo / iQOO 可读取系统 provider 判断当前开关，
 * 其他品牌只能尽量打开对应管家的自启动管理页，再让用户手动确认。
 */
public final class AutoStartHelper {
    public static final int ALLOWED = 1;
    public static final int DENIED = 0;
    public static final int UNKNOWN = -1;

    private static final Uri VIVO_STARTUP_URI =
            Uri.parse("content://com.vivo.permissionmanager.provider.permission/bg_start_up_apps");

    private static final String[][] VIVO_COMPONENTS = {
            {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
            {"com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"},
            {"com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"},
            {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.PurviewTabActivity"},
            {"com.iqoo.secure", "com.iqoo.secure.safeguard.PurviewTabActivity"}
    };

    private static final String[][] XIAOMI_COMPONENTS = {
            {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"},
            {"com.miui.securitycenter", "com.miui.appmanager.ApplicationsDetailsActivity"}
    };

    private static final String[][] OPPO_COMPONENTS = {
            {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
            {"com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"},
            {"com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"},
            {"com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"},
            {"com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"}
    };

    private static final String[][] HUAWEI_COMPONENTS = {
            {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
            {"com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"},
            {"com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"}
    };

    private static final String[][] HONOR_COMPONENTS = {
            {"com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
            {"com.hihonor.systemmanager", "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity"}
    };

    private static final String[][] SAMSUNG_COMPONENTS = {
            {"com.samsung.android.sm_cn", "com.samsung.android.sm.ui.ram.AutoRunActivity"},
            {"com.samsung.android.sm", "com.samsung.android.sm.ui.ram.AutoRunActivity"},
            {"com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"}
    };

    private static final String[][] MEIZU_COMPONENTS = {
            {"com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity"}
    };

    private AutoStartHelper() {}

    /** 查询自启动开关：vivo / iQOO 可读系统 provider；其他机型返回 UNKNOWN。 */
    public static int check(Context ctx) {
        if (ctx == null || !isVivoFamily()) return UNKNOWN;
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(
                    VIVO_STARTUP_URI,
                    new String[]{"currentstate"},
                    "pkgname=?",
                    new String[]{ctx.getPackageName()},
                    null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex("currentstate");
                if (idx >= 0 && !c.isNull(idx)) {
                    int state = c.getInt(idx);
                    if (state == 0) return ALLOWED;   // vivo：0 = 允许自启动，1 = 禁止
                    if (state == 1) return DENIED;
                }
            }
        } catch (Throwable e) { Util.warn("AutoStartHelper", e); } finally {
            try { if (c != null) c.close(); } catch (Throwable e) { Util.warn("AutoStartHelper", e); }
        }
        return UNKNOWN;
    }

    public static boolean isVivoFamily() {
        String m = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.toLowerCase(Locale.ROOT);
        String b = Build.BRAND == null ? "" : Build.BRAND.toLowerCase(Locale.ROOT);
        return m.contains("vivo") || m.contains("iqoo") || b.contains("vivo") || b.contains("iqoo");
    }

    /** 打开系统自启动 / 权限管理页面；全部失败时退回本应用详情页。 */
    public static boolean openSettings(Context ctx) {
        if (ctx == null) return false;
        String pkg = ctx.getPackageName();
        if (isVivoFamily()) {
            // 优先打开应用权限详情页（设备管理 → 自启动 / 关联启动 / 悬浮窗 / 后台弹出界面）
            if (tryVivoPermissionDetail(ctx, pkg)) return true;
            if (tryComponents(ctx, VIVO_COMPONENTS, pkg)) return true;
        } else if (isXiaomiFamily()) {
            if (tryComponents(ctx, XIAOMI_COMPONENTS, pkg)) return true;
        } else if (isOppoFamily()) {
            if (tryComponents(ctx, OPPO_COMPONENTS, pkg)) return true;
        } else if (isHonorFamily()) {
            if (tryComponents(ctx, HONOR_COMPONENTS, pkg)) return true;
        } else if (isHuaweiFamily()) {
            if (tryComponents(ctx, HUAWEI_COMPONENTS, pkg)) return true;
        } else if (isSamsungFamily()) {
            if (tryComponents(ctx, SAMSUNG_COMPONENTS, pkg)) return true;
        } else if (isMeizuFamily()) {
            if (tryComponents(ctx, MEIZU_COMPONENTS, pkg)) return true;
        }
        return openAppDetails(ctx, pkg);
    }

    private static boolean tryVivoPermissionDetail(Context ctx, String pkg) {
        try {
            Intent i = new Intent("secure.intent.action.softPermissionDetail");
            i.setClassName("com.vivo.permissionmanager",
                    "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity");
            i.putExtra("packagename", pkg);
            ctx.startActivity(i);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean tryComponents(Context ctx, String[][] list, String pkg) {
        for (String[] c : list) {
            try {
                Intent i = new Intent();
                i.setComponent(new ComponentName(c[0], c[1]));
                i.putExtra("packagename", pkg);
                i.putExtra("packageName", pkg);
                i.putExtra("pkg_name", pkg);
                ctx.startActivity(i);
                return true;
            } catch (Throwable e) { Util.warn("AutoStartHelper", e); }
        }
        return false;
    }

    private static boolean openAppDetails(Context ctx, String pkg) {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.fromParts("package", pkg, null));
            ctx.startActivity(i);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isXiaomiFamily() {
        String m = (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER).toLowerCase(Locale.ROOT);
        String b = (Build.BRAND == null ? "" : Build.BRAND).toLowerCase(Locale.ROOT);
        return m.contains("xiaomi") || m.contains("redmi") || b.contains("xiaomi")
                || b.contains("redmi") || b.contains("poco");
    }

    private static boolean isOppoFamily() {
        String m = (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER).toLowerCase(Locale.ROOT);
        String b = (Build.BRAND == null ? "" : Build.BRAND).toLowerCase(Locale.ROOT);
        return m.contains("oppo") || m.contains("realme") || m.contains("oneplus")
                || b.contains("oppo") || b.contains("realme") || b.contains("oneplus");
    }

    private static boolean isHuaweiFamily() {
        String m = (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER).toLowerCase(Locale.ROOT);
        String b = (Build.BRAND == null ? "" : Build.BRAND).toLowerCase(Locale.ROOT);
        return m.contains("huawei") || b.contains("huawei");
    }

    private static boolean isHonorFamily() {
        String m = (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER).toLowerCase(Locale.ROOT);
        String b = (Build.BRAND == null ? "" : Build.BRAND).toLowerCase(Locale.ROOT);
        return m.contains("honor") || b.contains("honor") || m.contains("hihonor") || b.contains("hihonor");
    }

    private static boolean isSamsungFamily() {
        String m = (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER).toLowerCase(Locale.ROOT);
        String b = (Build.BRAND == null ? "" : Build.BRAND).toLowerCase(Locale.ROOT);
        return m.contains("samsung") || b.contains("samsung");
    }

    private static boolean isMeizuFamily() {
        String m = (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER).toLowerCase(Locale.ROOT);
        String b = (Build.BRAND == null ? "" : Build.BRAND).toLowerCase(Locale.ROOT);
        return m.contains("meizu") || b.contains("meizu");
    }
}