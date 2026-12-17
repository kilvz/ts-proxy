package com.tsproxy.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;

public class HealthReceiver extends BroadcastReceiver {
    public static void schedule(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        Intent i = new Intent(ctx, HealthReceiver.class);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 7, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        long at = SystemClock.elapsedRealtime() + 15 * 60 * 1000L;
        try { am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi); }
        catch (Exception ignored) {}
    }

    @Override public void onReceive(Context ctx, Intent intent) {
        LogBus.init(new java.io.File(ctx.getFilesDir(), "tsproxy.log"));
        SharedPreferences p = ctx.getSharedPreferences("tsproxy", Context.MODE_PRIVATE);
        if (!p.getBoolean("autostart", false)) return;
        schedule(ctx);
        if (LogBus.running) return;
        Intent i = new Intent(ctx, ProxyService.class);
        i.putExtra("hostname", p.getString("hostname", "ts-proxy"));
        i.putExtra("authkey", "");
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
            LogBus.log("[health] restarted service (was not running)");
        } catch (Exception e) {
            LogBus.log("[health] restart blocked by Android FGS rules: " + e.getMessage());
        }
    }
}
