package com.epicfree.app;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;

/** 进程存活期间动态监听系统时间 / 时区变更（有些系统如 MuMu 会拦截清单静态接收器的这类隐式广播）。 */
public class EpicApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        BroadcastReceiver timeR = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                TimeChangeReceiver.handle(context, intent);
            }
        };
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(timeR, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(timeR, f);
    }
}