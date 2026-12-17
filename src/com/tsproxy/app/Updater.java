package com.tsproxy.app;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/** Checks GitHub Releases for a newer TS Proxy and installs it on user tap.
 *  Note: self-update is for the GitHub/sideload build. The Play Store build
 *  should rely on Play updates instead (Play policy). */
public class Updater {
    public interface Callback { void onResult(String message, String tag, String apkUrl); }
    private static final String API =
        "https://api.github.com/repos/kilvz/ts-proxy/releases/latest";

    public static String currentVersion(Context c) {
        try {
            PackageInfo p = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return p.versionName == null ? "0" : p.versionName;
        } catch (Exception e) { return "0"; }
    }

    private static int[] parse(String v) {
        v = v.replaceAll("^[^0-9]*", "");
        String[] parts = v.split("[^0-9]+");
        int[] out = new int[Math.max(1, parts.length)];
        for (int i = 0; i < parts.length; i++)
            try { out[i] = Integer.parseInt(parts[i]); } catch (Exception e) { out[i] = 0; }
        return out;
    }

    public static boolean isNewer(String latest, String current) {
        int[] a = parse(latest), b = parse(current);
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? a[i] : 0, y = i < b.length ? b[i] : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    public static void check(final Activity act, final Callback cb) {
        new Thread(new Runnable() { public void run() {
            String msg; String tag = ""; String apk = "";
            try {
                HttpURLConnection con = (HttpURLConnection) new URL(API).openConnection();
                con.setRequestProperty("Accept", "application/vnd.github+json");
                con.setRequestProperty("User-Agent", "TSProxy-Android");
                con.setConnectTimeout(15000); con.setReadTimeout(15000);
                BufferedReader r = new BufferedReader(new InputStreamReader(con.getInputStream()));
                StringBuilder sb = new StringBuilder(); String line;
                while ((line = r.readLine()) != null) sb.append(line);
                JSONObject o = new JSONObject(sb.toString());
                tag = o.optString("tag_name", "");
                JSONArray assets = o.optJSONArray("assets");
                if (assets != null) for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    String name = a.optString("name", "");
                    if (name.toLowerCase().endsWith(".apk"))
                        apk = a.optString("browser_download_url", "");
                }
                String cur = currentVersion(act);
                if (tag.isEmpty()) msg = "No release found.";
                else if (isNewer(tag, cur))
                    msg = "Update available: " + tag + " (installed " + cur + ")";
                else msg = "Up to date (" + cur + ", latest " + tag + ")";
            } catch (Exception e) {
                msg = "Update check failed: " + e.getMessage();
            }
            final String fmsg = msg, ftag = tag, fapk = apk;
            act.runOnUiThread(new Runnable() { public void run() { cb.onResult(fmsg, ftag, fapk); } });
        } }).start();
    }

    public static void downloadAndInstall(final Activity act, String url, String tag) {
        if (Build.VERSION.SDK_INT >= 26 &&
                !act.getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(act, "Allow TS Proxy to install updates, then tap again",
                    Toast.LENGTH_LONG).show();
            try {
                act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + act.getPackageName())));
            } catch (Exception e) { }
            return;
        }
        final DownloadManager dm = (DownloadManager) act.getSystemService(Context.DOWNLOAD_SERVICE);
        DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
        req.setTitle("TS Proxy " + tag);
        req.setDestinationInExternalFilesDir(act, Environment.DIRECTORY_DOWNLOADS,
                "TSProxy-" + tag + ".apk");
        req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
        final long id = dm.enqueue(req);
        Toast.makeText(act, "Downloading update...", Toast.LENGTH_SHORT).show();
        BroadcastReceiver receiver = new BroadcastReceiver() {
            public void onReceive(Context c, Intent i) {
                if (i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) != id) return;
                try { c.unregisterReceiver(this); } catch (Exception e) { }
                Uri uri = dm.getUriForDownloadedFile(id);
                if (uri == null) {
                    Toast.makeText(c, "Download failed", Toast.LENGTH_LONG).show(); return;
                }
                Intent install = new Intent(Intent.ACTION_VIEW);
                install.setDataAndType(uri, "application/vnd.android.package-archive");
                install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(install);
            }
        };
        if (Build.VERSION.SDK_INT >= 33)
            act.registerReceiver(receiver,
                new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                Context.RECEIVER_EXPORTED);
        else
            act.registerReceiver(receiver,
                new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE));
    }
}
