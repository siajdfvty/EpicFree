package com.epicfree.app;

import android.annotation.TargetApi;
import android.app.Activity;
import android.os.Build;

/** 返回键兼容：Android 13+ 使用 OnBackInvokedDispatcher，低版本回退到 Activity.onBackPressed。 */
final class BackCompat {
    interface Callback { void onBack(); }

    private BackCompat() {}

    static void register(Activity a, Callback cb) {
        if (Build.VERSION.SDK_INT >= 33) {
            Api33.register(a, cb);
        }
    }

    @TargetApi(33)
    private static final class Api33 {
        static void register(Activity a, Callback cb) {
            a.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb::onBack);
        }
    }
}