package com.tsproxy.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;
import org.json.JSONArray;

public class ProxyService extends Service {
    private Process daemon;
    private Thread worker;
    private volatile boolean stopRequested = false;
    private PowerManager.WakeLock wakeLock;
    private String lastAuthKey = "";
    private String lastHostname = "ts-proxy";
    private volatile boolean polling = false;
    private ConnectivityManager.NetworkCallback netCallback;
    private static final Pattern URL_RE = Pattern.compile("https://login\\.tailscale\\.com/[^\\s\"']+");

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        LogBus.init(new java.io.File(getFilesDir(), "tsproxy.log"));
        LogBus.log("[app] service created");
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? "" : intent.getAction();
        if ("STOP".equals(action)) { stopAll(); return START_NOT_STICKY; }
        if ("LOGOUT".equals(action)) {
            if (daemon == null && !LogBus.running) { stopSelf(); return START_NOT_STICKY; }
            new Thread(new Runnable() { public void run() { doLogout(); } }).start();
            return START_STICKY;
        }
        if ("LOGIN".equals(action)) {
            // Interactive web login: ensure daemon running, then tailscale up (no key)
            final String hn = str(intent.getStringExtra("hostname"));
            if (!hn.isEmpty()) lastHostname = hn;
            if (worker != null && worker.isAlive() && LogBus.running) {
                new Thread(new Runnable() { public void run() { interactiveLogin(); } }).start();
                return START_STICKY;
            }
            // fall through to normal start with empty auth key
            Intent i2 = new Intent(this, ProxyService.class);
            i2.putExtra("hostname", lastHostname); i2.putExtra("authkey", "");
            intent = i2; action = "";
        }
        if ("RELOAD".equals(action)) {
            if (LogBus.running) { ForwardManager.startAll(this); LogBus.log("[fwd] reloaded: " + ForwardManager.statusSummary()); }
            else stopSelf();
            return START_STICKY;
        }
        if ("RESTART".equals(action)) {
            // Restart on a background thread: never sleep on the main thread,
            // and wait for the old worker to finish so its cleanup cannot
            // stopSelf() the new instance.
            final Thread old = worker;
            stopRequested = true;
            if (daemon != null) daemon.destroy();
            ForwardManager.stopAll();
            new Thread(new Runnable() { public void run() {
                try { if (old != null) old.join(10000); } catch (Exception ignored) {}
                Intent i = new Intent(ProxyService.this, ProxyService.class);
                i.putExtra("hostname", lastHostname); i.putExtra("authkey", "");
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
            } }).start();
            return START_STICKY;
        }
        final String authKey = intent == null ? lastAuthKey : str(intent.getStringExtra("authkey"));
        final String hostname = intent == null ? getSharedPreferences("tsproxy", MODE_PRIVATE).getString("hostname", lastHostname) : str(intent.getStringExtra("hostname"));
        lastAuthKey = authKey; lastHostname = hostname.isEmpty() ? "ts-proxy" : hostname;
        getSharedPreferences("tsproxy", MODE_PRIVATE).edit()
            .putBoolean("autostart", true).putString("hostname", lastHostname).apply();
        HealthReceiver.schedule(this);
        acquireWakeLock();
        holdNetwork();
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(1, notif("Starting..."), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(1, notif("Starting..."));
        if (worker != null && worker.isAlive()) { LogBus.log("[app] already running"); return START_STICKY; }
        stopRequested = false;
        worker = new Thread(new Runnable() {
            public void run() { runDaemon(authKey, hostname.isEmpty() ? "ts-proxy" : hostname); }
        }, "tsproxy");
        worker.start();
        return START_STICKY;
    }

    private static String str(String s) { return s == null ? "" : s.trim(); }

