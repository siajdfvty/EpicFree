package com.epicfree.app;

import android.content.Context;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** 公共小工具：evaluateJavascript 返回值解码、assets 读取、dp 换算。 */
final class Util {
    private Util() {}

    /** evaluateJavascript 返回的是「JSON 字符串字面量」（带转义引号），解回普通字符串。 */
    static String decodeJsString(String value) {
        if (value == null || value.equals("null") || value.length() == 0) return null;
        try { return new JSONArray("[" + value + "]").getString(0); }
        catch (Exception e) { return null; }
    }

    static String readAsset(Context c, String name) {
        try {
            InputStream in = c.getApplicationContext().getAssets().open(name);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 兜底路径的异常不再静默吞掉：至少写一条 Logcat 警告，便于排查。 */
    static void warn(String tag, Throwable t) {
        if (t == null) return;
        try {
            android.util.Log.w("EpicFree-" + tag, t.getClass().getSimpleName() + ": " + t.getMessage(), t);
        } catch (Throwable ignored) {}
    }
}