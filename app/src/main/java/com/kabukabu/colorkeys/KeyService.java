package com.kabukabu.colorkeys;

import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.Surface;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Runs in the Shizuku shell process (uid 2000).
 * Observe-only input handling, except the camera-control device which
 * may be EVIOCGRABbed (with uinput forwarding of the other keys on
 * that shared device) to suppress the stock Quick Button actions.
 */
public class KeyService extends IKeyService.Stub {

    private static final int EV_SYN = 0, EV_KEY = 1, EV_ABS = 3;
    private static final int ABS_MT_SLOT = 0x2f;
    private static final int ABS_MT_POSITION_X = 0x35;
    private static final int ABS_MT_POSITION_Y = 0x36;
    private static final int ABS_MT_TRACKING_ID = 0x39;
    private static final int KEY_VOLUMEDOWN = 114;
    private static final int KEY_VOLUMEUP = 115;
    private static final int KEY_POWER = 116;

    private volatile boolean alive = true;
    private volatile IActionCallback callback;
    private IBinder.DeathRecipient callbackDeath;
    private volatile String learnTarget = null;

    // display state pushed from WatchService
    private volatile int displayRotation = Surface.ROTATION_0;
    private volatile boolean screenInteractive = true;
    private volatile boolean pocketNear = false;
    private volatile long learnArmedAt = 0;

    // config (pushed from the app)
    private volatile int codeSnap = 735;
    private volatile int codeCamera = 722;
    private volatile int navHoldMs = 350;
    private volatile int longMs = 500;
    private volatile int doubleMs = 350;
    private volatile int cooldownMs = 0;
    private volatile boolean screenOffKeys = true;
    private volatile Set<String> excludedPkgs = Collections.emptySet();
    private volatile JSONObject actions = new JSONObject();
    private final Map<String, Long> lastFiredAt = new HashMap<>();

    // System double-press-power gesture (ColorOS/Android: camera or wallet).
    // While power_double is assigned here, that system gesture must not also
    // fire -- e.g. power_double=camera used to open the wallet on top of /
    // instead of the camera. We disable it via the AOSP secure settings and
    // restore the originals when unassigned or when this service stops.
    // Keys (GestureLauncherService):
    //   double_tap_power_button_gesture_enabled  1=on, 0=off
    //   double_tap_power_button_gesture          0=camera, 1=wallet
    //   camera_double_tap_power_gesture_disabled legacy disable flag
    private String powerGestureAppliedFor = null; // action, null = not applied
    private boolean powerGestureTargetChanged = false;
    private String origGestureEnabled = null;
    private String origGestureTarget = null;
    private String origCameraGestureDisabled = null;
    private String origLockscreenShowWallet = null;

    // Camera-control (Quick Button) original-action suppression.
    // There is no known settings key that disables the stock Quick
    // Button behaviour (double-press launches camera, press = shutter,
    // swipe = zoom; the only documented off switch is inside the
    // camera app's own settings). So when a camera_* trigger is
    // assigned, we EVIOCGRAB the input device that carries the button
    // code: the kernel then delivers its events only to us and the
    // system/camera app never sees them. Only done when that device
    // does not also carry power/volume/snap/touch, otherwise grabbing
    // would break those keys and we log why we skipped it.
    private static final int EVIOCGRAB = 0x40044590;
    // uinput ioctls (linux/uinput.h)
    private static final int UI_SET_EVBIT = 0x40045564;
    private static final int UI_SET_KEYBIT = 0x40045565;
    private static final int UI_DEV_CREATE = 0x5501;
    private static final int UI_DEV_DESTROY = 0x5502;
    private static final String FORWARD_DEVICE_NAME = "ColorKeysForward";
    // OPPO/OnePlus "Spruce" Quick Button synthesized codes
    // (sys_key_layout_config.xml): 720 light press, 721 hard press,
    // 722 short press, 723 long press, 724 double click, 725/726 swipe
    // up/down, 727 real-finger action, 728 start camera. The stock
    // shutter/zoom/camera-launch behaviour is driven by these, not by
    // 722 alone, so suppressing the stock actions means swallowing
    // the whole 720-728 range. Snap Key is 735 click / 736 single tap
    // / 737 long press / 738 start app.
    private static boolean isSpruceCode(int code) {
        return code >= 720 && code <= 728;
    }
    private static String spruceName(int code) {
        switch (code) {
            case 720: return "SPRUCE_PRESS_LIGHT";
            case 721: return "SPRUCE_PRESS_HARD";
            case 722: return "SPRUCE_PRESS_SHORT";
            case 723: return "SPRUCE_PRESS_LONG";
            case 724: return "SPRUCE_DOUBLE_CLICK";
            case 725: return "SPRUCE_SWIP_UP";
            case 726: return "SPRUCE_SWIP_DOWN";
            case 727: return "SPRUCE_REAL_FINGER_ACTION";
            case 728: return "SPRUCE_START_CAMERA";
            case 735: return "ACTION_BUTTON_CLICK";
            case 736: return "ACTION_BUTTON_SINGLE_TAP";
            case 737: return "ACTION_BUTTON_LONG_PRESS";
            case 738: return "ACTION_BUTTON_START_APP";
            default: return null;
        }
    }
    private final Map<String, FileDescriptor> deviceFds =
            new ConcurrentHashMap<>();
    private final Map<String, Set<Integer>> deviceKeyCodes =
            new ConcurrentHashMap<>();
    private final Map<String, String> deviceNames = new ConcurrentHashMap<>();
    private final Map<String, String> deviceBaseLines =
            new ConcurrentHashMap<>();
    private volatile String cameraGrabState = "未判定";
    private volatile boolean cameraGrabbed = false;
    private volatile String grabbedPath = null;
    private FileOutputStream uinputOut = null;
    private final Object uinputLock = new Object();

