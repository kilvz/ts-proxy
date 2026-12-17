package com.tsproxy.app;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.ProxySOCKS5;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.UIKeyboardInteractive;
import com.jcraft.jsch.UserInfo;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetches the Hermes dashboard session token from a tailnet host over SSH.
 *
 * Why an SSH username/password at all? The token lives in a file on the
 * server (~/.hermes/.env), so the only way to read it automatically is to
 * log in to that server once over SSH - the same login the user would type
 * into an SSH app. The password is used for this one fetch, held only in
 * memory, never stored, and wiped by the caller afterwards.
 *
 * - The SSH connection goes through TS Proxy's own SOCKS5 proxy, so it stays
 *   inside the tailnet; the token never leaves the phone except into the
 *   clipboard when the user taps Copy.
 * - Host key checking is trust-on-first-use: the caller shows the SHA256
 *   fingerprint for confirmation the first time and remembers it; a changed
 *   fingerprint prompts again (possible MITM or reinstalled server).
 * - Algorithms are restricted to ones Android's crypto providers support
 *   without extra libraries (ECDH key exchange, ECDSA/RSA-SHA2 host keys),
 *   so no Bouncy Castle is needed.
 * - Every step reports through Callback.onStatus and every failure through
 *   Callback.onError with the underlying cause included - nothing is
 *   swallowed, so the UI can always show what happened.
 */
public class HermesHelper {

    public interface HostKeyConfirm {
        /** Called on the fetch thread; must block until the user decides. */
        boolean confirm(String fingerprint, String prompt);
    }

    public interface Callback {
        /** Progress step, e.g. "Logging in over SSH...". Any thread. */
        void onStatus(String step);
        void onResult(String token, boolean serveListening, String fingerprint);
        void onError(String message);
    }

    private static final Pattern FP = Pattern.compile("SHA256:[A-Za-z0-9+/=]+");

    public static void fetch(final String host, final String user, final char[] password,
                             final int gatewayPort, final boolean createIfMissing,
                             final String knownFingerprint,
                             final HostKeyConfirm confirm, final Callback cb) {
        fetch(host, 22, 1055, user, password, gatewayPort, createIfMissing,
                knownFingerprint, confirm, cb);
    }

    /** Full form with explicit SSH/proxy ports (also used by desktop tests). */
    public static void fetch(final String host, final int sshPort, final int proxyPort,
                             final String user, final char[] password,
                             final int gatewayPort, final boolean createIfMissing,
                             final String knownFingerprint,
                             final HostKeyConfirm confirm, final Callback cb) {
        new Thread(new Runnable() {
            public void run() {
                Session session = null;
                final String[] acceptedFp = {""};
                try {
                    cb.onStatus("Step 1/4: connecting to " + host + ":" + sshPort
                            + " through TS Proxy (127.0.0.1:" + proxyPort + ")...");
                    JSch jsch = new JSch();
                    session = jsch.getSession(user, host, sshPort);
                    session.setProxy(new ProxySOCKS5("127.0.0.1", proxyPort));
                    session.setPassword(new String(password));
                    session.setConfig("StrictHostKeyChecking", "ask");
                    session.setConfig("kex",
                            "ecdh-sha2-nistp256,ecdh-sha2-nistp384,ecdh-sha2-nistp521,"
                                    + "diffie-hellman-group14-sha256");
                    session.setConfig("server_host_key",
                            "ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521,"
                                    + "rsa-sha2-512,rsa-sha2-256");
                    session.setConfig("PreferredAuthentications",
                            "password,keyboard-interactive");
                    // One try per method: without this JSch resubmits the same
                    // password until the server disconnects with "Too many
                    // authentication failures", hiding the real reason.
                    session.setConfig("MaxAuthTries", "2");
                    session.setUserInfo(new FetchUserInfo(password, user, host,
                            knownFingerprint, confirm, cb, acceptedFp));
                    session.connect(20000);

                    cb.onStatus("Step 3/4: logged in - reading the Hermes token from "
                            + "~/.hermes/.env on " + host + "...");
                    StringBuilder cmd = new StringBuilder();
                    if (createIfMissing) {
                        cmd.append("mkdir -p ~/.hermes; touch ~/.hermes/.env; chmod 600 ~/.hermes/.env; ");
                        cmd.append("grep -q '^HERMES_DASHBOARD_SESSION_TOKEN=' ~/.hermes/.env 2>/dev/null || ");
                        cmd.append("echo \"HERMES_DASHBOARD_SESSION_TOKEN=$(openssl rand -hex 32)\" >> ~/.hermes/.env; ");
                    }
                    cmd.append("grep '^HERMES_DASHBOARD_SESSION_TOKEN=' ~/.hermes/.env 2>/dev/null "
                            + "| head -n 1 | cut -d= -f2-; ");
                    cmd.append("ss -ltn 2>/dev/null | grep -q ':").append(gatewayPort)
                            .append(" ' && echo __SERVE_OK__ || echo __SERVE_DOWN__");

                    ChannelExec ch = (ChannelExec) session.openChannel("exec");
                    ch.setCommand(cmd.toString());
                    ByteArrayOutputStream err = new ByteArrayOutputStream();
                    ch.setErrStream(err);
                    InputStream in = ch.getInputStream();
                    ch.connect(10000);
                    // Blocking read until EOF: polling available()/isClosed()
                    // can race and drop the token line.
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[1024];
                    session.setTimeout(20000);
                    int n;
                    while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
                    while (!ch.isClosed()) Thread.sleep(50);
                    int exit = ch.getExitStatus();
                    ch.disconnect();

                    cb.onStatus("Step 4/4: checking the result...");
                    String[] parsed = parseOutput(out.toString("UTF-8"));
                    String token = parsed[0];
                    boolean serveOk = "1".equals(parsed[1]);
                    if (token.isEmpty()) {
                        String detail = err.toString("UTF-8").trim();
                        cb.onError("Logged in to " + host + " OK, but no Hermes token was found "
                                + "(~/.hermes/.env has no HERMES_DASHBOARD_SESSION_TOKEN"
                                + (exit > 0 ? ", remote command exit " + exit : "")
                                + (detail.isEmpty() ? "" : ": " + detail) + "). "
                                + "Tick 'Create token on server if missing' and tap Fetch again.");
                    } else {
                        cb.onResult(token, serveOk, acceptedFp[0]);
                    }
                } catch (Exception e) {
                    cb.onError(describeError(e, host, sshPort, user));
                } finally {
                    if (session != null) session.disconnect();
                }
            }
        }, "hermes-fetch").start();
    }

