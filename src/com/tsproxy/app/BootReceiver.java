package com.tsproxy.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        LogBus.init(new java.io.File(ctx.getFilesDir(), "tsproxy.log"));
        SharedPreferences p = ctx.getSharedPreferences("tsproxy", Context.MODE_PRIVATE);
        if (!p.getBoolean("autostart", false)) return;
        Intent i = new Intent(ctx, ProxyService.class);
        i.putExtra("hostname", p.getString("hostname", "ts-proxy"));
        i.putExtra("authkey", "");
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception e) {
            LogBus.log("[boot] autostart blocked: " + e.getMessage());
        }
    }
}
