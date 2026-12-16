package com.kabukabu.colorkeys;

import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.SystemClock;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/**
 * Runs in the Shizuku shell process (uid 2000).
 *
 * Input handling is OBSERVE-ONLY: /dev/input nodes are opened read-only
 * and never grabbed (no EVIOCGRAB), and no overlay intercepts touches.
 * A normal tap on the navigation bar therefore reaches ColorOS exactly
 * as usual; we only notice when a finger stays still on the bar long
 * enough to count as a hold, and then fire the assigned action in
 * addition. The same applies to hardware keys: the system still sees
 * every press (power still toggles the screen, etc.).
 *
 * Circle to Search is triggered through the voiceinteraction service
 * (the public MiCTS route): showSessionFromSession with the omni
 * entry point bundle, flags 7 (assist + screenshot + gesture source).
 */
public class KeyService extends IKeyService.Stub {

    private static final int EV_SYN = 0, EV_KEY = 1, EV_ABS = 3;
    private static final int ABS_MT_SLOT = 0x2f;
    private static final int ABS_MT_POSITION_X = 0x35;
    private static final int ABS_MT_POSITION_Y = 0x36;
    private static final int ABS_MT_TRACKING_ID = 0x39;
    private static final int KEY_POWER = 116;

    private volatile boolean alive = true;
    private volatile IActionCallback callback;
    private volatile String learnTarget = null;

    // config (pushed from the app)
    private volatile int codeSnap = 735;
    private volatile int codeCamera = 212;
    private volatile int navHoldMs = 350;
    private volatile int longMs = 500;
    private volatile int doubleMs = 350;
    private volatile int cooldownMs = 0;
    private volatile JSONObject actions = new JSONObject();
    private final Map<String, Long> lastFiredAt = new HashMap<>();