    /**
     * UserInfo + UIKeyboardInteractive in one object (JSch checks
     * instanceof UIKeyboardInteractive). Many servers (PAM) only offer
     * keyboard-interactive instead of plain password auth; without answering
     * its prompts, login fails despite a correct password.
     */
    static class FetchUserInfo implements UserInfo, UIKeyboardInteractive {
        private final char[] password;
        private final String user, host, knownFingerprint;
        private final HostKeyConfirm confirm;
        private final Callback cb;
        private final String[] acceptedFp;
        FetchUserInfo(char[] password, String user, String host, String knownFingerprint,
                      HostKeyConfirm confirm, Callback cb, String[] acceptedFp) {
            this.password = password; this.user = user; this.host = host;
            this.knownFingerprint = knownFingerprint; this.confirm = confirm;
            this.cb = cb; this.acceptedFp = acceptedFp;
        }
        public String getPassphrase() { return null; }
        public String getPassword() { return new String(password); }
        public boolean promptPassword(String message) { return true; }
        public boolean promptPassphrase(String message) { return false; }
        public boolean promptYesNo(String message) {
            String fp = "";
            Matcher m = FP.matcher(message == null ? "" : message);
            if (m.find()) fp = m.group();
            if (!fp.isEmpty() && fp.equals(knownFingerprint)) {
                acceptedFp[0] = fp;
                cb.onStatus("Step 2/4: host key already trusted, logging in as "
                        + user + "...");
                return true;
            }
            cb.onStatus("Step 2/4: waiting for you to confirm the SSH host key...");
            boolean ok = confirm.confirm(fp, message == null ? "" : message);
            if (ok) {
                acceptedFp[0] = fp;
                cb.onStatus("Step 2/4: host key trusted, logging in as " + user + "...");
            }
            return ok;
        }
        public void showMessage(String message) { }
        public String[] promptKeyboardInteractive(String destination, String name,
                String instruction, String[] prompt, boolean[] echo) {
            String[] answers = new String[prompt.length];
            for (int i = 0; i < prompt.length; i++) answers[i] = new String(password);
            return answers;
        }
    }

    /** Returns {token, serveOk ? "1" : "0"} from the remote command output. */
    static String[] parseOutput(String output) {
        String token = "";
        boolean serveOk = false;
        for (String line : output.split("\n")) {
            String t = line.trim();
            if (t.equals("__SERVE_OK__")) serveOk = true;
            else if (!t.equals("__SERVE_DOWN__") && !t.isEmpty() && token.isEmpty())
                token = t;
        }
        return new String[]{token, serveOk ? "1" : "0"};
    }

    static String describeError(Exception e, String host, int sshPort, String user) {
        String msg = e.getMessage() == null ? "" : e.getMessage();
        String low = msg.toLowerCase();
        String cause = " (cause: " + e.getClass().getSimpleName()
                + (msg.isEmpty() ? "" : ": " + msg) + ")";
        if (low.contains("auth fail") || low.contains("too many authentication"))
            return "SSH login failed for user '" + user + "' on " + host
                    + " - this must be the server's SSH username/password (the same login "
                    + "you use in an SSH app), not a Hermes password. Check it and tap Fetch "
                    + "again." + cause;
        if (low.contains("reject hostkey") || low.contains("hostkey"))
            return "The SSH host key was not accepted, so nothing was fetched. "
                    + "Tap Fetch again and choose Trust if the fingerprint is your server's."
                    + cause;
        if (low.contains("algorithm") || low.contains("kex") || low.contains("negotiat"))
            return "SSH algorithm negotiation failed with " + host
                    + " - the server may only offer an Ed25519 host key, which this app "
                    + "cannot verify yet. Enable an ECDSA or RSA host key in sshd on the "
                    + "server and try again." + cause;
        if (low.contains("proxy") || low.contains("socks") || low.contains("connection refused"))
            return "Could not reach " + host + ":" + sshPort + " through TS Proxy. "
                    + "Make sure TS Proxy is started and logged in, the device is online, "
                    + "and SSH (port " + sshPort + ") is running on it." + cause;
        if (low.contains("timeout") || low.contains("timed out"))
            return "Timed out connecting to " + host + ":" + sshPort
                    + " - device offline, SSH not running, or TS Proxy not started." + cause;
        return "Hermes token fetch failed for " + host + "." + cause;
    }
}
