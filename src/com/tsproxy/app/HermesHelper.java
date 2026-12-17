package com.tsproxy.app;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.ProxySOCKS5;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.UserInfo;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetches the Hermes dashboard session token from a tailnet host over SSH.
 *
 * Security design:
 * - The SSH password is entered by the user for this one fetch, held only in
 *   memory, never stored, and wiped by the caller afterwards.
 * - The SSH connection goes through TS Proxy's own SOCKS5 proxy, so it stays
 *   inside the tailnet; the token never leaves the phone except into the
 *   clipboard when the user taps Copy.
 * - Host key checking is trust-on-first-use: the caller shows the SHA256
 *   fingerprint for confirmation the first time and remembers it; a changed
 *   fingerprint prompts again (possible MITM or reinstalled server).
 * - Algorithms are restricted to ones Android's crypto providers support
 *   without extra libraries (ECDH key exchange, ECDSA/RSA-SHA2 host keys),
 *   so no Bouncy Castle is needed.
 */
public class HermesHelper {

    public interface HostKeyConfirm {
        /** Called on the fetch thread; must block until the user decides. */
        boolean confirm(String fingerprint, String prompt);
    }

    public interface Callback {
        void onResult(String token, boolean serveListening, String fingerprint);
        void onError(String message);
    }

    private static final Pattern FP = Pattern.compile("SHA256:[A-Za-z0-9+/=]+");

    public static void fetch(final String host, final String user, final char[] password,
                             final int gatewayPort, final boolean createIfMissing,
                             final String knownFingerprint,
                             final HostKeyConfirm confirm, final Callback cb) {
        new Thread(new Runnable() {
            public void run() {
                Session session = null;
                final String[] acceptedFp = {""};
                try {
                    JSch jsch = new JSch();
                    session = jsch.getSession(user, host, 22);
                    session.setProxy(new ProxySOCKS5("127.0.0.1", 1055));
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
                    session.setUserInfo(new UserInfo() {
                        public String getPassphrase() { return null; }
                        public String getPassword() { return null; }
                        public boolean promptPassword(String message) { return false; }
                        public boolean promptPassphrase(String message) { return false; }
                        public boolean promptYesNo(String message) {
                            String fp = "";
                            Matcher m = FP.matcher(message == null ? "" : message);
                            if (m.find()) fp = m.group();
                            if (!fp.isEmpty() && fp.equals(knownFingerprint)) {
                                acceptedFp[0] = fp;
                                return true;
                            }
                            boolean ok = confirm.confirm(fp, message == null ? "" : message);
                            if (ok) acceptedFp[0] = fp;
                            return ok;
                        }
                        public void showMessage(String message) { }
                    });
                    session.connect(20000);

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
                    ch.setErrStream(new ByteArrayOutputStream());
                    InputStream in = ch.getInputStream();
                    ch.connect(10000);
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[1024];
                    long deadline = System.currentTimeMillis() + 20000;
                    while (System.currentTimeMillis() < deadline) {
                        while (in.available() > 0) {
                            int n = in.read(buf);
                            if (n < 0) break;
                            out.write(buf, 0, n);
                        }
                        if (ch.isClosed()) break;
                        Thread.sleep(100);
                    }
                    ch.disconnect();

                    String token = "";
                    boolean serveOk = false;
                    for (String line : out.toString("UTF-8").split("\n")) {
                        String t = line.trim();
                        if (t.equals("__SERVE_OK__")) serveOk = true;
                        else if (!t.equals("__SERVE_DOWN__") && !t.isEmpty() && token.isEmpty())
                            token = t;
                    }
                    if (token.isEmpty()) {
                        cb.onError("No Hermes token found on " + host
                                + " (~/.hermes/.env has no HERMES_DASHBOARD_SESSION_TOKEN). "
                                + "Tick 'Create token on server if missing' and try again, "
                                + "or create it manually over SSH.");
                    } else {
                        cb.onResult(token, serveOk, acceptedFp[0]);
                    }
                } catch (Exception e) {
                    String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                    if (msg.contains("Auth fail"))
                        msg = "SSH login failed - check username/password for " + host + ".";
                    else if (msg.contains("reject HostKey") || msg.contains("HostKey"))
                        msg = "Host key was not accepted, so nothing was fetched.";
                    else if (msg.contains("proxy") || msg.contains("SOCKS")
                            || msg.contains("Connection refused"))
                        msg = "Could not reach " + host + ":22 through TS Proxy. "
                                + "Make sure TS Proxy is started, logged in, and the device is online.";
                    cb.onError(msg);
                } finally {
                    if (session != null) session.disconnect();
                }
            }
        }, "hermes-fetch").start();
    }
}
