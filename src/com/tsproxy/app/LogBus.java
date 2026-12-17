package com.tsproxy.app;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * In-memory + on-disk log buffer shared by the activity and the service
 * (same process). The buffer is persisted to a file in the app-private
 * files dir so log lines survive process death / app updates, and the
 * UI renders only the tail (see snapshotTail) - rendering tens of KB in
 * a single TextView inside a ScrollView can exceed the max texture
 * size and draw completely blank on some devices.
 */
public class LogBus {
    public interface Listener { void onLog(String all); }
    private static final int MAX_CHARS = 30000;
    private static final StringBuilder BUF = new StringBuilder();
    private static final List<Listener> LISTENERS = new ArrayList<Listener>();
    private static File logFile = null;
    private static boolean loaded = false;
    public static volatile boolean running = false;
    public static volatile String status = "Stopped";
    public static volatile String loginUrl = "";
    public static volatile long loginUrlAt = 0;
    public static volatile String accountInfo = "Not logged in";
    public static volatile boolean enrolled = false;
    public static class Device {
        public String host = "", dns = "", ip = "", os = "";
        public boolean online = false;
    }
    public static volatile java.util.List<Device> devices =
        new java.util.ArrayList<Device>();

    /** Call from Activity/Service onCreate with <filesDir>/tsproxy.log. */
    public static void init(File file) {
        synchronized (LogBus.class) {
            if (file == null) return;
            logFile = file;
            if (loaded) return;
            loaded = true;
            try {
                if (file.exists()) {
                    FileInputStream in = new FileInputStream(file);
                    byte[] data = new byte[(int) Math.min(file.length(), MAX_CHARS)];
                    int off = 0, n;
                    // read only the tail if the file grew beyond the cap
                    long skip = file.length() - data.length;
                    if (skip > 0) in.skip(skip);
                    while (off < data.length && (n = in.read(data, off, data.length - off)) > 0)
                        off += n;
                    in.close();
                    String old = new String(data, 0, off, "UTF-8");
                    int nl = old.indexOf('\n');
                    if (skip > 0 && nl >= 0) old = old.substring(nl + 1);
                    // Keep any lines already logged this process before init.
                    String cur = BUF.toString();
                    BUF.setLength(0);
                    BUF.append(old);
                    if (BUF.length() > 0 && BUF.charAt(BUF.length() - 1) != '\n')
                        BUF.append('\n');
                    BUF.append(cur);
                    trimLocked();
                }
            } catch (Throwable ignored) {}
        }
    }

    private static void trimLocked() {
        if (BUF.length() > MAX_CHARS) {
            int cut = BUF.length() - MAX_CHARS;
            int nl = BUF.indexOf("\n", cut);
            BUF.delete(0, nl >= 0 ? nl + 1 : cut);
        }
    }

    private static void persistLocked(String appendedLine) {
        if (logFile == null) return;
        try {
            if (logFile.length() > MAX_CHARS * 2) {
                FileOutputStream out = new FileOutputStream(logFile, false);
                out.write(BUF.toString().getBytes("UTF-8"));
                out.close();
            } else {
                FileOutputStream out = new FileOutputStream(logFile, true);
                out.write(appendedLine.getBytes("UTF-8"));
                out.close();
            }
        } catch (Throwable ignored) {}
    }

    public static void add(Listener l) {
        String all;
        synchronized (LogBus.class) {
            if (!LISTENERS.contains(l)) LISTENERS.add(l);
            all = BUF.toString();
        }
        try { l.onLog(all); } catch (Throwable ignored) {}
    }
    public static synchronized void remove(Listener l) { LISTENERS.remove(l); }

    public static String snapshot() {
        synchronized (LogBus.class) { return BUF.toString(); }
    }

    /** Last maxLines lines - what the UI renders (bounded height). */
    public static String snapshotTail(int maxLines) {
        synchronized (LogBus.class) {
            String all = BUF.toString();
            // Hard char cap too: a few very long daemon lines must never
            // make the rendered text huge (v0.12 crash-on-open guard).
            if (all.length() > 6000) all = all.substring(all.length() - 6000);
            int lines = 0, idx = all.length();
            while (idx > 0 && lines <= maxLines) {
                idx = all.lastIndexOf('\n', idx - 1);
                lines++;
            }
            if (idx < 0) return all;
            return "... (earlier lines trimmed, showing last " + maxLines + ")\n"
                    + all.substring(idx + 1);
        }
    }

    public static int lineCount() {
        synchronized (LogBus.class) {
            int c = 0;
            for (int i = 0; i < BUF.length(); i++) if (BUF.charAt(i) == '\n') c++;
            return c;
        }
    }

    public static void clear() {
        synchronized (LogBus.class) {
            BUF.setLength(0);
            if (logFile != null) try { logFile.delete(); } catch (Throwable ignored) {}
        }
        log("[app] log cleared");
    }

    public static void log(String line) {
        final String all;
        String stamp = new java.text.SimpleDateFormat("HH:mm:ss",
                java.util.Locale.US).format(new java.util.Date());
        String entry = stamp + " " + line + "\n";
        synchronized (LogBus.class) {
            BUF.append(entry);
            trimLocked();
            persistLocked(entry);
            all = BUF.toString();
        }
        List<Listener> copy;
        synchronized (LogBus.class) { copy = new ArrayList<Listener>(LISTENERS); }
        for (Listener l : copy) { try { l.onLog(all); } catch (Throwable ignored) {} }
    }
}
