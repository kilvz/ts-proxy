package com.tsproxy.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

public class MainActivity extends Activity implements LogBus.Listener {
    private TextView statusView, logView, forwardsView, accountView;
    private LinearLayout devicesBox, devicesBox2, forwardsBox;
    private LinearLayout[] tabPages;
    private Button[] tabBtns;
    private int currentTab = 0;
    private TextView selectedView, resultView;
    private String selectedHost = "";
    private String selectedIp = "";
    private TextView hermesDeviceView;
    private String lastDeviceSig = "";
    private Button openLoginBtn, loginBtn, logoutBtn;
    private TextView loginHelp;
    private String lastOpenedUrl = "";
    private ScrollView scroll;
    private TextView logScroll; // fixed-height scrolling log text (no nested ScrollView)
    private EditText hostField, keyField;
    private CheckBox wakeBox;
    private TextView batteryView, batteryHint;
    private Button batteryBtn;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable batteryPoll = new Runnable() {
        public void run() {
            refreshBatteryStatus();
            if (currentTab == 1) refreshForwards();
            uiHandler.postDelayed(this, 2000);
        }
    };
    private boolean dark;
    private int bg, card, text, muted, accent;

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color); g.setCornerRadius(dp(radius)); return g;
    }

    private TextView label(String s, int size, boolean bold, int color) {
        TextView t = new TextView(this); t.setText(s); t.setTextSize(size);
        t.setTextColor(color); if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(4), 0, dp(4)); return t;
    }

    private EditText input(String hint, String value, boolean password, boolean number) {
        EditText e = new EditText(this); e.setHint(hint); e.setText(value);
        e.setTextColor(text); e.setHintTextColor(muted); e.setTextSize(14);
        e.setBackground(rounded(dark ? 0xFF263238 : 0xFFECEFF1, 12));
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        int type = InputType.TYPE_CLASS_TEXT;
        if (password) type |= InputType.TYPE_TEXT_VARIATION_PASSWORD;
        if (number) type = InputType.TYPE_CLASS_NUMBER;
        e.setInputType(type);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(4), 0, dp(4)); e.setLayoutParams(lp);
        return e;
    }

    private Button btn(String s, boolean primary) {
        Button b = new Button(this); b.setText(s); b.setAllCaps(false);
        b.setTextColor(primary ? Color.WHITE : text);
        b.setBackground(rounded(primary ? accent : (dark ? 0xFF37474F : 0xFFCFD8DC), 14));
        b.setMinHeight(dp(48));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4)); b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout cardBox(LinearLayout parent, String title) {
        LinearLayout c = new LinearLayout(this); c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(rounded(card, 18)); c.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(8), 0, dp(8)); c.setLayoutParams(lp);
        c.addView(label(title, 16, true, text));
        parent.addView(c); return c;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LogBus.init(new java.io.File(getFilesDir(), "tsproxy.log"));
        if (Build.VERSION.SDK_INT >= 33)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        bg = dark ? 0xFF0F172A : 0xFFF1F5F9;
        card = dark ? 0xFF1E293B : Color.WHITE;
        text = dark ? 0xFFF8FAFC : 0xFF0F172A;
        muted = dark ? 0xFF94A3B8 : 0xFF64748B;
        accent = 0xFF0D9488;
        SharedPreferences prefs = getSharedPreferences("tsproxy", MODE_PRIVATE);

        scroll = new ScrollView(this); scroll.setBackgroundColor(bg);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(24));
        scroll.addView(root);

        TextView title = label("TS Proxy", 28, true, text); root.addView(title);
        root.addView(label("Tailscale without VPN - local proxy + port forwards", 14, false, muted));
        statusView = label("Status: " + LogBus.status, 15, true, accent);
        root.addView(statusView);

        // v0.14 tabs: Proxy / Forwards / Hermes / More - one job per tab
        // instead of one long scroll. Pages live in the same ScrollView;
        // only the selected page is visible.
        String[] tabNames = {"Proxy", "Forwards", "Hermes", "More"};
        tabBtns = new Button[tabNames.length];
        tabPages = new LinearLayout[tabNames.length];
        LinearLayout tabBar = new LinearLayout(this);
        for (int i = 0; i < tabNames.length; i++) {
            final int idx = i;
            tabBtns[i] = btn(tabNames[i], false);
            tabBtns[i].setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { showTab(idx); }});
            tabBar.addView(tabBtns[i]);
            tabPages[i] = new LinearLayout(this);
            tabPages[i].setOrientation(LinearLayout.VERTICAL);
        }
        root.addView(tabBar);
        for (LinearLayout page : tabPages) root.addView(page);
        LinearLayout pageProxy = tabPages[0], pageFwd = tabPages[1];
        LinearLayout pageHermes = tabPages[2], pageMore = tabPages[3];

        LinearLayout c1 = cardBox(pageProxy, "Connection");
        accountView = label(LogBus.accountInfo, 14, true, accent);
        c1.addView(accountView);
        LinearLayout loginRow = new LinearLayout(this);
        loginBtn = btn("Login with browser", true);
        openLoginBtn = btn("Open login page", false);
        logoutBtn = btn("Logout", false);
        loginRow.addView(loginBtn); loginRow.addView(openLoginBtn); loginRow.addView(logoutBtn);
        c1.addView(loginRow);
        loginHelp = label("Login opens Tailscale sign-in in your browser - choose Google or your account, approve this device, then return here. Login links expire; if it fails, tap Login again for a fresh link.", 12, false, muted);
        c1.addView(loginHelp);
        hostField = input("Hostname", prefs.getString("hostname", "ts-proxy"), false, false);
        keyField = input("Auth key tskey-auth-... (alternative to web login)", "", true, false);
        c1.addView(hostField); c1.addView(keyField);
        wakeBox = new CheckBox(this); wakeBox.setText("Keep CPU awake (more battery; off is fine for most phones)");
        wakeBox.setTextColor(text); wakeBox.setChecked(prefs.getBoolean("wakelock", false));
        c1.addView(wakeBox);
        LinearLayout row = new LinearLayout(this);
        Button start = btn("Start", true), stop = btn("Stop", false), copy = btn("Copy proxy", false);
        row.addView(start); row.addView(stop); row.addView(copy); c1.addView(row);
        c1.addView(label("Proxy: socks5h://127.0.0.1:1055  |  http://127.0.0.1:1055", 13, false, muted));

        LinearLayout cDev = cardBox(pageFwd, "Your Tailscale devices");
        cDev.addView(label("Tap a device, enter its port (22 = SSH, 21 = FTP, 80/443 = web), and TS Proxy gives you a localhost port to connect to.", 13, false, muted));
        devicesBox = new LinearLayout(this); devicesBox.setOrientation(LinearLayout.VERTICAL);
        cDev.addView(devicesBox);
        selectedView = label("No device selected.", 14, true, accent);
        cDev.addView(selectedView);
        final EditText devHost = input("Or type a host (subnet route / not listed)", "", false, false);
        final EditText devPort = input("Remote port on device e.g. 22", "", false, true);
        final EditText devLabel = input("Label (optional)", "", false, false);
        final EditText devLocal = input("Local port (blank = auto-assign free port)", "", false, true);
        cDev.addView(devHost); cDev.addView(devPort); cDev.addView(devLabel); cDev.addView(devLocal);
        Button createFwd = btn("Create forward - give me a localhost port", true);
        LinearLayout cfRow = new LinearLayout(this); cfRow.addView(createFwd); cDev.addView(cfRow);
        resultView = label("", 18, true, accent);
        resultView.setTextIsSelectable(true);
        cDev.addView(resultView);
        createFwd.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            String targetHost = devHost.getText().toString().trim();
            if (targetHost.isEmpty()) targetHost = selectedHost;
            if (targetHost.isEmpty()) {
                Toast.makeText(MainActivity.this, "Tap a device or type a host first", Toast.LENGTH_LONG).show(); return;
            }
            int rp;
            try { rp = Integer.parseInt(devPort.getText().toString().trim()); }
            catch (Exception e) { rp = -1; }
            if (rp < 1 || rp > 65535) {
                Toast.makeText(MainActivity.this, "Enter remote port 1-65535", Toast.LENGTH_LONG).show(); return;
            }
            int lp;
            String localText = devLocal.getText().toString().trim();
            if (localText.isEmpty()) {
                lp = freeLocalPort();
                if (lp < 0) {
                    Toast.makeText(MainActivity.this, "No free local port found", Toast.LENGTH_LONG).show(); return;
                }
            } else {
                try { lp = Integer.parseInt(localText); } catch (Exception e) { lp = -1; }
                if (lp < 1024 || lp > 65535) {
                    Toast.makeText(MainActivity.this,
                        "Local port must be 1024-65535, or blank for auto", Toast.LENGTH_LONG).show(); return;
                }
                if (!isLocalPortFree(lp)) {
                    Toast.makeText(MainActivity.this,
                        "Local port " + lp + " is already in use - pick another or leave blank",
                        Toast.LENGTH_LONG).show(); return;
                }
            }
            String lab = devLabel.getText().toString().trim();
            addForward(lp, targetHost, rp, lab);
            String addr = "127.0.0.1:" + lp;
            resultView.setText("Connect to:  " + addr + "\n(" + targetHost + ":" + rp + ")");
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("forward", addr));
            Toast.makeText(MainActivity.this, addr + " copied", Toast.LENGTH_LONG).show();
        }});


        final LinearLayout cHermes = cardBox(pageHermes, "Hermes setup helper");
        cHermes.addView(label("What is this for? The Hermes session token is stored in a file "
                + "on your server (~/.hermes/.env). To read it for you, TS Proxy must log in "
                + "to that server once over SSH - that is what the SSH username/password below "
                + "are for: the same login you use in an SSH app to reach the server (not a "
                + "Hermes password). It is used for this one fetch only and is never stored.",
                13, false, muted));
        cHermes.addView(label("How: 1) Tap your Hermes device in the list below. "
                + "2) Enter its SSH username/password. 3) Tap Fetch - the token appears in "
                + "the token field below, ready to copy into the Hermes app.", 13, false, muted));
        cHermes.addView(label("1) Tap the device running Hermes:", 13, true, text));
        devicesBox2 = new LinearLayout(this);
        devicesBox2.setOrientation(LinearLayout.VERTICAL);
        cHermes.addView(devicesBox2);
        hermesDeviceView = label("Selected device: none yet - tap it in the list above.",
                14, true, accent);
        cHermes.addView(hermesDeviceView);
        final EditText hermesUser = input("SSH username of the server (e.g. your Linux login)", "", false, false);
        final EditText hermesPass = input("SSH password of the server (used once, not stored)", "", true, false);
        final EditText hermesPort = input("Hermes gateway port", "9120", false, true);
        cHermes.addView(hermesUser); cHermes.addView(hermesPass); cHermes.addView(hermesPort);
        final CheckBox hermesCreate = new CheckBox(this);
        hermesCreate.setText("Create token on server if missing");
        hermesCreate.setTextColor(text);
        cHermes.addView(hermesCreate);
        final TextView hermesStatus = label("", 14, true, accent);
        cHermes.addView(hermesStatus);
        LinearLayout hermesRow = new LinearLayout(this);
        final Button hermesFetch = btn("Fetch Hermes token", true);
        hermesRow.addView(hermesFetch);
        cHermes.addView(hermesRow);
        cHermes.addView(label("Hermes session token (appears here after Fetch):", 13, true, text));
        final EditText hermesTokenField = input("Token will appear here", "", false, false);
        hermesTokenField.setKeyListener(null);
        hermesTokenField.setTextIsSelectable(true);
        hermesTokenField.setSelectAllOnFocus(true);
        cHermes.addView(hermesTokenField);
        final String[] hermesToken = {""};
        final String[] hermesFields = {""};
        LinearLayout hermesRow2 = new LinearLayout(this);
        final Button hermesCopyToken = btn("Copy token", true);
        final Button hermesCopyFields = btn("Copy fields", false);
        hermesCopyToken.setEnabled(false);
        hermesCopyFields.setEnabled(false);
        hermesRow2.addView(hermesCopyToken); hermesRow2.addView(hermesCopyFields);
        cHermes.addView(hermesRow2);
        final TextView hermesResult = label("", 14, false, text);
        hermesResult.setTextIsSelectable(true);
        cHermes.addView(hermesResult);
        hermesCopyToken.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (hermesToken[0].isEmpty()) {
                hermesStatus.setTextColor(0xFFDC2626);
                hermesStatus.setText("No token yet - tap Fetch Hermes token first.");
                return;
            }
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("hermes-token", hermesToken[0]));
            Toast.makeText(MainActivity.this, "Hermes token copied - paste it into the Hermes app", Toast.LENGTH_LONG).show();
        }});
        hermesCopyFields.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("hermes-fields", hermesFields[0]));
            Toast.makeText(MainActivity.this, "Hermes connection fields copied", Toast.LENGTH_LONG).show();
        }});
        hermesFetch.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            final String host = selectedHost;
            final String sshHost = selectedIp.isEmpty() ? selectedHost : selectedIp;
            if (host.isEmpty()) {
                hermesStatus.setTextColor(0xFFDC2626);
                hermesStatus.setText("No device selected: tap your Hermes device in the "
                        + "list on this Hermes tab, then tap Fetch again.");
                scrollToHermes(cHermes);
                Toast.makeText(MainActivity.this, "Tap your Hermes device in the list first", Toast.LENGTH_LONG).show();
                return;
            }
            final String user = hermesUser.getText().toString().trim();
            if (user.isEmpty()) {
                hermesStatus.setTextColor(0xFFDC2626);
                hermesStatus.setText("Enter the SSH username of " + host
                        + " (your Linux login on that server).");
                hermesUser.requestFocus();
                return;
            }
            int gp;
            try { gp = Integer.parseInt(hermesPort.getText().toString().trim()); }
            catch (Exception e) { gp = -1; }
            if (gp < 1 || gp > 65535) {
                hermesStatus.setTextColor(0xFFDC2626);
                hermesStatus.setText("Enter the Hermes gateway port (e.g. 9120).");
                hermesPort.requestFocus();
                return;
            }
            final int gatewayPort = gp;
            final char[] password = hermesPass.getText().toString().toCharArray();
            if (password.length == 0) {
                hermesStatus.setTextColor(0xFFDC2626);
                hermesStatus.setText("Enter the SSH password of " + host
                        + " (used once to read the token, never stored).");
                hermesPass.requestFocus();
                return;
            }
            hermesPass.setText("");
            // Reuse an existing SSH forward to this host, else create one
            // (prefer 20000 so the Hermes app settings stay stable).
            int localSsh = -1;
            for (ForwardManager.Forward f : ForwardManager.load(MainActivity.this))
                if ((f.host.equals(host) || f.host.equals(sshHost)) && f.remotePort == 22) {
                    localSsh = f.localPort;
                    if (!f.enabled) { // re-enable a stopped Hermes SSH forward
                        ForwardManager.setEnabled(MainActivity.this, f.localPort, true);
                        if (LogBus.running) ForwardManager.startOne(MainActivity.this, f.localPort);
                        refreshForwards();
                    }
                }
            if (localSsh < 0) {
                localSsh = isLocalPortFree(20000) ? 20000 : freeLocalPort();
                if (localSsh < 0) {
                    hermesStatus.setTextColor(0xFFDC2626);
                    hermesStatus.setText("No free local port for the SSH forward.");
                    java.util.Arrays.fill(password, '\0');
                    return;
                }
                addForward(localSsh, host, 22, "Hermes SSH");
            }
            final int sshLocal = localSsh;
            hermesFetch.setEnabled(false);
            hermesFetch.setText("Fetching...");
            hermesToken[0] = ""; hermesFields[0] = "";
            hermesTokenField.setText("");
            hermesCopyToken.setEnabled(false);
            hermesCopyFields.setEnabled(false);
            hermesResult.setText("");
            hermesStatus.setTextColor(accent);
            hermesStatus.setText("Starting fetch from " + host + "...");
            scrollToHermes(cHermes);
            final String knownFp = getSharedPreferences("tsproxy", MODE_PRIVATE)
                    .getString("hermesHostKey_" + host, "");
            HermesHelper.fetch(sshHost, user, password, gatewayPort, hermesCreate.isChecked(),
                    knownFp,
                    new HermesHelper.HostKeyConfirm() {
                        public boolean confirm(final String fingerprint, String prompt) {
                            final boolean[] decision = {false};
                            final java.util.concurrent.CountDownLatch latch =
                                    new java.util.concurrent.CountDownLatch(1);
                            runOnUiThread(new Runnable() { public void run() {
                                String msg = (knownFp.isEmpty()
                                        ? "First connection to " + host + ".\n\n"
                                        : "WARNING: the host key for " + host + " has CHANGED. "
                                                + "Only continue if you reinstalled the server.\n\n")
                                        + "SSH host key fingerprint:\n" + fingerprint
                                        + "\n\nTrust this server and fetch the Hermes token?";
                                new AlertDialog.Builder(MainActivity.this)
                                        .setTitle("Verify SSH host key")
                                        .setMessage(msg)
                                        .setPositiveButton("Trust", new DialogInterface.OnClickListener() {
                                            public void onClick(DialogInterface d, int w) {
                                                decision[0] = true; latch.countDown();
                                            }})
                                        .setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
                                            public void onClick(DialogInterface d, int w) {
                                                latch.countDown();
                                            }})
                                        .setOnCancelListener(new DialogInterface.OnCancelListener() {
                                            public void onCancel(DialogInterface d) { latch.countDown(); }
                                        })
                                        .show();
                            }});
                            try { latch.await(120, java.util.concurrent.TimeUnit.SECONDS); }
                            catch (Exception e) { }
                            return decision[0];
                        }
                    },
                    new HermesHelper.Callback() {
                        public void onStatus(final String step) {
                            LogBus.log("[hermes] " + step);
                            runOnUiThread(new Runnable() { public void run() {
                                hermesStatus.setTextColor(accent);
                                hermesStatus.setText(step);
                            }});
                        }
                        public void onResult(final String token, final boolean serveOk,
                                             final String fingerprint) {
                            java.util.Arrays.fill(password, '\0');
                            LogBus.log("[hermes] token fetched from " + host
                                    + " (serve listening=" + serveOk + ")");
                            runOnUiThread(new Runnable() { public void run() {
                                if (!fingerprint.isEmpty())
                                    getSharedPreferences("tsproxy", MODE_PRIVATE).edit()
                                            .putString("hermesHostKey_" + host, fingerprint).apply();
                                hermesToken[0] = token;
                                hermesTokenField.setText(token);
                                hermesFields[0] = "Hermes app fields:\n"
                                        + "SSH host: 127.0.0.1\nSSH port: " + sshLocal + "\n"
                                        + "SSH user: " + user + "\n"
                                        + "Gateway host: 127.0.0.1\nGateway port: " + gatewayPort + "\n"
                                        + "Sign-in method: Token";
                                hermesStatus.setTextColor(accent);
                                hermesStatus.setText("Done - token fetched. It is in the token "
                                        + "field above and already copied to your clipboard.");
                                hermesResult.setText(hermesFields[0]
                                        + (serveOk
                                                ? "\n\nHermes serve is listening on port " + gatewayPort
                                                        + " - paste the token into the Hermes app and Connect."
                                                : "\n\nWARNING: nothing is listening on port " + gatewayPort
                                                        + " on " + host + ". Start it there with:\n"
                                                        + "hermes serve --host 127.0.0.1 --port " + gatewayPort));
                                hermesCopyToken.setEnabled(true);
                                hermesCopyFields.setEnabled(true);
                                hermesFetch.setEnabled(true);
                                hermesFetch.setText("Fetch Hermes token");
                                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                                cm.setPrimaryClip(ClipData.newPlainText("hermes-token", token));
                                Toast.makeText(MainActivity.this,
                                        "Hermes token fetched and copied", Toast.LENGTH_LONG).show();
                                scrollToHermes(cHermes);
                            }});
                        }
                        public void onError(final String message) {
                            java.util.Arrays.fill(password, '\0');
                            LogBus.log("[hermes] fetch failed: " + message);
                            runOnUiThread(new Runnable() { public void run() {
                                hermesStatus.setTextColor(0xFFDC2626);
                                hermesStatus.setText("Fetch failed - see below.");
                                hermesResult.setText(message);
                                hermesFetch.setEnabled(true);
                                hermesFetch.setText("Fetch Hermes token");
                                Toast.makeText(MainActivity.this,
                                        "Hermes fetch failed - reason shown in the helper card",
                                        Toast.LENGTH_LONG).show();
                                scrollToHermes(cHermes);
                            }});
                        }
                    });
        }});

        LinearLayout c2 = cardBox(pageFwd, "Port forwards (for SSH / FTP / any app)");
        c2.addView(label("Other apps connect to 127.0.0.1:localPort on this phone; TS Proxy forwards through your tailnet. Example: SSH app -> 127.0.0.1:2222 reaches my-server:22.", 13, false, muted));
        forwardsView = label("", 14, false, text); c2.addView(forwardsView);
        forwardsBox = new LinearLayout(this); forwardsBox.setOrientation(LinearLayout.VERTICAL);
        c2.addView(forwardsBox);
        c2.addView(label("FTP passive mode needs its data-port range forwarded too - SFTP over the SSH forward is easier. Details in the README.", 12, false, muted));

        LinearLayout c3 = cardBox(pageMore, "Always running");
        batteryView = label("", 14, true, text);
        c3.addView(batteryView);
        batteryHint = label("", 12, false, muted);
        c3.addView(batteryHint);
        LinearLayout row3 = new LinearLayout(this);
        batteryBtn = btn("Allow background running", true);
        Button appset = btn("App settings", false);
        row3.addView(batteryBtn); row3.addView(appset); c3.addView(row3);
        c3.addView(label("Recommended: 1) Allow background running above. "
                + "2) In App settings, enable Autostart and set battery to Unrestricted "
                + "(wording varies by phone). 3) Lock TS Proxy in Recents.", 12, false, muted));
        refreshBatteryStatus();

        LinearLayout cUp = cardBox(pageMore, "Updates");
        final TextView updateView = label("Version " + Updater.currentVersion(this)
                + " - updates are published on GitHub Releases.", 13, false, muted);
        cUp.addView(updateView);
        final String[] pendingApk = {""}; final String[] pendingTag = {""};
        LinearLayout upRow = new LinearLayout(this);
        Button checkBtn = btn("Check for updates", false);
        final Button installBtn = btn("Download & install", true);
        installBtn.setVisibility(View.GONE);
        upRow.addView(checkBtn); upRow.addView(installBtn); cUp.addView(upRow);
        checkBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            updateView.setText("Checking GitHub Releases...");
            Updater.check(MainActivity.this, new Updater.Callback() {
                public void onResult(String message, String tag, String apkUrl) {
                    updateView.setText(message);
                    pendingTag[0] = tag; pendingApk[0] = apkUrl;
                    boolean show = !apkUrl.isEmpty()
                        && Updater.isNewer(tag, Updater.currentVersion(MainActivity.this));
                    installBtn.setVisibility(show ? View.VISIBLE : View.GONE);
                }
            });
        }});
        installBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (!pendingApk[0].isEmpty())
                Updater.downloadAndInstall(MainActivity.this, pendingApk[0], pendingTag[0]);
        }});

        LinearLayout c4 = cardBox(pageMore, "Log");
        // NOTE: btn() uses width=0+weight for horizontal rows; in this
        // vertical card that made the toggle 0dp wide (invisible). Give
        // the log buttons explicit full/row widths.
        LinearLayout logBtnRow = new LinearLayout(this);
        final Button toggleLog = btn("Hide log", false);
        Button copyLog = btn("Copy log", false);
        Button clearLog = btn("Clear", false);
        logBtnRow.addView(toggleLog); logBtnRow.addView(copyLog); logBtnRow.addView(clearLog);
        c4.addView(logBtnRow);
        // v0.13 crash fix: do NOT nest a ScrollView with a selectable
        // TextView holding the persisted log tail inside the outer
        // ScrollView - on open that measured/rendered the whole tail
        // at full height and crashed on some devices. One fixed-height
        // TextView that scrolls internally, bounded text (see LogBus).
        logView = new TextView(this); logView.setTextSize(11);
        logView.setTypeface(Typeface.MONOSPACE); logView.setTextColor(text);
        logView.setMovementMethod(new android.text.method.ScrollingMovementMethod());
        logView.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(300)));
        logView.setBackground(rounded(dark ? 0xFF0B1220 : 0xFFF8FAFC, 12));
        logView.setPadding(dp(8), dp(8), dp(8), dp(8));
        logScroll = logView;
        c4.addView(logView);
        toggleLog.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean show = logScroll.getVisibility() != View.VISIBLE;
                logScroll.setVisibility(show ? View.VISIBLE : View.GONE);
                toggleLog.setText(show ? "Hide log" : "Show log");
                if (show) refreshLogView();
            }
        });
        copyLog.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("tsproxy-log", LogBus.snapshot()));
                Toast.makeText(MainActivity.this, "Log copied (" + LogBus.lineCount()
                        + " lines)", Toast.LENGTH_SHORT).show();
            }
        });
        clearLog.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { LogBus.clear(); refreshLogView(); }
        });
        refreshLogView();

        setContentView(scroll);
        showTab(prefs.getInt("tab", 0));
        refreshForwards();

        start.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            String host = hostField.getText().toString().trim();
            if (host.isEmpty()) host = "ts-proxy";
            getSharedPreferences("tsproxy", MODE_PRIVATE).edit()
                .putString("hostname", host).putBoolean("wakelock", wakeBox.isChecked()).apply();
            Intent i = new Intent(MainActivity.this, ProxyService.class);
            i.putExtra("hostname", host);
            i.putExtra("authkey", keyField.getText().toString().trim());
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
            Toast.makeText(MainActivity.this, "Starting...", Toast.LENGTH_SHORT).show();
        }});
        loginBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            String host = hostField.getText().toString().trim();
            if (host.isEmpty()) host = "ts-proxy";
            getSharedPreferences("tsproxy", MODE_PRIVATE).edit()
                .putString("hostname", host).putBoolean("wakelock", wakeBox.isChecked()).apply();
            lastOpenedUrl = getSharedPreferences("tsproxy", MODE_PRIVATE).getString("openedLoginUrl", "");
            Intent i = new Intent(MainActivity.this, ProxyService.class);
            i.setAction("LOGIN"); i.putExtra("hostname", host);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
            Toast.makeText(MainActivity.this, "Preparing login page...", Toast.LENGTH_LONG).show();
        }});
        openLoginBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (LogBus.loginUrl.isEmpty()) {
                Toast.makeText(MainActivity.this, "No login link yet - tap Login first", Toast.LENGTH_LONG).show();
            } else openUrl(LogBus.loginUrl);
        }});
        logoutBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            Intent i = new Intent(MainActivity.this, ProxyService.class);
            i.setAction("LOGOUT"); startService(i);
            Toast.makeText(MainActivity.this, "Logging out...", Toast.LENGTH_SHORT).show();
        }});
        stop.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            Intent i = new Intent(MainActivity.this, ProxyService.class);
            i.setAction("STOP"); startService(i);
        }});
        copy.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("proxy", "socks5h://127.0.0.1:1055"));
            Toast.makeText(MainActivity.this, "Copied socks5h://127.0.0.1:1055", Toast.LENGTH_SHORT).show();
        }});
        batteryBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (isBatteryExempt()) {
                // Already granted: open the system list so the user can verify/change it.
                try {
                    startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this,
                            "Background running already allowed", Toast.LENGTH_SHORT).show();
                }
                return;
            }
            try {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            }
            // The system popup may return without pausing us, and some OEM skins
            // apply the grant with a delay: re-check a few times after the tap.
            uiHandler.postDelayed(new Runnable() { public void run() { refreshBatteryStatus(); } }, 600);
            uiHandler.postDelayed(new Runnable() { public void run() { refreshBatteryStatus(); } }, 2000);
            uiHandler.postDelayed(new Runnable() { public void run() { refreshBatteryStatus(); } }, 5000);
        }});
        appset.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        }});
    }

    private void showTab(int idx) {
        if (tabPages == null || idx < 0 || idx >= tabPages.length) idx = 0;
        currentTab = idx;
        for (int i = 0; i < tabPages.length; i++) {
            tabPages[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            tabBtns[i].setBackground(rounded(i == idx ? accent
                    : (dark ? 0xFF37474F : 0xFFCFD8DC), 14));
            tabBtns[i].setTextColor(i == idx ? Color.WHITE : text);
        }
        getSharedPreferences("tsproxy", MODE_PRIVATE).edit().putInt("tab", idx).apply();
        if (scroll != null) scroll.post(new Runnable() { public void run() {
            scroll.scrollTo(0, 0); }});
        if (idx == 1) refreshForwards();
        if (idx == 3) { refreshBatteryStatus(); refreshLogView(); }
    }

    private boolean isLocalPortFree(int port) {
        for (ForwardManager.Forward f : ForwardManager.load(this))
            if (f.localPort == port) return false;
        java.net.ServerSocket ss = null;
        try {
            ss = new java.net.ServerSocket(port, 1,
                    java.net.InetAddress.getByName("127.0.0.1"));
            return true;
        } catch (Exception e) { return false; }
        finally { if (ss != null) try { ss.close(); } catch (Exception e) { } }
    }

    private String schemeFor(ForwardManager.Forward f) {
        String lab = f.label.toLowerCase();
        if (f.remotePort == 22 || lab.contains("ssh") || lab.contains("sftp"))
            return "ssh://127.0.0.1:" + f.localPort;
        if (f.remotePort == 21 || lab.contains("ftp"))
            return "ftp://127.0.0.1:" + f.localPort;
        if (f.remotePort == 443 || lab.contains("https"))
            return "https://127.0.0.1:" + f.localPort;
        if (f.remotePort == 80 || f.remotePort == 8080 || lab.contains("http")
                || lab.contains("web"))
            return "http://127.0.0.1:" + f.localPort;
        return "127.0.0.1:" + f.localPort;
    }

    private int freeLocalPort() {
        java.util.Set<Integer> used = new java.util.HashSet<Integer>();
        for (ForwardManager.Forward f : ForwardManager.load(this)) used.add(f.localPort);
        for (int port = 20000; port < 21000; port++) {
            if (used.contains(port)) continue;
            java.net.ServerSocket ss = null;
            try {
                ss = new java.net.ServerSocket(port, 1,
                        java.net.InetAddress.getByName("127.0.0.1"));
                return port;
            } catch (Exception e) {
                // in use, try next
            } finally {
                if (ss != null) try { ss.close(); } catch (Exception e) { }
            }
        }
        return -1;
    }

    private void scrollToHermes(final View card) {
        if (scroll == null || card == null) return;
        scroll.post(new Runnable() { public void run() {
            scroll.smoothScrollTo(0, Math.max(0, card.getTop() - dp(8)));
        }});
    }

    private void refreshDevices() {
        if (devicesBox == null) return;
        StringBuilder sig = new StringBuilder();
        for (LogBus.Device d : LogBus.devices)
            sig.append(d.host).append(d.online).append(d.ip).append(';');
        if (sig.toString().equals(lastDeviceSig)) return;
        lastDeviceSig = sig.toString();
        LinearLayout[] boxes = {devicesBox, devicesBox2};
        for (LinearLayout box : boxes) {
            if (box == null) continue;
            box.removeAllViews();
            if (!LogBus.enrolled) {
                box.addView(label("Log in to see your devices.", 13, false, muted));
                continue;
            }
            if (LogBus.devices.isEmpty()) {
                box.addView(label("No devices found yet - waiting for tailnet...", 13, false, muted));
                continue;
            }
            for (final LogBus.Device d : LogBus.devices) {
                String title = (d.online ? "[online]  " : "[offline] ") + d.host
                        + (d.os.isEmpty() ? "" : "  (" + d.os + ")");
                String sub = (d.dns.isEmpty() ? "" : d.dns + "  ") + d.ip;
                Button b = btn(title + (sub.isEmpty() ? "" : "\n" + sub), false);
                b.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
                b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                    selectedHost = d.dns.isEmpty() ? d.host : d.dns;
                    selectedIp = d.ip == null ? "" : d.ip.trim();
                    selectedView.setText("Selected: " + d.host + "  (" + selectedHost + ")");
                    if (hermesDeviceView != null)
                        hermesDeviceView.setText("Selected device: " + d.host
                                + (selectedIp.isEmpty() ? "" : "  (" + selectedIp + ")"));
                }});
                LinearLayout r = new LinearLayout(this); r.addView(b);
                box.addView(r);
            }
        }
    }

    private void updateAuthUi() {
        boolean in = LogBus.enrolled;
        int loginVis = in ? View.GONE : View.VISIBLE;
        if (loginBtn != null) loginBtn.setVisibility(loginVis);
        if (openLoginBtn != null) openLoginBtn.setVisibility(loginVis);
        if (loginHelp != null) loginHelp.setVisibility(loginVis);
        if (hostField != null) hostField.setVisibility(loginVis);
        if (keyField != null) keyField.setVisibility(loginVis);
        if (logoutBtn != null) logoutBtn.setVisibility(in ? View.VISIBLE : View.GONE);
    }

    private void openUrl(String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            // Custom Tab hints (browsers that support it open an in-app tab)
            i.putExtra("android.support.customtabs.extra.TITLE_VISIBILITY", 1);
            startActivity(i);
        } catch (Exception e) {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("login", url));
            Toast.makeText(this, "No browser found - login link copied", Toast.LENGTH_LONG).show();
        }
    }

    private void addForward(int lp, String host, int rp, String lab) {
        List<ForwardManager.Forward> list = ForwardManager.load(this);
        for (ForwardManager.Forward f : list) if (f.localPort == lp) {
            Toast.makeText(this, "Local port " + lp + " already used", Toast.LENGTH_LONG).show(); return;
        }
        list.add(new ForwardManager.Forward(lp, host, rp, lab));
        LogBus.log("[fwd] added 127.0.0.1:" + lp + " -> " + host + ":" + rp);
        ForwardManager.save(this, list);
        refreshForwards(); reloadService();
        Toast.makeText(this, "Added 127.0.0.1:" + lp + " -> " + host + ":" + rp, Toast.LENGTH_SHORT).show();
    }

    private void reloadService() {
        if (!LogBus.running) return;
        Intent i = new Intent(this, ProxyService.class); i.setAction("RELOAD");
        startService(i);
    }

    private void refreshForwards() {
        List<ForwardManager.Forward> list = ForwardManager.load(this);
        if (forwardsBox != null) forwardsBox.removeAllViews();
        if (list.isEmpty()) { forwardsView.setText("No forwards yet."); return; }
        forwardsView.setText("Tap a forward to copy its connect address:");
        for (final ForwardManager.Forward f : list) {
            final String addr = "127.0.0.1:" + f.localPort;
            final String url = schemeFor(f);
            String state = !f.enabled ? "off" : ForwardManager.activeState(f.localPort);

            // Full-width forward card: title row (address + status chip),
            // target row, copy row with Delete aligned right on the same row.
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setBackground(rounded(dark ? 0xFF263238 : 0xFFECEFF1, 14));
            item.setPadding(dp(14), dp(10), dp(14), dp(10));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(-1, -2);
            ilp.setMargins(0, dp(5), 0, dp(5));
            item.setLayoutParams(ilp);
            item.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("forward", url));
                Toast.makeText(MainActivity.this, "Copied " + url, Toast.LENGTH_SHORT).show();
            }});

            LinearLayout titleRow = new LinearLayout(this);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = label(addr, 16, true, text);
            title.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
            titleRow.addView(title);
            TextView chip = label(state, 11, true,
                    "listening".equals(state) ? Color.WHITE : text);
            chip.setBackground(rounded("listening".equals(state) ? accent
                    : (dark ? 0xFF37474F : 0xFFCFD8DC), 10));
            chip.setPadding(dp(8), dp(2), dp(8), dp(2));
            titleRow.addView(chip);
            item.addView(titleRow);

            item.addView(label("forwards to  " + f.host + ":" + f.remotePort
                    + (f.label.isEmpty() ? "" : "   (" + f.label + ")"), 13, false, muted));

            LinearLayout copyRow = new LinearLayout(this);
            copyRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView copyText = label(url + "   tap to copy", 13, false, accent);
            copyText.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
            copyRow.addView(copyText);
            Button del = new Button(this);
            del.setText("Delete"); del.setAllCaps(false);
            del.setTextColor(0xFFDC2626); del.setTextSize(13);
            del.setBackground(rounded(dark ? 0xFF37474F : 0xFFCFD8DC, 10));
            del.setMinHeight(dp(36)); del.setMinimumHeight(dp(36));
            del.setPadding(dp(14), 0, dp(14), 0);
            del.setLayoutParams(new LinearLayout.LayoutParams(-2, dp(36)));
            del.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                List<ForwardManager.Forward> list = ForwardManager.load(MainActivity.this);
                for (int i = list.size() - 1; i >= 0; i--)
                    if (list.get(i).localPort == f.localPort) list.remove(i);
                ForwardManager.save(MainActivity.this, list);
                LogBus.log("[fwd] deleted " + addr);
                refreshForwards(); reloadService();
                Toast.makeText(MainActivity.this, "Deleted " + addr, Toast.LENGTH_SHORT).show();
            }});
            // Start/Stop toggle: a stopped forward can be started again
            // in place - no delete + recreate. Stop persists enabled=off
            // (survives restart); Start re-enables and, if the proxy is
            // off, starts the service too.
            final boolean isListening = "listening".equals(state);
            Button toggle = new Button(this);
            toggle.setText(isListening ? "Stop" : "Start"); toggle.setAllCaps(false);
            toggle.setTextColor(isListening ? text : Color.WHITE); toggle.setTextSize(13);
            toggle.setBackground(rounded(isListening
                    ? (dark ? 0xFF37474F : 0xFFCFD8DC) : accent, 10));
            toggle.setMinHeight(dp(36)); toggle.setMinimumHeight(dp(36));
            toggle.setPadding(dp(14), 0, dp(14), 0);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, dp(36));
            tlp.setMargins(0, 0, dp(6), 0);
            toggle.setLayoutParams(tlp);
            toggle.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                if (isListening) {
                    ForwardManager.setEnabled(MainActivity.this, f.localPort, false);
                    ForwardManager.stopOne(f.localPort);
                    LogBus.log("[fwd] " + addr + " stopped by user (kept, can Start again)");
                    Toast.makeText(MainActivity.this,
                            "Stopped " + addr + " - tap Start to run it again",
                            Toast.LENGTH_SHORT).show();
                    refreshForwards();
                } else {
                    ForwardManager.setEnabled(MainActivity.this, f.localPort, true);
                    if (LogBus.running) {
                        ForwardManager.startOne(MainActivity.this, f.localPort);
                    } else {
                        String host = getSharedPreferences("tsproxy", MODE_PRIVATE)
                                .getString("hostname", "ts-proxy");
                        Intent i = new Intent(MainActivity.this, ProxyService.class);
                        i.putExtra("hostname", host);
                        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
                        else startService(i);
                    }
                    LogBus.log("[fwd] " + addr + " start requested by user");
                    Toast.makeText(MainActivity.this, "Starting " + addr + "...",
                            Toast.LENGTH_SHORT).show();
                    refreshForwards();
                    uiHandler.postDelayed(new Runnable() { public void run() {
                        refreshForwards(); }}, 1500);
                }
            }});
            copyRow.addView(toggle);
            copyRow.addView(del);
            item.addView(copyRow);

            if (forwardsBox != null) forwardsBox.addView(item);
        }
    }

    private boolean isBatteryExempt() {
        if (Build.VERSION.SDK_INT < 23) return true;
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void refreshBatteryStatus() {
        if (batteryView == null) return;
        boolean exempt = isBatteryExempt();
        batteryView.setText(exempt
                ? "Background running: ALLOWED"
                : "Background running: NOT ALLOWED");
        batteryView.setTextColor(exempt ? accent : 0xFFDC2626);
        batteryHint.setText(exempt
                ? "Android battery optimization is off for TS Proxy, so the proxy "
                        + "can keep running in the background."
                : "Tap Allow below and choose Allow in the system popup. If you already "
                        + "allowed it but this still says NOT ALLOWED, your phone maker uses "
                        + "a separate background setting: open App settings, then set battery "
                        + "to Unrestricted and enable Autostart for TS Proxy.");
        if (batteryBtn != null)
            batteryBtn.setText(exempt ? "Battery settings" : "Allow background running");
    }

    @Override protected void onResume() {
        super.onResume(); LogBus.add(this); refreshForwards(); updateAuthUi();
        lastDeviceSig = ""; refreshDevices(); refreshBatteryStatus(); refreshLogView();
        uiHandler.removeCallbacks(batteryPoll);
        uiHandler.postDelayed(batteryPoll, 2000);
    }
    @Override protected void onPause() {
        uiHandler.removeCallbacks(batteryPoll);
        LogBus.remove(this); super.onPause();
    }

    private void refreshLogView() {
        try { refreshLogViewInner(); } catch (Throwable ignored) {}
    }
    private void refreshLogViewInner() {
        if (logView == null || logScroll == null) return;
        // Render only the tail: a single TextView holding the whole
        // buffer inside a ScrollView can exceed the max texture height
        // and draw completely blank (the v0.11 empty-log bug).
        String tail = LogBus.snapshotTail(60);
        logView.setText(tail.trim().isEmpty()
                ? "(no log lines yet - start TS Proxy, create a forward, or fetch a Hermes token)"
                : tail);
        logView.post(new Runnable() { public void run() {
            try { int y = logView.getLayout() == null ? 0
                    : logView.getLayout().getHeight() - logView.getHeight();
                  if (y > 0) logView.scrollTo(0, y); } catch (Throwable ignored) {} } });
    }

    private long lastUiAt = 0;
    private boolean logRefreshPending = false;
    public void onLog(final String all) {
        long now = System.currentTimeMillis();
        if (now - lastUiAt < 400 && LogBus.enrolled) {
            // Throttled: still schedule one trailing refresh so the last
            // lines are never dropped from the visible log.
            if (!logRefreshPending) {
                logRefreshPending = true;
                uiHandler.postDelayed(new Runnable() { public void run() {
                    logRefreshPending = false; refreshLogView();
                }}, 450);
            }
            return;
        }
        lastUiAt = now;
        runOnUiThread(new Runnable() { public void run() { try {
            if (logView == null) return;
            if (logScroll.getVisibility() == View.VISIBLE) refreshLogView();
            statusView.setText((LogBus.running ? "[ON] " : "[OFF] ") + LogBus.status);
            updateAuthUi(); refreshDevices();
            if (accountView != null) {
                String extra = "";
                if (!LogBus.enrolled && !LogBus.loginUrl.isEmpty()) {
                    long age = (System.currentTimeMillis() - LogBus.loginUrlAt) / 1000;
                    extra = "\nLogin link ready (" + age + "s old) - tap Open login page";
                }
                accountView.setText(LogBus.accountInfo + extra);
            }
            if (!LogBus.loginUrl.isEmpty() && !LogBus.loginUrl.equals(lastOpenedUrl)) {
                lastOpenedUrl = LogBus.loginUrl;
                getSharedPreferences("tsproxy", MODE_PRIVATE).edit()
                    .putString("openedLoginUrl", lastOpenedUrl).apply();
                openUrl(LogBus.loginUrl);
            }
            // log auto-scroll handled in refreshLogView
        } catch (Throwable ignored) {} }});
    }
}
