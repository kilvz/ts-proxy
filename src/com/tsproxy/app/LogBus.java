package com.tsproxy.app;

import java.util.ArrayList;
import java.util.List;

public class LogBus {
    public interface Listener { void onLog(String all); }
    private static final StringBuilder BUF = new StringBuilder();
    private static final List<Listener> LISTENERS = new ArrayList<Listener>();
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

    public static synchronized void add(Listener l) { LISTENERS.add(l); l.onLog(BUF.toString()); }
    public static synchronized void remove(Listener l) { LISTENERS.remove(l); }

    public static String snapshot() {
        synchronized (LogBus.class) { return BUF.toString(); }
    }

    public static void log(String line) {
        final String all;
        String stamp = new java.text.SimpleDateFormat("HH:mm:ss",
                java.util.Locale.US).format(new java.util.Date());
        synchronized (LogBus.class) {
            BUF.append(stamp).append(' ').append(line).append('\n');
            if (BUF.length() > 20000) BUF.delete(0, BUF.length() - 20000);
            all = BUF.toString();
        }
        List<Listener> copy;
        synchronized (LogBus.class) { copy = new ArrayList<Listener>(LISTENERS); }
        for (Listener l : copy) l.onLog(all);
    }
}