    private final ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "ck-timer");
                t.setDaemon(true);
                return t;
            });

    private final ArrayDeque<String> diag = new ArrayDeque<>();
    private volatile String lastCts = "未実行";
    private volatile String devicesInfo = "未検出";
    private volatile long lastSnapInputAt = 0;

    public KeyService() {
        log("service start uid=" + android.os.Process.myUid());
        Thread t = new Thread(this::startReaders, "ck-init");
        t.setDaemon(true);
        t.start();
        Thread lt = new Thread(this::logcatSnapWatcher, "ck-logcat");
        lt.setDaemon(true);
        lt.start();
    }

    // ---------- AIDL ----------

    @Override public void configure(String json) {
        try {
            JSONObject o = new JSONObject(json);
            codeSnap = o.optInt("codeSnap", codeSnap);
            codeCamera = o.optInt("codeCamera", codeCamera);
            navHoldMs = o.optInt("navHoldMs", navHoldMs);
            longMs = o.optInt("longMs", longMs);
            doubleMs = o.optInt("doubleMs", doubleMs);
            cooldownMs = o.optInt("cooldownMs", cooldownMs);
            if (o.has("actions")) actions = o.getJSONObject("actions");
            log("configure snap=" + codeSnap + " camera=" + codeCamera
                    + " navHold=" + navHoldMs + "ms");
        } catch (Exception e) {
            log("configure error: " + e);
        }
    }

    @Override public String status() {
        StringBuilder sb = new StringBuilder();
        sb.append("shell uid=").append(android.os.Process.myUid()).append('\n');
        sb.append("devices:\n").append(devicesInfo).append('\n');
        sb.append("かこって検索: ").append(lastCts).append('\n');
        sb.append("--- recent ---\n");
        synchronized (diag) {
            for (String s : diag) sb.append(s).append('\n');
        }
        return sb.toString();
    }

    @Override public void setCallback(IActionCallback cb) { callback = cb; }

    @Override public void learn(String target) {
        learnTarget = target;
        log("learn armed: " + target + " (次のキー押下を記録)");
    }

    @Override public boolean triggerCts() { return fireCts(); }
    @Override public boolean triggerGemini() { return fireGemini(); }

    @Override public String shell(String cmd) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append('\n');
            }
            p.waitFor(5, TimeUnit.SECONDS);
            return sb.toString().trim();
        } catch (Exception e) {
            return "error: " + e;
        }
    }

    @Override public void destroy() {
        alive = false;
        timer.shutdownNow();
        log("service destroy");
        System.exit(0);
    }

    // ---------- diagnostics ----------

    private void log(String msg) {
        String ts = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date());
        synchronized (diag) {
            diag.addLast(ts + " " + msg);
            while (diag.size() > 60) diag.removeFirst();
        }
    }

    // ---------- device discovery / readers ----------

    private void startReaders() {
        StringBuilder info = new StringBuilder();
        int readers = 0;
        for (int i = 0; i < 32; i++) {
            File dev = new File("/dev/input/event" + i);
            if (!dev.exists()) continue;
            int[] absMax = queryAbsMax(dev.getPath());
            boolean isTouch = absMax[0] > 0 && absMax[1] > 0;
            info.append(dev.getPath());
            if (isTouch) info.append(" touch maxX=").append(absMax[0])
                    .append(" maxY=").append(absMax[1]);
            info.append('\n');
            final String path = dev.getPath();
            final int maxX = absMax[0], maxY = absMax[1];
            Thread t = new Thread(() -> readDevice(path, maxX, maxY), "ck-" + path);
            t.setDaemon(true);
            t.start();
            readers++;
        }
        devicesInfo = info.length() == 0 ? "入力デバイスなし" : info.toString().trim();
        log("readers=" + readers);
    }

    /** Parse `getevent -lp` for ABS_MT_POSITION_X/Y max values. */
    private int[] queryAbsMax(String path) {
        int maxX = 0, maxY = 0;
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"getevent", "-lp", path});
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.contains("ABS_MT_POSITION_X")) maxX = parseMax(line);
                    else if (line.contains("ABS_MT_POSITION_Y")) maxY = parseMax(line);
                }
            }
            p.waitFor(3, TimeUnit.SECONDS);
        } catch (Exception e) {
            log("getevent query failed " + path + ": " + e.getMessage());
        }
        return new int[]{maxX, maxY};
    }

    private int parseMax(String line) {
        int idx = line.indexOf("max ");
        if (idx < 0) return 0;
        String rest = line.substring(idx + 4).trim();
        int end = 0;
        while (end < rest.length() && Character.isDigit(rest.charAt(end))) end++;
        try { return Integer.parseInt(rest.substring(0, end)); }
        catch (Exception e) { return 0; }
    }

    private void readDevice(String path, int maxX, int maxY) {
        TouchState touch = (maxX > 0 && maxY > 0) ? new TouchState(maxX, maxY) : null;
        byte[] buf = new byte[24 * 64];
        try (FileInputStream in = new FileInputStream(path)) {
            log("reading " + path + (touch != null ? " (touch)" : ""));
            while (alive) {
                int n = in.read(buf);
                if (n <= 0) break;
                for (int o = 0; o + 24 <= n; o += 24) {
                    int type = u16(buf, o + 16);
                    int code = u16(buf, o + 18);
                    int value = s32(buf, o + 20);
                    if (type == EV_KEY) onKey(path, code, value);
                    else if (type == EV_ABS && touch != null) touch.onAbs(code, value);
                    else if (type == EV_SYN && touch != null) touch.onFrame();
                }
            }
        } catch (Exception e) {
            log("reader stopped " + path + ": " + e.getMessage());
        }
    }

    private static int u16(byte[] b, int o) {
        return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8);
    }

    private static int s32(byte[] b, int o) {
        return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8)
                | ((b[o + 2] & 0xff) << 16) | (b[o + 3] << 24);
    }

    // ---------- navigation-bar hold (observe only) ----------

    private final class TouchState {
        private final int maxX, maxY;
        private final int[] ids = new int[16];
        private final int[] xs = new int[16];
        private final int[] ys = new int[16];
        private int slot = 0;
        private long downAt = 0;
        private int startX = -1, startY = -1;
        private boolean fired = false;
        private boolean cancelled = false;
        private boolean onBar = false;
        private long lastTapUpAt = 0;

        TouchState(int maxX, int maxY) {
            this.maxX = maxX;
            this.maxY = maxY;
            java.util.Arrays.fill(ids, -1);
        }

        synchronized void onAbs(int code, int value) {
            switch (code) {
                case ABS_MT_SLOT:
                    if (value >= 0 && value < ids.length) slot = value;
                    break;
                case ABS_MT_TRACKING_ID:
                    ids[slot] = value;
                    if (value >= 0) {
                        if (fingerCount() == 1) {
                            downAt = SystemClock.elapsedRealtime();
                            startX = -1; startY = -1;
                            fired = false; cancelled = false; onBar = false;
                        } else {
                            cancelled = true; // second finger: not a nav hold
                        }
                    } else if (fingerCount() == 0) {
                        // Lifted. A plain tap has already passed through
                        // to ColorOS untouched; we only count short,
                        // still taps on the bar toward a double-tap.
                        long now = SystemClock.elapsedRealtime();
                        boolean tap = downAt != 0 && onBar && !fired && !cancelled
                                && now - downAt < 300;
                        downAt = 0;
                        if (tap) {
                            if (now - lastTapUpAt <= 450) {
                                lastTapUpAt = 0;
                                log("nav double tap fired");
                                fireTrigger("nav_double");
                            } else {
                                lastTapUpAt = now;
                            }
                        }
                    }
                    break;
                case ABS_MT_POSITION_X: xs[slot] = value; break;
                case ABS_MT_POSITION_Y: ys[slot] = value; break;
            }
        }

        private int fingerCount() {
            int n = 0;
            for (int id : ids) if (id >= 0) n++;
            return n;
        }

        synchronized void onFrame() {
            if (downAt == 0 || fired || cancelled) return;
            if (fingerCount() != 1) { cancelled = true; return; }
            int s = -1;
            for (int i = 0; i < ids.length; i++) if (ids[i] >= 0) { s = i; break; }
            if (s < 0) return;
            int x = xs[s], y = ys[s];
            if (startX < 0) {
                startX = x; startY = y;
                // Candidate only if the touch STARTS on the gesture bar:
                // bottom strip, away from the corners. Anything else is
                // ordinary navigation and we never touch it.
                onBar = y >= maxY * 0.96f
                        && x >= maxX * 0.20f && x <= maxX * 0.80f;
                if (!onBar) { cancelled = true; return; }
                final long myDown = downAt;
                timer.schedule(new Runnable() {
                    @Override public void run() {
                        synchronized (TouchState.this) {
                            if (downAt != myDown || fired || cancelled) return;
                            fired = true;
                        }
                        log("nav hold fired");
                        fireTrigger("nav_hold");
                    }
                }, navHoldMs, TimeUnit.MILLISECONDS);
                return;
            }
            // Moved = swipe (home / recents / app switch). Cancel so the
            // hold action never fights normal navigation gestures.
            if (Math.abs(x - startX) > maxX * 0.02f
                    || Math.abs(y - startY) > maxY * 0.01f) {
                cancelled = true;
            }
        }
    }

    // ---------- hardware keys ----------

    private static final class KeyState {
        long downAt = 0;
        long lastUpAt = 0;
        boolean longFired = false;
        int pendingToken = 0;
    }

    private final Map<Integer, KeyState> keyStates = new HashMap<>();

    private String prefixFor(int code) {
        if (code == KEY_POWER) return "power";
        if (code == codeSnap) return "snap";
        if (code == codeCamera) return "camera";
        return null;
    }

    private void onKey(String path, int code, int value) {
        if (value != 0 && value != 1) return; // ignore autorepeat (2)
        if (value == 1 && learnTarget != null) {
            String target = learnTarget;
            learnTarget = null;
            log("learned " + target + " code=" + code + " (" + path + ")");
            IActionCallback cb = callback;
            if (cb != null) {
                try { cb.onLearned(target, code); } catch (RemoteException ignored) {}
            }
            return;
        }
        String prefix = prefixFor(code);
        if (prefix == null) {
            if (value == 1) log("key down code=" + code + " (" + path + ")");
            return;
        }
        if ("snap".equals(prefix)) lastSnapInputAt = SystemClock.elapsedRealtime();
        long now = SystemClock.elapsedRealtime();
        KeyState st;
        synchronized (keyStates) {
            st = keyStates.computeIfAbsent(code, k -> new KeyState());
        }
        if (value == 1) {
            synchronized (st) {
                st.downAt = now;
                st.longFired = false;
            }
            final long myDown = now;
            timer.schedule(() -> {
                synchronized (st) {
                    if (st.downAt != myDown || st.longFired) return;
                    st.longFired = true;
                    st.pendingToken++; // cancel any pending single
                }
                fireTrigger(prefix + "_long");
            }, longMs, TimeUnit.MILLISECONDS);
        } else {
            boolean wasLong;
            synchronized (st) {
                wasLong = st.longFired;
                st.downAt = 0;
            }
            if (wasLong) return;
            boolean doubleAssigned = !"none".equals(actions.optString(prefix + "_double", "none"));
            synchronized (st) {
                if (doubleAssigned && st.pendingToken > 0
                        && now - st.lastUpAt <= doubleMs + 400) {
                    st.pendingToken = 0;
                    st.lastUpAt = now;
                    fireTrigger(prefix + "_double");
                    return;
                }
                st.lastUpAt = now;
                if (!doubleAssigned) {
                    fireTrigger(prefix + "_single");
                    return;
                }
                int token = ++st.pendingToken;
                timer.schedule(() -> {
                    synchronized (st) {
                        if (st.pendingToken != token) return;
                        st.pendingToken = 0;
                    }
                    fireTrigger(prefix + "_single");
                }, doubleMs, TimeUnit.MILLISECONDS);
            }
        }
    }

    /**
     * Fallback for the Snap Key: ColorOS logs KEYCODE_ACTION_BUTTON_CLICK
     * on every press (publicly documented by SnapKey Mapper). If the raw
     * input node already delivered the press, the log line is ignored.
     */
    private void logcatSnapWatcher() {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{
                    "logcat", "-v", "brief", "-T", "1",
                    "*:S", "KEYLOG_PhoneWindowManagerExtImpl:V"});
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream()))) {
                String line;
                while (alive && (line = r.readLine()) != null) {
                    if (!line.contains("KEYCODE_ACTION_BUTTON_CLICK")) continue;
                    if (line.contains("ACTION_DOWN")) {
                        if (SystemClock.elapsedRealtime() - lastSnapInputAt < 1000) continue;
                        log("snap via logcat (down)");
                        onKey("logcat", codeSnap, 1);
                    } else if (line.contains("ACTION_UP")) {
                        if (SystemClock.elapsedRealtime() - lastSnapInputAt < 1000) continue;
                        onKey("logcat", codeSnap, 0);
                    }
                }
            }
        } catch (Exception e) {
            log("logcat watcher stopped: " + e.getMessage());
        }
    }

    // ---------- trigger dispatch ----------

    private void fireTrigger(String triggerId) {
        String action = actions.optString(triggerId, "none");
        if ("none".equals(action)) return;
        if (cooldownMs > 0) {
            long now = SystemClock.elapsedRealtime();
            synchronized (lastFiredAt) {
                Long last = lastFiredAt.get(triggerId);
                if (last != null && now - last < cooldownMs) {
                    log("trigger " + triggerId + " suppressed (cooldown)");
                    return;
                }
                lastFiredAt.put(triggerId, now);
            }
        }
        log("trigger " + triggerId + " -> " + action);
        boolean handled = false;
        if ("cts".equals(action)) handled = fireCts();
        else if ("gemini".equals(action)) handled = fireGemini();
        IActionCallback cb = callback;
        if (cb != null) {
            try { cb.onTrigger(triggerId, handled); } catch (RemoteException ignored) {}
        } else if (!handled) {
            log("no app callback; action dropped: " + triggerId);
        }
    }

    // ---------- Circle to Search / Gemini (voiceinteraction) ----------

    private Object voiceService() throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder binder = (IBinder) sm.getMethod("getService", String.class)
                .invoke(null, "voiceinteraction");
        if (binder == null) throw new IllegalStateException("voiceinteraction binder null");
        Class<?> stub = Class.forName(
                "com.android.internal.app.IVoiceInteractionManagerService$Stub");
        return stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
    }

    private boolean showSession(Bundle args, int flags) {
        try {
            Object vims = voiceService();
            Method show = null;
            for (Method m : vims.getClass().getMethods()) {
                if (m.getName().equals("showSessionFromSession")) { show = m; break; }
            }
            if (show == null) {
                // Interface methods may not surface on the proxy class.
                Class<?> iface = Class.forName(
                        "com.android.internal.app.IVoiceInteractionManagerService");
                for (Method m : iface.getMethods()) {
                    if (m.getName().equals("showSessionFromSession")) { show = m; break; }
                }
            }
            if (show == null) throw new NoSuchMethodException("showSessionFromSession");
            Object r;
            if (show.getParameterCount() == 4) {
                r = show.invoke(vims, null, args, flags, "hyperOS_home");
                if (!Boolean.TRUE.equals(r)) {
                    r = show.invoke(vims, null, args, flags, null);
                }
            } else {
                r = show.invoke(vims, null, args, flags);
            }
            return Boolean.TRUE.equals(r);
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            lastCts = "失敗: " + cause;
            log("showSession failed: " + cause);
            return false;
        }
    }

    private boolean fireCts() {
        Bundle args = new Bundle();
        args.putLong("invocation_time_ms", SystemClock.elapsedRealtime());
        args.putInt("omni.entry_point", 1);
        args.putBoolean("micts_trigger", true);
        boolean ok = showSession(args, 7);
        lastCts = ok ? "成功 " + new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date())
                : lastCts;
        log("cts -> " + ok);
        return ok;
    }

    private boolean fireGemini() {
        Bundle args = new Bundle();
        args.putLong("invocation_time_ms", SystemClock.elapsedRealtime());
        args.putInt("invocation_type", 6); // power-button long press
        boolean ok = showSession(args, 3); // assist + screenshot
        log("gemini -> " + ok);
        return ok;
    }
}