    private final ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "ck-timer");
                t.setDaemon(true);
                return t;
            });

    private final ExecutorService dispatcher =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "ck-fire");
                t.setDaemon(true);
                return t;
            });

    private final Map<String, Boolean> activeReaders = new ConcurrentHashMap<>();
    private final Map<String, Long> retryAfter = new ConcurrentHashMap<>();
    private final Map<String, String> deviceLines = new ConcurrentHashMap<>();
    private final Map<String, Boolean> openFailLogged = new ConcurrentHashMap<>();

    private final ArrayDeque<String> diag = new ArrayDeque<>();
    private volatile String lastCts = "未実行";
    private volatile String devicesInfo = "未検出";
    private volatile long lastSnapInputAt = 0;

    public KeyService() {
        log("service start uid=" + android.os.Process.myUid());
        Thread t = new Thread(this::scanLoop, "ck-scan");
        t.setDaemon(true);
        t.start();
        Thread lt = new Thread(this::logcatSnapWatcher, "ck-logcat");
        lt.setDaemon(true);
        lt.start();
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    // ---------- AIDL ----------

    @Override public void configure(String json) {
        try {
            JSONObject o = new JSONObject(json);
            codeSnap = clamp(o.optInt("codeSnap", codeSnap), 1, 0x2ff);
            codeCamera = clamp(o.optInt("codeCamera", codeCamera), 1, 0x2ff);
            navHoldMs = clamp(o.optInt("navHoldMs", navHoldMs), 200, 800);
            longMs = clamp(o.optInt("longMs", longMs), 300, 1000);
            doubleMs = clamp(o.optInt("doubleMs", doubleMs), 200, 600);
            cooldownMs = clamp(o.optInt("cooldownMs", cooldownMs), 0, 1500);
            screenOffKeys = o.optBoolean("screenOffKeys", screenOffKeys);
            if (o.has("excludedPkgs")) {
                JSONArray arr = o.getJSONArray("excludedPkgs");
                Set<String> set = new HashSet<>();
                for (int i = 0; i < arr.length(); i++) {
                    String p = arr.optString(i, "");
                    if (!p.isEmpty()) set.add(p);
                }
                excludedPkgs = Collections.unmodifiableSet(set);
            }
            if (o.has("actions")) actions = o.getJSONObject("actions");
            syncPowerDoubleGesture();
            syncCameraGrab();
            log("configure snap=" + codeSnap + " camera=" + codeCamera
                    + " navHold=" + navHoldMs + "ms excluded=" + excludedPkgs.size());
        } catch (Exception e) {
            log("configure error: " + e);
        }
    }

    @Override public void setDisplayState(int rotation, boolean screenOn, boolean near) {
        boolean wasOn = screenInteractive;
        displayRotation = rotation;
        screenInteractive = screenOn;
        pocketNear = near;
        // The camera-button grab is released while the screen is off
        // (physical power key stays direct for wake-up; the stock
        // screen-off double-click launching the camera is harmless
        // when camera_single also opens the camera) and re-acquired
        // when the screen comes back on.
        if (wasOn != screenOn) {
            try { syncCameraGrab(); } catch (Exception ignored) {}
        }
    }

    @Override public String status() {
        StringBuilder sb = new StringBuilder();
        sb.append("shell uid=").append(android.os.Process.myUid()).append('\n');
        sb.append("display: rot=").append(displayRotation)
          .append(" screenOn=").append(screenInteractive).append('\n');
        sb.append("devices:\n").append(devicesInfo).append('\n');
        sb.append("かこって検索: ").append(lastCts).append('\n');
        sb.append("codes: snap=").append(codeSnap)
          .append(" camera=").append(codeCamera).append('\n');
        sb.append("power_double system gesture: ")
          .append(powerGestureAppliedFor == null
                  ? "not suppressed"
                  : "suppressed for action=" + powerGestureAppliedFor)
          .append(" enabled=")
          .append(getSecure("double_tap_power_button_gesture_enabled"))
          .append(" target=")
          .append(getSecure("double_tap_power_button_gesture"))
          .append('\n');
        sb.append("camera button grab: ").append(cameraGrabState).append('\n');
        sb.append("lockscreen_show_wallet=")
          .append(getSecure("lockscreen_show_wallet")).append('\n');
        sb.append("--- related settings keys ---\n")
          .append(relatedSettingsKeys()).append('\n');
        sb.append("--- recent ---\n");
        synchronized (diag) {
            for (String s : diag) sb.append(s).append('\n');
        }
        return sb.toString();
    }

    @Override public synchronized void setCallback(IActionCallback cb) {
        IActionCallback old = callback;
        if (old != null && callbackDeath != null) {
            try { old.asBinder().unlinkToDeath(callbackDeath, 0); } catch (Exception ignored) {}
        }
        callbackDeath = null;
        callback = cb;
        if (cb == null) return;
        IBinder.DeathRecipient dr = () -> {
            synchronized (KeyService.this) {
                if (callback == cb) { callback = null; callbackDeath = null; }
            }
            log("app callback died");
        };
        try {
            cb.asBinder().linkToDeath(dr, 0);
            callbackDeath = dr;
        } catch (RemoteException e) {
            callback = null;
        }
    }

    @Override public void learn(String target) {
        learnTarget = target;
        learnArmedAt = SystemClock.elapsedRealtime();
        log("learn armed: " + target + " (次のキー押下を記録)");
    }

    @Override public boolean triggerCts() { return fireCts(); }
    @Override public boolean triggerGemini() { return fireGemini(); }

    @Override public String shell(String cmd) {
        Process p = null;
        try {
            p = new ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            final Process proc = p;
            Thread reader = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(proc.getInputStream()))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        synchronized (sb) { sb.append(line).append('\n'); }
                    }
                } catch (Exception ignored) {}
            });
            reader.setDaemon(true);
            reader.start();
            if (!p.waitFor(3, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                log("shell timeout: " + cmd);
            }
            reader.join(500);
            synchronized (sb) { return sb.toString().trim(); }
        } catch (Exception e) {
            return "error: " + e;
        } finally {
            if (p != null) p.destroy();
        }
    }

    @Override public void destroy() {
        synchronized (this) { releaseCameraGrabLocked(); }
        cameraGrabbed = false;
        restorePowerDoubleGesture();
        alive = false;
        timer.shutdownNow();
        dispatcher.shutdownNow();
        log("service destroy");
        System.exit(0);
    }

    /** Dump settings keys that might govern the stock Quick Button /
     *  double-press-power behaviour, so an unknown ColorOS key can be
     *  identified from a diagnostics paste instead of guessed. */
    private String relatedSettingsKeys() {
        StringBuilder sb = new StringBuilder();
        for (String ns : new String[]{"secure", "system", "global"}) {
            String out = shell("settings list " + ns
                    + " | grep -iE 'quick|snap|double_tap_power|wallet"
                    + "|power.*gesture|gesture.*power|camera.*button"
                    + "|button.*camera|double.*power|power.*double"
                    + "|double_click|click_power|power_key|quick_service"
                    + "|pay|nfc|shortcut|spruce'"
                    + " | head -n 60");
            if (out != null && !out.trim().isEmpty()) {
                sb.append('[').append(ns).append("]\n")
                  .append(out.trim()).append('\n');
            }
        }
        return sb.length() == 0 ? "(none)" : sb.toString().trim();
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

    private void scanLoop() {
        boolean first = true;
        int tick = 0;
        while (alive) {
            int started = scanDevices();
            if (first) { log("readers=" + started); first = false; }
            // ~30s watchdog: ColorOS sometimes rewrites gesture
            // settings back; re-apply suppression if it drifted.
            if (++tick % 10 == 0) {
                try { syncPowerDoubleGesture(); } catch (Exception ignored) {}
                try { syncCameraGrab(); } catch (Exception ignored) {}
            }
            try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
        }
    }

    private int scanDevices() {
        int started = 0;
        long now = SystemClock.elapsedRealtime();
        for (int i = 0; i < 64; i++) {
            final String path = "/dev/input/event" + i;
            if (!new File(path).exists()) continue;
            Long retry = retryAfter.get(path);
            if (retry != null && now < retry) continue;
            if (activeReaders.putIfAbsent(path, Boolean.TRUE) != null) continue;
            Thread t = new Thread(() -> readDevice(path), "ck-" + path);
            t.setDaemon(true);
            t.start();
            started++;
        }
        return started;
    }

    private void updateDevicesInfo() {
        StringBuilder info = new StringBuilder();
        for (int i = 0; i < 64; i++) {
            String line = deviceLines.get("/dev/input/event" + i);
            if (line != null) info.append(line).append('\n');
        }
        devicesInfo = info.length() == 0 ? "入力デバイスなし" : info.toString().trim();
    }

    private int[] queryAbsMax(String path) {
        int maxX = 0, maxY = 0;
        Set<Integer> keys = new HashSet<>();
        Process p = null;
        try {
            p = new ProcessBuilder("getevent", "-lp", path).redirectErrorStream(true).start();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream()))) {
                String line;
                boolean inKeys = false;
                while ((line = r.readLine()) != null) {
                    String trimmed = line.trim();
                    if (trimmed.startsWith("name:")) {
                        int q1 = trimmed.indexOf('"');
                        int q2 = trimmed.lastIndexOf('"');
                        if (q1 >= 0 && q2 > q1) {
                            deviceNames.put(path,
                                    trimmed.substring(q1 + 1, q2));
                        }
                    }
                    if (line.contains("ABS_MT_POSITION_X")) maxX = parseMax(line);
                    else if (line.contains("ABS_MT_POSITION_Y")) maxY = parseMax(line);
                    if (line.contains("KEY (0001):")) {
                        inKeys = true;
                        parseKeyTokens(line.substring(
                                line.indexOf(':') + 1), keys);
                    } else if (inKeys) {
                        String t = line.trim();
                        // Continuation lines are bare code tokens;
                        // a new event-type header ends the KEY list.
                        if (t.contains("(") || t.startsWith("input props")
                                || t.startsWith("ABS") || t.isEmpty()) {
                            inKeys = false;
                        } else {
                            parseKeyTokens(t, keys);
                        }
                    }
                }
            }
            p.waitFor(3, TimeUnit.SECONDS);
        } catch (Exception e) {
            log("getevent query failed " + path + ": " + e.getMessage());
        } finally {
            if (p != null) p.destroy();
        }
        // Keep any codes observed live before this (re)query.
        Set<Integer> prev = deviceKeyCodes.get(path);
        if (prev != null) keys.addAll(prev);
        deviceKeyCodes.put(path,
                Collections.synchronizedSet(new HashSet<>(keys)));
        return new int[]{maxX, maxY};
    }

    private void parseKeyTokens(String text, Set<Integer> out) {
        for (String tok : text.trim().split("\\s+")) {
            if (tok.isEmpty()) continue;
            switch (tok) {
                case "KEY_POWER": out.add(KEY_POWER); break;
                case "KEY_VOLUMEUP": out.add(KEY_VOLUMEUP); break;
                case "KEY_VOLUMEDOWN": out.add(KEY_VOLUMEDOWN); break;
                case "KEY_HOME": out.add(102); break;
                case "KEY_BACK": out.add(158); break;
                case "KEY_MENU": out.add(139); break;
                case "KEY_CAMERA": out.add(212); break;
                default:
                    // getevent prints kernel labels, not numbers, for
                    // most codes. The Spruce/Snap codes 720-738 are
                    // BTN_TRIGGER_HAPPY17..35 (0x2c0 + n - 1); dropping
                    // named tokens was why 722/735 never appeared in
                    // the keys list and the grab target was not found.
                    if (tok.startsWith("BTN_TRIGGER_HAPPY")) {
                        try {
                            int n = Integer.parseInt(
                                    tok.substring("BTN_TRIGGER_HAPPY".length()));
                            out.add(0x2c0 + n - 1);
                        } catch (Exception ignored) {}
                    } else if (tok.startsWith("KEY_F")) {
                        try {
                            int n = Integer.parseInt(tok.substring(5));
                            if (n >= 1 && n <= 10) out.add(58 + n);
                            else if (n == 11) out.add(87);
                            else if (n == 12) out.add(88);
                            else if (n >= 13 && n <= 24) out.add(170 + n);
                        } catch (Exception ignored) {}
                    } else if (tok.matches("[0-9a-fA-F]{4}")) {
                        try { out.add(Integer.parseInt(tok, 16)); }
                        catch (Exception ignored) {}
                    }
                    break;
            }
        }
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

    private void readDevice(String path) {
        boolean opened = false;
        long openedAt = 0;
        try {
            int[] absMax = queryAbsMax(path);
            int maxX = absMax[0], maxY = absMax[1];
            if (FORWARD_DEVICE_NAME.equals(deviceNames.get(path))) {
                // Our own uinput forwarding device: reading it would
                // re-trigger on every forwarded power/volume press.
                deviceLines.put(path, path + " (" + FORWARD_DEVICE_NAME
                        + " 転送デバイス・読まない)");
                updateDevicesInfo();
                return;
            }
            TouchState touch = (maxX > 0 && maxY > 0) ? new TouchState(maxX, maxY) : null;
            byte[] buf = new byte[24 * 64];
            try (FileInputStream in = new FileInputStream(path)) {
                opened = true;
                deviceFds.put(path, in.getFD());
                openedAt = SystemClock.elapsedRealtime();
                openFailLogged.remove(path);
                String base = (touch != null
                        ? path + " touch maxX=" + maxX + " maxY=" + maxY
                        : path)
                        + (deviceNames.get(path) == null ? ""
                                : " name=\"" + deviceNames.get(path) + "\"");
                deviceBaseLines.put(path, base);
                refreshDeviceLine(path);
                log("reading " + path + (touch != null ? " (touch)" : ""));
                syncCameraGrab();
                while (alive) {
                    int n = in.read(buf);
                    if (n <= 0) break;
                    for (int o = 0; o + 24 <= n; o += 24) {
                        int type = u16(buf, o + 16);
                        int code = u16(buf, o + 18);
                        int value = s32(buf, o + 20);
                        maybeForward(path, buf, o, type, code);
                        if (type == EV_KEY) onKey(path, code, value, touch != null);
                        else if (type == EV_ABS && touch != null) touch.onAbs(code, value);
                        else if (type == EV_SYN && touch != null) touch.onFrame();
                    }
                }
            }
        } catch (Exception e) {
            if (opened || openFailLogged.putIfAbsent(path, Boolean.TRUE) == null) {
                log("reader stopped " + path + ": " + e.getMessage());
            }
        } finally {
            long now = SystemClock.elapsedRealtime();
            long delay = !opened ? 60000 : (now - openedAt > 10000 ? 1000 : 30000);
            retryAfter.put(path, now + delay);
            deviceFds.remove(path);
            if (path.equals(grabbedPath)) {
                synchronized (this) { releaseCameraGrabLocked(); }
            }
            deviceLines.remove(path);
            deviceBaseLines.remove(path);
            updateDevicesInfo();
            activeReaders.remove(path);
        }
    }

    private void refreshDeviceLine(String path) {
        String base = deviceBaseLines.get(path);
        if (base == null) return;
        Set<Integer> kc = deviceKeyCodes.get(path);
        String keys = "";
        if (kc != null && !kc.isEmpty()) {
            java.util.List<Integer> sorted = new java.util.ArrayList<>(kc);
            Collections.sort(sorted);
            keys = " keys=" + sorted;
        }
        deviceLines.put(path, base + keys);
        updateDevicesInfo();
    }

    /** While the camera device is grabbed, re-inject every event that
     *  is not a Spruce Quick Button code through the uinput device so
     *  power/volume/home/Snap on the same node keep working. Spruce
     *  codes are swallowed: that is what stops the stock shutter /
     *  zoom / double-click camera launch. */
    private void maybeForward(String path, byte[] buf, int off,
            int type, int code) {
        if (!cameraGrabbed || !path.equals(grabbedPath)) return;
        if (type == EV_KEY && isSpruceCode(code)) return;
        FileOutputStream out = uinputOut;
        if (out == null) return;
        byte[] ev = new byte[24];
        System.arraycopy(buf, off, ev, 0, 24);
        // Zero the timeval; the kernel stamps it on injection.
        java.util.Arrays.fill(ev, 0, 16, (byte) 0);
        synchronized (uinputLock) {
            try {
                out.write(ev);
                out.flush();
            } catch (Exception e) {
                log("uinput forward failed: " + e.getMessage());
            }
        }
    }

    private static int u16(byte[] b, int o) {
        return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8);
    }

    private static int s32(byte[] b, int o) {
        return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8)
                | ((b[o + 2] & 0xff) << 16) | (b[o + 3] << 24);
    }

    // ---------- navigation-bar hold & double-tap (orientation-aware) ----------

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

        private boolean isPointOnGestureBar(int x, int y, int rot) {
            switch (rot) {
                case Surface.ROTATION_90:
                    // Landscape (top on left): physical bottom edge is raw maxX
                    return x >= maxX * 0.91f && y >= maxY * 0.20f && y <= maxY * 0.80f;
                case Surface.ROTATION_270:
                    // Landscape (top on right): physical bottom edge is raw x=0
                    return x <= maxX * 0.09f && y >= maxY * 0.20f && y <= maxY * 0.80f;
                case Surface.ROTATION_180:
                    return y <= maxY * 0.04f && x >= maxX * 0.20f && x <= maxX * 0.80f;
                case Surface.ROTATION_0:
                default:
                    return y >= maxY * 0.96f && x >= maxX * 0.20f && x <= maxX * 0.80f;
            }
        }

        synchronized void onAbs(int code, int value) {
            switch (code) {
                case ABS_MT_SLOT:
                    if (value >= 0 && value < ids.length) slot = value;
                    break;
                case ABS_MT_TRACKING_ID:
                    ids[slot] = value;
                    if (value >= 0) {
                        if (!screenInteractive) {
                            downAt = 0;
                            cancelled = true;
                            return;
                        }
                        if (fingerCount() == 1) {
                            downAt = SystemClock.elapsedRealtime();
                            startX = -1; startY = -1;
                            fired = false; cancelled = false; onBar = false;
                        } else {
                            cancelled = true;
                        }
                    } else if (fingerCount() == 0) {
                        long now = SystemClock.elapsedRealtime();
                        long maxTapMs = 350L;
                        boolean tap = downAt != 0 && onBar && !fired && !cancelled
                                && (now - downAt) < maxTapMs;
                        downAt = 0;
                        if (tap && assigned("nav_double")) {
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
            if (!screenInteractive || fingerCount() != 1) { cancelled = true; return; }
            int s = -1;
            for (int i = 0; i < ids.length; i++) if (ids[i] >= 0) { s = i; break; }
            if (s < 0) return;
            int x = xs[s], y = ys[s];
            int rot = displayRotation;
            if (startX < 0) {
                startX = x; startY = y;
                onBar = isPointOnGestureBar(x, y, rot);
                if (!onBar || !assigned("nav_hold")) {
                    if (!onBar) cancelled = true;
                    return;
                }
                final long myDown = downAt;
                timer.schedule(() -> {
                    synchronized (TouchState.this) {
                        if (downAt != myDown || fired || cancelled || !screenInteractive) return;
                        fired = true;
                    }
                    log("nav hold fired (rot=" + rot + ")");
                    fireTrigger("nav_hold");
                }, navHoldMs, TimeUnit.MILLISECONDS);
                return;
            }
            float tolX = maxX * 0.025f;
            float tolY = maxY * 0.012f;
            if (Math.abs(x - startX) > tolX || Math.abs(y - startY) > tolY) {
                cancelled = true;
            }
        }
    }

    // ---------- camera-button exclusive grab ----------

    private boolean cameraTriggerAssigned() {
        return assigned("camera_single") || assigned("camera_double")
                || assigned("camera_long");
    }

    private synchronized void syncCameraGrab() {
        boolean want = cameraTriggerAssigned() && screenInteractive;
        // Find the device carrying the camera code. On the target
        // device this is the same node as power/volume/home/Snap
        // (event8 keys=[102,114,115,116,720..728,735..]), so a plain
        // grab would kill those keys: we grab only together with a
        // uinput forwarding device that re-injects everything except
        // the Spruce codes. If uinput cannot be created we do not
        // grab at all (power/volume must never be sacrificed).
        String candidate = null;
        Set<Integer> candidateKeys = null;
        for (Map.Entry<String, FileDescriptor> e : deviceFds.entrySet()) {
            Set<Integer> kc = deviceKeyCodes.get(e.getKey());
            if (kc != null && kc.contains(codeCamera)) {
                candidate = e.getKey();
                candidateKeys = kc;
                break;
            }
        }
        if (!want) {
            if (cameraGrabbed) {
                releaseCameraGrabLocked();
                log("camera button grab released ("
                        + (screenInteractive ? "unassigned" : "screen off")
                        + ")");
            }
            cameraGrabState = cameraTriggerAssigned()
                    ? "画面OFF中は解放（画面ONで排他取得）"
                    : "未取得（カメラトリガー未割当）";
            return;
        }
        if (candidate == null) {
            cameraGrabState = "対象デバイス未検出（code=" + codeCamera
                    + "、ボタン押下の観測待ち）";
            return;
        }
        if (cameraGrabbed && candidate.equals(grabbedPath)) {
            cameraGrabState = "排他取得中 " + candidate
                    + (uinputOut != null ? "（他キーはuinput転送、"
                            + "Spruce 720-728は遮断）" : "")
                    + " keys=" + sortedKeys(candidateKeys);
            return;
        }
        if (cameraGrabbed) releaseCameraGrabLocked();
        boolean shared = candidateKeys.contains(KEY_POWER)
                || candidateKeys.contains(KEY_VOLUMEUP)
                || candidateKeys.contains(KEY_VOLUMEDOWN)
                || candidateKeys.contains(codeSnap)
                || candidateKeys.contains(102);
        if (shared) {
            String err = createForwardDevice(candidateKeys);
            if (err != null) {
                cameraGrabState = "不可: " + candidate
                        + " は電源/音量等と共用で、uinput転送デバイスを"
                        + "作れなかった: " + err
                        + "（カメラアプリの設定でクイックボタンをOFFにして）";
                log("camera grab skipped (shared, no uinput): " + err);
                return;
            }
        }
        String err = ioctlInt(deviceFds.get(candidate), EVIOCGRAB, 1);
        if (err == null) {
            cameraGrabbed = true;
            grabbedPath = candidate;
            cameraGrabState = "排他取得中 " + candidate
                    + (shared ? "（他キーはuinput転送、"
                            + "Spruce 720-728は遮断）" : "")
                    + " keys=" + sortedKeys(candidateKeys);
            log("camera button grabbed " + candidate
                    + (shared ? " with uinput forwarding" : ""));
        } else {
            destroyForwardDevice();
            cameraGrabState = "失敗 " + candidate + ": " + err;
            log("camera grab failed " + candidate + ": " + err);
        }
    }

    private String sortedKeys(Set<Integer> kc) {
        if (kc == null) return "[]";
        java.util.List<Integer> sorted = new java.util.ArrayList<>(kc);
        Collections.sort(sorted);
        return sorted.toString();
    }

    /** Caller must hold this object's monitor (syncCameraGrab /
     *  destroy / reader teardown). */
    private void releaseCameraGrabLocked() {
        if (grabbedPath != null) {
            FileDescriptor fd = deviceFds.get(grabbedPath);
            if (fd != null) ioctlInt(fd, EVIOCGRAB, 0);
        }
        grabbedPath = null;
        cameraGrabbed = false;
        destroyForwardDevice();
    }

    /** Create the uinput device used to re-inject non-Spruce keys
     *  from the grabbed node. Returns null on success, else the
     *  error (caller must not grab in that case). */
    private String createForwardDevice(Set<Integer> keys) {
        destroyForwardDevice();
        FileOutputStream out = null;
        try {
            out = new FileOutputStream("/dev/uinput");
            FileDescriptor fd = out.getFD();
            String err = ioctlInt(fd, UI_SET_EVBIT, EV_SYN);
            if (err == null) err = ioctlInt(fd, UI_SET_EVBIT, EV_KEY);
            if (err != null) throw new IllegalStateException(err);
            Set<Integer> forward = new HashSet<>(keys);
            forward.add(KEY_POWER);
            forward.add(KEY_VOLUMEUP);
            forward.add(KEY_VOLUMEDOWN);
            forward.add(102);
            forward.add(212);
            for (int c = 735; c <= 738; c++) forward.add(c);
            for (int code : forward) {
                if (isSpruceCode(code)) continue;
                ioctlInt(fd, UI_SET_KEYBIT, code);
            }
            // struct uinput_user_dev: name[80], input_id(4x u16),
            // ff_effects_max(u32), absmax/min/fuzz/flat[64] each.
            byte[] dev = new byte[80 + 8 + 4 + 64 * 4 * 4];
            byte[] name = FORWARD_DEVICE_NAME.getBytes("UTF-8");
            System.arraycopy(name, 0, dev, 0,
                    Math.min(name.length, 79));
            dev[80] = 0x03; // BUS_USB
            dev[82] = 0x34; dev[83] = 0x12; // vendor 0x1234
            dev[84] = 0x78; dev[85] = 0x56; // product 0x5678
            dev[86] = 0x01; // version 1
            out.write(dev);
            out.flush();
            err = ioctlInt(fd, UI_DEV_CREATE, 0);
            if (err != null) throw new IllegalStateException(err);
            uinputOut = out;
            log("uinput forwarding device created");
            return null;
        } catch (Exception e) {
            if (out != null) {
                try { out.close(); } catch (Exception ignored) {}
            }
            Throwable c = e.getCause() != null ? e.getCause() : e;
            return String.valueOf(c);
        }
    }

    private void destroyForwardDevice() {
        FileOutputStream out = uinputOut;
        uinputOut = null;
        if (out == null) return;
        try { ioctlInt(out.getFD(), UI_DEV_DESTROY, 0); }
        catch (Exception ignored) {}
        try { out.close(); } catch (Exception ignored) {}
    }

    /** ioctl(fd, req, int) via libcore hidden API (shell uid can
     *  reflect it). Returns null on success. */
    private String ioctlInt(FileDescriptor fd, int req, int arg) {
        if (fd == null) return "fd null";
        try {
            Class<?> libcore = Class.forName("libcore.io.Libcore");
            Object os = libcore.getField("os").get(null);
            Method m = os.getClass().getMethod("ioctlInt",
                    FileDescriptor.class, int.class, int.class);
            m.invoke(os, fd, req, arg);
            return null;
        } catch (Exception e) {
            Throwable c = e.getCause() != null ? e.getCause() : e;
            return String.valueOf(c);
        }
    }

    // ---------- hardware keys ----------

    private static final class KeyState {
        long downAt = 0;
        long lastUpAt = 0;
        boolean longFired = false;
        boolean singlePending = false;
        boolean secondPress = false;
        boolean doubleFired = false;
        int token = 0;
    }

    private final Map<Integer, KeyState> keyStates = new HashMap<>();

    private String prefixFor(int code) {
        if (code == KEY_POWER) return "power";
        if (code == KEY_VOLUMEUP) return "vol_up";
        if (code == KEY_VOLUMEDOWN) return "vol_down";
        if (code == codeSnap) return "snap";
        if (code == codeCamera) return "camera";
        return null;
    }

    private boolean assigned(String triggerId) {
        return !"none".equals(actions.optString(triggerId, "none"));
    }

    private void onKey(String path, int code, int value, boolean fromTouch) {
        if (value != 0 && value != 1) return;
        boolean touchKey = fromTouch || (code >= 0x140 && code <= 0x14f);
        if (value == 1 && !touchKey && !"logcat".equals(path)) {
            // Learn the device -> codes mapping from live presses too,
            // so grab detection works even if getevent parsing misses
            // a label on some build.
            Set<Integer> kc = deviceKeyCodes.get(path);
            if (kc != null && kc.add(code)) {
                refreshDeviceLine(path);
                if (code == codeCamera) syncCameraGrab();
            }
            String name = spruceName(code);
            if (name != null) {
                log("key down code=" + code + " " + name
                        + " (" + path + ")");
            }
        }
        if (value == 1 && learnTarget != null && !touchKey) {
            if (SystemClock.elapsedRealtime() - learnArmedAt > 30000) {
                learnTarget = null;
                log("learn expired");
            } else if (("snap".equals(learnTarget) && isSpruceCode(code))
                    || ("camera".equals(learnTarget)
                            && code >= 735 && code <= 738)) {
                // Wrong button pressed during learning (e.g. camera
                // 722 while learning Snap): keep waiting instead of
                // consuming the learn slot with the other button.
                log("learn ignored " + code + " " + spruceName(code)
                        + " for " + learnTarget + " (別のボタン)");
            } else {
            String target = learnTarget;
            learnTarget = null;
            log("learned " + target + " code=" + code + " (" + path + ")");
            IActionCallback cb = callback;
            if (cb != null) {
                try { cb.onLearned(target, code); } catch (RemoteException ignored) {}
            }
            return;
            }
        }
        String prefix = prefixFor(code);
        if (prefix == null) {
            if (value == 1 && !touchKey) log("key down code=" + code + " (" + path + ")");
            return;
        }
        // Only record raw /dev/input timestamp so logcat ACTION_UP isn't dropped
        if ("snap".equals(prefix) && !"logcat".equals(path)) {
            lastSnapInputAt = SystemClock.elapsedRealtime();
        }
        long now = SystemClock.elapsedRealtime();
        KeyState st;
        synchronized (keyStates) {
            st = keyStates.computeIfAbsent(code, k -> new KeyState());
        }
        if (value == 1) {
            boolean firePowerDoubleNow = false;
            synchronized (st) {
                st.downAt = now;
                st.longFired = false;
                st.doubleFired = false;
                if (st.singlePending && now - st.lastUpAt <= doubleMs) {
                    st.singlePending = false;
                    st.token++;
                    st.secondPress = true;
                    // Power double-press races the system wallet/camera
                    // gesture, which fires on the second press itself.
                    // Firing on DOWN (not UP) plus handling the camera
                    // launch in this shell process is what keeps the
                    // wallet from flashing in front first.
                    if ("power".equals(prefix)
                            && assigned("power_double")) {
                        st.doubleFired = true;
                        firePowerDoubleNow = true;
                    }
                } else {
                    st.secondPress = false;
                }
            }
            if (firePowerDoubleNow) fireTrigger("power_double");
            final long myDown = now;
            timer.schedule(() -> {
                boolean firstTapToo;
                synchronized (st) {
                    if (st.downAt != myDown || st.longFired) return;
                    if (!assigned(prefix + "_long")) return;
                    st.longFired = true;
                    firstTapToo = st.secondPress && !st.doubleFired;
                    st.secondPress = false;
                }
                if (firstTapToo && assigned(prefix + "_single")) {
                    fireTrigger(prefix + "_single");
                }
                fireTrigger(prefix + "_long");
            }, longMs, TimeUnit.MILLISECONDS);
        } else {
            String fire = null;
            synchronized (st) {
                if (st.downAt == 0) return;
                boolean wasLong = st.longFired;
                boolean wasDouble = st.doubleFired;
                st.doubleFired = false;
                st.downAt = 0;
                if (wasLong || wasDouble) return;
                if (st.secondPress) {
                    st.secondPress = false;
                    if (assigned(prefix + "_double")) fire = prefix + "_double";
                } else if (!assigned(prefix + "_double")) {
                    if (assigned(prefix + "_single")) fire = prefix + "_single";
                } else {
                    st.singlePending = true;
                    st.lastUpAt = now;
                    final int token = ++st.token;
                    timer.schedule(() -> {
                        synchronized (st) {
                            if (st.token != token || !st.singlePending) return;
                            st.singlePending = false;
                        }
                        if (assigned(prefix + "_single")) {
                            fireTrigger(prefix + "_single");
                        }
                    }, doubleMs, TimeUnit.MILLISECONDS);
                }
            }
            if (fire != null) fireTrigger(fire);
        }
    }

    private void logcatSnapWatcher() {
        boolean failLogged = false;
        while (alive) {
            Process p = null;
            try {
                long nowMs = System.currentTimeMillis();
                String since = String.format(Locale.US, "%d.%03d", nowMs / 1000, nowMs % 1000);
                p = new ProcessBuilder("logcat", "-v", "brief", "-T", since,
                        "*:S", "KEYLOG_PhoneWindowManagerExtImpl:V")
                        .redirectErrorStream(true).start();
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(p.getInputStream()))) {
                    String line;
                    while (alive && (line = r.readLine()) != null) {
                        if (!line.contains("KEYCODE_ACTION_BUTTON_CLICK")) continue;
                        if (SystemClock.elapsedRealtime() - lastSnapInputAt < 1000) continue;
                        if (line.contains("ACTION_DOWN")) {
                            log("snap via logcat (down)");
                            onKey("logcat", codeSnap, 1, false);
                        } else if (line.contains("ACTION_UP")) {
                            log("snap via logcat (up)");
                            onKey("logcat", codeSnap, 0, false);
                        }
                    }
                }
            } catch (Exception e) {
                if (!failLogged) {
                    log("logcat watcher error: " + e.getMessage());
                    failLogged = true;
                }
            } finally {
                if (p != null) p.destroy();
            }
            if (!alive) break;
            try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
        }
    }

    // ---------- system double-press-power gesture suppression ----------

    private String getSecure(String key) {
        String v = shell("settings get secure " + key);
        return v == null ? "" : v.trim();
    }

    private void putSecure(String key, String value) {
        shell("settings put secure " + key + " " + value);
        // Some OEM builds (OriginOS confirmed) silently ignore
        // `settings put`; writing through the settings provider as well
        // makes the value stick there too. Harmless where put works.
        shell("content insert --uri content://settings/secure"
                + " --bind name:s:" + key + " --bind value:s:" + value
                + " >/dev/null 2>&1");
    }

    private void restoreSecure(String key, String orig) {
        if (orig == null || orig.isEmpty() || "null".equals(orig)) {
            shell("settings delete secure " + key);
        } else {
            putSecure(key, orig);
        }
    }

    private synchronized void syncPowerDoubleGesture() {
        String action = actions.optString("power_double", "none");
        if ("none".equals(action)) {
            restorePowerDoubleGestureLocked();
            return;
        }
        if (action.equals(powerGestureAppliedFor)) {
            // Re-apply if ColorOS rewrote the values back.
            if (!"0".equals(getSecure(
                    "double_tap_power_button_gesture_enabled"))
                    || !"0".equals(getSecure("lockscreen_show_wallet"))) {
                putSecure("double_tap_power_button_gesture_enabled", "0");
                putSecure("camera_double_tap_power_gesture_disabled", "1");
                putSecure("lockscreen_show_wallet", "0");
                if ("camera".equals(action)) {
                    putSecure("double_tap_power_button_gesture", "0");
                }
                log("power_double system gesture re-suppressed (drift)");
            }
            return;
        }
        if (powerGestureAppliedFor == null) {
            origGestureEnabled = getSecure("double_tap_power_button_gesture_enabled");
            origGestureTarget = getSecure("double_tap_power_button_gesture");
            origCameraGestureDisabled =
                    getSecure("camera_double_tap_power_gesture_disabled");
            origLockscreenShowWallet = getSecure("lockscreen_show_wallet");
            log("power gesture originals: enabled=" + origGestureEnabled
                    + " target=" + origGestureTarget
                    + " cameraDisabled=" + origCameraGestureDisabled
                    + " lockscreenWallet=" + origLockscreenShowWallet);
        }
        // Disable the system gesture so only ColorKeys handles the
        // double press (no wallet/camera popping up from the system).
        // NOTE: on the target device the originals were already
        // enabled=0/target=0, yet com.finshell.wallet still raced to
        // the foreground: the wallet is launched by ColorOS's own
        // "double press for quick service" path (wallet app setting),
        // not the AOSP gesture. lockscreen_show_wallet is the AOSP
        // lockscreen-wallet access flag; clearing it covers the
        // lockscreen route. The remaining route is handled by
        // pre-emptive force-stop in doFire/guardWallet.
        putSecure("double_tap_power_button_gesture_enabled", "0");
        putSecure("camera_double_tap_power_gesture_disabled", "1");
        putSecure("lockscreen_show_wallet", "0");
        if ("camera".equals(action)) {
            // Belt and braces: if this build ignores the disable flags
            // and still runs the system gesture, its target must be the
            // camera (0), never the wallet (1).
            putSecure("double_tap_power_button_gesture", "0");
            powerGestureTargetChanged = true;
        } else if (powerGestureTargetChanged) {
            restoreSecure("double_tap_power_button_gesture", origGestureTarget);
            powerGestureTargetChanged = false;
        }
        powerGestureAppliedFor = action;
        log("power_double system gesture suppressed (action=" + action + ")");
    }

    private synchronized void restorePowerDoubleGesture() {
        restorePowerDoubleGestureLocked();
    }

    private void restorePowerDoubleGestureLocked() {
        if (powerGestureAppliedFor == null) return;
        restoreSecure("double_tap_power_button_gesture_enabled", origGestureEnabled);
        restoreSecure("camera_double_tap_power_gesture_disabled",
                origCameraGestureDisabled);
        restoreSecure("lockscreen_show_wallet", origLockscreenShowWallet);
        if (powerGestureTargetChanged) {
            restoreSecure("double_tap_power_button_gesture", origGestureTarget);
            powerGestureTargetChanged = false;
        }
        powerGestureAppliedFor = null;
        log("power_double system gesture restored");
    }

    // ---------- trigger dispatch & foreground app exclusion ----------

    private String foregroundPackage() {
        String out = shell("dumpsys activity activities | grep -E 'topResumedActivity=|mResumedActivity=' | head -n 1");
        int start = out.indexOf('{');
        int slash = out.indexOf('/', start + 1);
        if (start >= 0 && slash > start) {
            String inner = out.substring(start + 1, slash).trim();
            int sp = inner.lastIndexOf(' ');
            return sp >= 0 ? inner.substring(sp + 1) : inner;
        }
        return "";
    }

    private void fireTrigger(String triggerId) {
        try {
            dispatcher.execute(() -> doFire(triggerId));
        } catch (RejectedExecutionException ignored) {}
    }

    private void doFire(String triggerId) {
        String action = actions.optString(triggerId, "none");
        if ("none".equals(action)) return;
        if (pocketNear && !triggerId.startsWith("nav_")) {
            log("trigger " + triggerId + " suppressed (pocket guard)");
            return;
        }
        if (!screenInteractive && !screenOffKeys && !triggerId.startsWith("nav_")) {
            log("trigger " + triggerId + " suppressed (screen off)");
            return;
        }
        Set<String> excl = excludedPkgs;
        if (!excl.isEmpty()) {
            String fg = foregroundPackage();
            if (!fg.isEmpty() && excl.contains(fg)) {
                log("trigger " + triggerId + " suppressed (excluded app: " + fg + ")");
                return;
            }
        }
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
        else if ("camera".equals(action)) {
            boolean powerDouble = "power_double".equals(triggerId);
            if (powerDouble) {
                // ColorOS's own quick-service path launches the
                // wallet despite the AOSP gesture being off. Kill it
                // BEFORE launching the camera (we fire on the second
                // DOWN, ahead of the system gesture), then keep
                // killing it blindly for a short window: checking the
                // foreground first (dumpsys) was too slow and let it
                // flash in front.
                shell("am force-stop com.finshell.wallet");
            }
            // Launch from here instead of round-tripping to the app:
            // every hop is time the system wallet gesture can win.
            shell("am start -a android.media.action.STILL_IMAGE_CAMERA"
                    + " || input keyevent 27");
            handled = true;
            if (powerDouble) {
                for (long d : new long[]{80, 200, 450, 800}) {
                    timer.schedule(() -> {
                        Thread t = new Thread(this::guardWallet,
                                "ck-wallet-guard");
                        t.setDaemon(true);
                        t.start();
                    }, d, TimeUnit.MILLISECONDS);
                }
            }
        }
        IActionCallback cb = callback;
        if (cb != null) {
            try {
                cb.onTrigger(triggerId, handled);
            } catch (RemoteException e) {
                log("app callback failed: " + e);
            }
        } else if (!handled) {
            log("no app callback; action dropped: " + triggerId);
        }
    }

    private void guardWallet() {
        // Blind force-stop first (no dumpsys round-trip before the
        // kill), then only relaunch the camera if a wallet actually
        // made it to the foreground.
        shell("am force-stop com.finshell.wallet");
        String fg = foregroundPackage();
        String lower = fg.toLowerCase(Locale.US);
        if (lower.contains("wallet")
                || "com.google.android.apps.nbu.paisa.user".equals(lower)) {
            log("wallet raced to foreground (" + fg
                    + "); force-stop + camera to front");
            if (fg.matches("[A-Za-z0-9._]+")
                    && !"com.finshell.wallet".equals(fg)) {
                shell("am force-stop " + fg);
            }
            shell("am start -a android.media.action.STILL_IMAGE_CAMERA");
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
                Class<?> iface = Class.forName(
                        "com.android.internal.app.IVoiceInteractionManagerService");
                for (Method m : iface.getMethods()) {
                    if (m.getName().equals("showSessionFromSession")) { show = m; break; }
                }
            }
            if (show == null) throw new NoSuchMethodException("showSessionFromSession");
            Object r = null;
            if (show.getParameterCount() == 4) {
                try {
                    r = show.invoke(vims, null, args, flags, "hyperOS_home");
                } catch (java.lang.reflect.InvocationTargetException e) {
                    log("showSession(tag) threw: " + e.getCause());
                }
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
        args.putInt("invocation_type", 6);
        boolean ok = showSession(args, 3);
        log("gemini -> " + ok);
        return ok;
    }
}
