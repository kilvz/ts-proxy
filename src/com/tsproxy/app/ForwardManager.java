package com.tsproxy.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

public class ForwardManager {
    public static class Forward {
        public int localPort; public String host; public int remotePort; public String label;
        public volatile String state = "stopped";
        ServerSocket server; Thread thread; volatile boolean alive;
        Forward(int l, String h, int r, String lab) { localPort=l; host=h; remotePort=r; label=lab; }
        public String key() { return localPort+"|"+clean(host)+"|"+remotePort+"|"+clean(label); }
        static String clean(String s) { return s == null ? "" : s.replaceAll("[|\\r\\n]", " ").trim(); }
    }

    private static final List<Forward> ACTIVE = new ArrayList<Forward>();
    private static final Set<Socket> CLIENTS =
        Collections.newSetFromMap(new ConcurrentHashMap<Socket, Boolean>());
    private static final Semaphore CONN_LIMIT = new Semaphore(64);

    public static synchronized List<Forward> load(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences("tsproxy", Context.MODE_PRIVATE);
        String raw = p.getString("forwards", "");
        List<Forward> out = new ArrayList<Forward>();
        if (raw != null) for (String line : raw.split("\n")) {
            String[] a = line.split("\\|", -1);
            if (a.length >= 3) {
                try { out.add(new Forward(Integer.parseInt(a[0].trim()), a[1].trim(),
                        Integer.parseInt(a[2].trim()), a.length > 3 ? a[3].trim() : "")); }
                catch (Exception ignored) {}
            }
        }
        return out;
    }

    public static synchronized void save(Context ctx, List<Forward> list) {
        StringBuilder sb = new StringBuilder();
        for (Forward f : list) { if (sb.length() > 0) sb.append('\n'); sb.append(f.key()); }
        ctx.getSharedPreferences("tsproxy", Context.MODE_PRIVATE).edit()
           .putString("forwards", sb.toString()).apply();
    }

    public static synchronized void startAll(Context ctx) {
        stopAll();
        for (final Forward f : load(ctx)) {
            ACTIVE.add(f);
            f.alive = true;
            f.thread = new Thread(new Runnable() { public void run() { serve(f); } },
                    "fwd-" + f.localPort);
            f.thread.start();
        }
        LogBus.log("[fwd] " + ACTIVE.size() + " forward(s) starting");
    }

    public static synchronized void stopAll() {
        for (Forward f : ACTIVE) {
            f.alive = false; f.state = "stopped";
            try { if (f.server != null) f.server.close(); } catch (Exception ignored) {}
        }
        ACTIVE.clear();
        for (Socket s : CLIENTS) try { s.close(); } catch (Exception ignored) {}
        CLIENTS.clear();
    }

    public static synchronized String statusSummary() {
        if (ACTIVE.isEmpty()) return "no forwards active";
        StringBuilder sb = new StringBuilder();
        for (Forward f : ACTIVE) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(f.localPort).append("->").append(f.host).append(':')
              .append(f.remotePort).append(" (").append(f.state).append(')');
        }
        return sb.toString();
    }

    public static synchronized String activeState(int localPort) {
        for (Forward f : ACTIVE) if (f.localPort == localPort) return f.state;
        return "stopped";
    }

    private static void serve(final Forward f) {
        try {
            f.server = new ServerSocket(f.localPort, 50, InetAddress.getByName("127.0.0.1"));
            f.state = "listening";
            LogBus.log("[fwd] 127.0.0.1:" + f.localPort + " -> " + f.host + ":" + f.remotePort + " listening");
            while (f.alive) {
                final Socket client = f.server.accept();
                LogBus.log("[fwd] " + f.localPort + " connection from "
                        + client.getRemoteSocketAddress());
                new Thread(new Runnable() { public void run() { handle(f, client); } }).start();
            }
        } catch (Exception e) {
            if (f.alive) { f.state = "error: " + e.getMessage();
                LogBus.log("[fwd] " + f.localPort + " error " + e); }
        }
    }

    private static void handle(Forward f, Socket client) {
        if (!CONN_LIMIT.tryAcquire()) {
            LogBus.log("[fwd] " + f.localPort + " connection limit reached, dropping");
            try { client.close(); } catch (Exception ignored) {}
            return;
        }
        CLIENTS.add(client);
        Socket upstream = null;
        long started = System.currentTimeMillis();
        final long[] upBytes = {0};
        long downBytes = 0;
        try {
            client.setTcpNoDelay(true);
            upstream = socksConnect(f.host, f.remotePort);
            upstream.setTcpNoDelay(true);
            CLIENTS.add(upstream);
            LogBus.log("[fwd] " + f.localPort + " -> " + f.host + ":" + f.remotePort
                    + " connected in " + (System.currentTimeMillis() - started) + "ms");
            final Socket up = upstream;
            Thread t = new Thread(new Runnable() {
                public void run() { upBytes[0] = pump(client, up); } });
            t.start();
            downBytes = pump(up, client);
            t.join(5000);
        } catch (Exception e) {
            LogBus.log("[fwd] " + f.localPort + "->" + f.host + ":" + f.remotePort + " failed: " + e.getMessage());
        } finally {
            LogBus.log("[fwd] " + f.localPort + " -> " + f.host + ":" + f.remotePort
                    + " closed after " + ((System.currentTimeMillis() - started) / 1000)
                    + "s, up=" + upBytes[0] + "B down=" + downBytes + "B");
            CLIENTS.remove(client);
            if (upstream != null) CLIENTS.remove(upstream);
            try { client.close(); } catch (Exception ignored) {}
            try { if (upstream != null) upstream.close(); } catch (Exception ignored) {}
            CONN_LIMIT.release();
        }
    }

    private static long pump(Socket from, Socket to) {
        long total = 0;
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            byte[] buf = new byte[32768]; int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n); out.flush(); total += n;
            }
        } catch (Exception ignored) {
        } finally {
            try { to.shutdownOutput(); } catch (Exception ignored) {}
        }
        return total;
    }

    // SOCKS5 CONNECT with domain name (remote DNS / MagicDNS) via local tailscaled proxy.
    private static Socket socksConnect(String host, int port) throws Exception {
        Socket s = new Socket("127.0.0.1", 1055);
        s.setSoTimeout(20000);
        OutputStream out = s.getOutputStream();
        InputStream in = s.getInputStream();
        out.write(new byte[]{5, 1, 0}); out.flush();
        byte[] hello = readN(in, 2);
        if (hello[0] != 5 || hello[1] != 0) throw new Exception("SOCKS5 auth rejected");
        byte[] hb = host.getBytes("UTF-8");
        if (hb.length > 255) throw new Exception("host too long");
        out.write(5); out.write(1); out.write(0); out.write(3);
        out.write(hb.length); out.write(hb);
        out.write((port >> 8) & 0xff); out.write(port & 0xff); out.flush();
        byte[] head = readN(in, 4);
        if (head[1] != 0) throw new Exception("SOCKS5 connect reply " + head[1]);
        int atyp = head[3];
        if (atyp == 1) readN(in, 4);
        else if (atyp == 3) { int len = in.read(); readN(in, len); }
        else if (atyp == 4) readN(in, 16);
        readN(in, 2);
        s.setSoTimeout(0);
        return s;
    }

    private static byte[] readN(InputStream in, int n) throws Exception {
        byte[] b = new byte[n]; int off = 0;
        while (off < n) {
            int r = in.read(b, off, n - off);
            if (r < 0) throw new Exception("SOCKS5 EOF");
            off += r;
        }
        return b;
    }
}