    // Hold an explicit NetworkRequest while the proxy runs. Without it,
    // Android is free to release/re-establish the cellular data connection
    // (PDN) when the screen is off or traffic is idle; every re-establish
    // can hand out a new IPv4/IPv6 address, which tailscaled's netmon
    // sees as a "link change" and reacts to by rebinding magicsock and
    // closing its control/DERP system connections. Holding the request
    // keeps the default network up and stable. It does not bind the
    // process to one network, so Wi-Fi<->cellular handover still works;
    // callbacks are logged so link changes can be correlated in the log.
    private void holdNetwork() {
        if (netCallback != null) return;
        try {
            final ConnectivityManager cm =
                (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (cm == null) return;
            NetworkRequest req = new NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build();
            netCallback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network n) {
                    LogBus.log("[net] network available " + n);
                }
                @Override public void onLost(Network n) {
                    LogBus.log("[net] network lost " + n
                        + " (tailscaled will log a link change)");
                }
                @Override public void onLinkPropertiesChanged(Network n,
                        android.net.LinkProperties lp) {
                    LogBus.log("[net] link properties changed " + n + " "
                        + lp.getInterfaceName() + " " + lp.getLinkAddresses());
                }
            };
            cm.requestNetwork(req, netCallback);
            LogBus.log("[net] holding network request (keeps data connection up)");
        } catch (Exception e) {
            LogBus.log("[net] holdNetwork failed: " + e.getMessage());
            netCallback = null;
        }
    }

    private void releaseNetwork() {
        if (netCallback == null) return;
        try {
            ConnectivityManager cm =
                (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (cm != null) cm.unregisterNetworkCallback(netCallback);
        } catch (Exception ignored) {}
        netCallback = null;
    }

    private Notification notif(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel("tsproxy", "TS Proxy", NotificationManager.IMPORTANCE_LOW));
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, "tsproxy") : new Notification.Builder(this);
        return b.setContentTitle("TS Proxy 127.0.0.1:1055")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_proxy)
            .addAction(0, "Stop", svcAction("STOP", 2))
            .addAction(0, "Restart", svcAction("RESTART", 3))
            .setContentIntent(pi).setOngoing(true).build();
    }

    private PendingIntent svcAction(String action, int code) {
        Intent i = new Intent(this, ProxyService.class); i.setAction(action);
        return PendingIntent.getService(this, code, i, PendingIntent.FLAG_IMMUTABLE);
    }

    private void acquireWakeLock() {
        SharedPreferences p = getSharedPreferences("tsproxy", MODE_PRIVATE);
        if (!p.getBoolean("wakelock", false)) return;
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tsproxy:daemon");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) wakeLock.acquire();
            LogBus.log("[app] partial wake lock held");
        } catch (Exception e) { LogBus.log("[app] wakelock failed: " + e.getMessage()); }
    }

    private void releaseWakeLock() {
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) {}
    }

    private void setStatus(String s) {
        LogBus.status = s;
        LogBus.log("[app] " + s);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify(1, notif(s));
    }

    private void runDaemon(String authKey, String hostname) {
        try {
            File files = getFilesDir();
            File state = new File(files, "state"); state.mkdirs();
            File sock = new File(files, "tailscaled.sock");
            String libDir = getApplicationInfo().nativeLibraryDir;
            String daemonBin = libDir + "/libtailscaled.so";
            String cliBin = libDir + "/libtailscale-cli.so";
            LogBus.log("[app] nativeLibDir=" + libDir);
            LogBus.log("[app] daemon exists=" + new File(daemonBin).exists() + " cli exists=" + new File(cliBin).exists());

            List<String> cmd = new ArrayList<String>();
            cmd.add(daemonBin);
            cmd.add("--tun=userspace-networking");
            cmd.add("--socks5-server=127.0.0.1:1055");
            cmd.add("--outbound-http-proxy-listen=127.0.0.1:1055");
            cmd.add("--statedir=" + state.getAbsolutePath());
            cmd.add("--socket=" + sock.getAbsolutePath());
            cmd.add("--port=0");
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.environment().put("HOME", files.getAbsolutePath());
            pb.environment().put("TMPDIR", getCacheDir().getAbsolutePath());
            // Android/cellular has no UPnP gateway and no useful port
            // list; the portmapper's periodic gateway probes only add
            // dial churn that can coincide with netmon link changes.
            pb.environment().put("TS_DISABLE_PORTMAPPER", "1");
            pb.environment().put("TS_DISABLE_UPNP", "1");
            pb.environment().put("TS_DEBUG_DISABLE_PORTLIST", "1");
            daemon = pb.start();
            LogBus.running = true;
            setStatus("tailscaled started, waiting for socket...");
            pump(daemon, "d");

            // wait for socket file
            for (int i = 0; i < 50 && !sock.exists() && !stopRequested; i++) Thread.sleep(200);
            LogBus.log("[app] socket exists=" + sock.exists());

            startStatusPoller(cliBin, sock, files);
            int rc = runUp(cliBin, sock, files, authKey, hostname);
            if (rc == 0) {
                ForwardManager.startAll(this);
                refreshAccount(cliBin, sock, files);
                setStatus("Proxy UP 127.0.0.1:1055 | " + ForwardManager.statusSummary());
            } else {
                setStatus("Login needed or tailscale up failed rc=" + rc + " - tap Login");
            }
            int drc = daemon.waitFor();
            LogBus.log("[app] tailscaled exited rc=" + drc);
            ForwardManager.stopAll();
            if (!stopRequested) {
                setStatus("Daemon died, watchdog restarting in 5s...");
                Thread.sleep(5000);
                if (!stopRequested) { runDaemon(authKey, hostname); return; }
            }
        } catch (Exception e) {
            LogBus.log("[app] ERROR " + e);
        } finally {
            LogBus.running = false;
            if (!stopRequested) setStatus("Stopped (daemon exited)");
            stopForeground(true);
            stopSelf();
        }
    }


    private int runUp(String cliBin, File sock, File files, String authKey, String hostname) throws Exception {
        List<String> up = new ArrayList<String>();
        up.add(cliBin);
        up.add("--socket=" + sock.getAbsolutePath());
        up.add("up");
        up.add("--hostname=" + hostname);
        up.add("--accept-dns=false");
        if (!authKey.isEmpty()) up.add("--authkey=" + authKey);
        setStatus(authKey.isEmpty() ? "Web login: opening browser when URL is ready..."
                                     : "Running tailscale up with auth key...");
        int rc = runCli(up, files);
        LogBus.log("[app] tailscale up exit=" + rc);
        return rc;
    }

    private String cliPaths(String which) {
        return getApplicationInfo().nativeLibraryDir + which;
    }

    private void interactiveLogin() {
        try {
            File files = getFilesDir();
            File sock = new File(files, "tailscaled.sock");
            String cliBin = cliPaths("/libtailscale-cli.so");
            startStatusPoller(cliBin, sock, files);
            int rc = runUp(cliBin, sock, files, "", lastHostname);
            if (rc == 0) {
                ForwardManager.startAll(this);
                refreshAccount(cliBin, sock, files);
                setStatus("Proxy UP 127.0.0.1:1055 | " + ForwardManager.statusSummary());
            } else {
                // URL may have expired; status poller surfaces fresh AuthURL if any
                refreshAccount(cliBin, sock, files);
                setStatus("Login not completed (rc=" + rc + ") - tap Login to get a fresh URL");
            }
        } catch (Exception e) { LogBus.log("[app] login ERROR " + e); }
    }

    private void doLogout() {
        try {
            File files = getFilesDir();
            File sock = new File(files, "tailscaled.sock");
            String cliBin = cliPaths("/libtailscale-cli.so");
            List<String> cmd = new ArrayList<String>();
            cmd.add(cliBin); cmd.add("--socket=" + sock.getAbsolutePath()); cmd.add("logout");
            int rc = runCli(cmd, files);
            LogBus.enrolled = false;
            LogBus.accountInfo = "Not logged in";
            LogBus.loginUrl = "";
            ForwardManager.stopAll();
            setStatus("Logged out (rc=" + rc + ") - tap Login to sign in again");
        } catch (Exception e) { LogBus.log("[app] logout ERROR " + e); }
    }

    private void startStatusPoller(final String cliBin, final File sock, final File files) {
        if (polling) return;
        polling = true;
        new Thread(new Runnable() { public void run() {
            while (!stopRequested) {
                try {
                    refreshAccount(cliBin, sock, files);
                    // keep refreshing the device list while running
                    Thread.sleep(LogBus.enrolled ? 60000 : 3000);
                } catch (Exception e) { break; }
            }
            polling = false;
        } }, "tsproxy-poll").start();
    }

    // Parse `tailscale status --json`: BackendState, AuthURL, Self, User
    private void refreshAccount(String cliBin, File sock, File files) {
        try {
            List<String> cmd = new ArrayList<String>();
            cmd.add(cliBin); cmd.add("--socket=" + sock.getAbsolutePath());
            cmd.add("status"); cmd.add("--json");
            String out = runCliCapture(cmd, files);
            int i = out.indexOf('{');
            if (i < 0) return;
            JSONObject j = new JSONObject(out.substring(i));
            String state = j.optString("BackendState", "");
            String authUrl = j.optString("AuthURL", "");
            if (!authUrl.isEmpty() && !authUrl.equals(LogBus.loginUrl)) {
                LogBus.loginUrl = authUrl;
                LogBus.loginUrlAt = System.currentTimeMillis();
                LogBus.log("[app] login URL ready (open in browser to sign in)");
            }
            JSONObject self = j.optJSONObject("Self");
            if ("Running".equals(state) && self != null) {
                String host = self.optString("HostName", "");
                String dns = self.optString("DNSName", "");
                String ip = "";
                JSONArray ips = self.optJSONArray("TailscaleIPs");
                if (ips != null && ips.length() > 0) ip = ips.optString(0);
                String login = "";
                JSONObject users = j.optJSONObject("User");
                long uid = self.optLong("UserID", -1);
                if (users != null && uid >= 0) {
                    JSONObject u = users.optJSONObject(String.valueOf(uid));
                    if (u != null) login = u.optString("LoginName", u.optString("DisplayName", ""));
                }
                LogBus.enrolled = true;
                LogBus.loginUrl = "";
                String info = (login.isEmpty() ? "Logged in" : login)
                    + " | node " + host
                    + (dns.isEmpty() ? "" : " (" + dns.replaceAll("\\.$", "") + ")")
                    + (ip.isEmpty() ? "" : " | " + ip);
                if (!info.equals(LogBus.accountInfo)) {
                    LogBus.accountInfo = info;
                    LogBus.log("[app] account: " + info);
                }
                // Device list for the picker
                java.util.List<LogBus.Device> devs =
                    new java.util.ArrayList<LogBus.Device>();
                JSONObject peers = j.optJSONObject("Peer");
                if (peers != null) {
                    java.util.Iterator<String> keys = peers.keys();
                    while (keys.hasNext()) {
                        JSONObject peer = peers.optJSONObject(keys.next());
                        if (peer == null) continue;
                        LogBus.Device d = new LogBus.Device();
                        d.host = peer.optString("HostName", "");
                        d.dns = peer.optString("DNSName", "").replaceAll("\\.$", "");
                        d.os = peer.optString("OS", "");
                        d.online = peer.optBoolean("Online", false);
                        JSONArray pips = peer.optJSONArray("TailscaleIPs");
                        if (pips != null && pips.length() > 0) d.ip = pips.optString(0);
                        if (!d.host.isEmpty() || !d.dns.isEmpty()) devs.add(d);
                    }
                }
                java.util.Collections.sort(devs, new java.util.Comparator<LogBus.Device>() {
                    public int compare(LogBus.Device a, LogBus.Device b) {
                        if (a.online != b.online) return a.online ? -1 : 1;
                        return a.host.compareToIgnoreCase(b.host);
                    }
                });
                LogBus.devices = devs;
            } else if ("NeedsLogin".equals(state) || "NeedsMachineAuth".equals(state)) {
                LogBus.enrolled = false;
                LogBus.accountInfo = "NeedsMachineAuth".equals(state)
                    ? "Waiting for machine approval in admin console"
                    : "Not logged in - tap Login";
            }
        } catch (Exception e) {
            LogBus.log("[app] status parse: " + e.getMessage());
        }
    }

    private String runCliCapture(List<String> cmd, File files) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        pb.environment().put("HOME", files.getAbsolutePath());
        pb.environment().put("TMPDIR", getCacheDir().getAbsolutePath());
        Process p = pb.start();
        StringBuilder sb = new StringBuilder();
        BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
        String line;
        final Process proc = p;
        Thread killer = new Thread(new Runnable() { public void run() {
            try { Thread.sleep(20000); proc.destroy(); } catch (Exception ignored) {}
        } });
        killer.setDaemon(true); killer.start();
        while ((line = r.readLine()) != null) sb.append(line).append('\n');
        p.waitFor();
        return sb.toString();
    }

    private int runCli(List<String> cmd, File files) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        pb.environment().put("HOME", files.getAbsolutePath());
        pb.environment().put("TMPDIR", getCacheDir().getAbsolutePath());
        final Process p = pb.start();
        Thread t = new Thread(new Runnable() { public void run() { pumpSync(p, "cli"); } });
        t.start();
        int rc = p.waitFor();
        t.join(2000);
        return rc;
    }

    private void pump(final Process p, final String tag) {
        new Thread(new Runnable() { public void run() { pumpSync(p, tag); } }).start();
    }

    private void pumpSync(Process p, String tag) {
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                LogBus.log("[" + tag + "] " + line);
                Matcher m = URL_RE.matcher(line);
                if (m.find() && !m.group().equals(LogBus.loginUrl)) {
                    LogBus.loginUrl = m.group();
                    LogBus.loginUrlAt = System.currentTimeMillis();
                    LogBus.log("[app] login URL ready (open in browser to sign in with Google/account)");
                }
            }
        } catch (Exception e) { LogBus.log("[" + tag + "] log pump ended: " + e.getMessage()); }
    }

    private void stopAll() {
        stopRequested = true;
        getSharedPreferences("tsproxy", MODE_PRIVATE).edit().putBoolean("autostart", false).apply();
        ForwardManager.stopAll();
        releaseWakeLock();
        releaseNetwork();
        LogBus.log("[app] stopping...");
        if (daemon != null) daemon.destroy();
        LogBus.running = false;
        LogBus.devices = new ArrayList<LogBus.Device>();
        LogBus.status = "Stopped";
        stopForeground(true);
        stopSelf();
    }

    @Override public void onDestroy() {
        stopRequested = true;
        ForwardManager.stopAll();
        releaseWakeLock();
        releaseNetwork();
        if (daemon != null) daemon.destroy();
        LogBus.running = false;
        super.onDestroy();
    }
}
