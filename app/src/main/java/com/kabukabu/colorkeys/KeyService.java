package com.kabukabu.colorkeys;

import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.KeyEvent;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
    private final AtomicInteger walletGuardGen = new AtomicInteger();
    private volatile IActionCallback callback;
    private IBinder.DeathRecipient callbackDeath;
    private volatile String learnTarget = null;

    // display state pushed from WatchService
    private volatile int displayRotation = Surface.ROTATION_0;
    private volatile boolean screenInteractive = true;
    private volatile boolean pocketNear = false;
    private volatile boolean charging = false;
    private volatile boolean keyguardLocked = false;
    private volatile boolean bluetoothConnected = false;
    private volatile boolean wifiConnected = false;
    private volatile long learnArmedAt = 0;
    // Power-long wake guard: on OriginOS the release after a
    // ColorKeys power long press can still be read by the system
    // as a short press and black the screen (device report
    // 2026-12-17). Observation-only reading cannot swallow the
    // release, so watch briefly after the long press and wake
    // the display again if it went off.
    private volatile long powerLongWakeGen = 0;
    private volatile long powerLongReleaseAt = 0;

    // config (pushed from the app)
    private volatile int codeSnap = 735;
    private volatile int codeCamera = 722;
    private volatile int navHoldMs = 350;
    private volatile int longMs = 500;
    private volatile int doubleMs = 350;
    private volatile int navDoubleMs = 350;
    private volatile boolean pausedAll = false;
    private volatile int cooldownMs = 0;
    private volatile boolean screenOffKeys = true;
    // Nav-bar detection band adjustment (v0.5.0); defaults reproduce
    // the old fixed band (depth scale 100%, width 60% centred).
    private volatile int navBandDepthScale = 100;
    private volatile int navBandWidthPct = 60;
    private volatile int navBandOffsetPct = 0;
    // CTS from the nav bar only while the nav bar is visible.
    private volatile boolean ctsNavBarOnly = true;
    // OS profile pushed from the app (v0.6.0). Default coloros keeps
    // pre-v0.6.0 behaviour until the first configure arrives.
    private volatile String osProfile = OsProfile.COLOROS;
    private volatile Set<String> excludedPkgs = Collections.emptySet();
    private volatile JSONObject actions = new JSONObject();
    private volatile JSONObject appOverrides = new JSONObject();
    private volatile JSONObject contextOverrides = new JSONObject();
    private volatile JSONObject macros = new JSONObject();
    private volatile JSONObject appPkgs = new JSONObject();
    private volatile JSONObject appComponents = new JSONObject();
    // Wallet state captured at the first power press of a sequence, so
    // the wallet guard can tell "already running before the press" from
    // "started by this double press" (by guard start the wallet the
    // press launched is already running and looks pre-existing).
    private volatile long walletSnapAt = 0;
    private volatile boolean walletSnapRunning = false;
    private volatile String walletSnapFg = "";
    // Optional hard disable of the CN wallet (settings toggle,
    // default off): pm disable-user / pm enable, synced from configure.
    // cnWalletApplied is null until this process has synced once, so a
    // never-touched toggle (JSON null) leaves the package alone, while
    // an explicit on/off is (re-)applied on service start. Stopping the
    // service deliberately does not undo it; the toggle is the way back.
    private volatile boolean disableCnWallet = false;
    private volatile Boolean cnWalletApplied = null;
    // Profile the applied state belongs to, so switching OS profile
    // re-enables the old profile's wallet packages instead of
    // leaving them disabled under a profile that no longer lists them.
    private volatile String cnWalletAppliedOs = null;
    private boolean cnWalletApplying = false;
    private volatile int timeStartMin = 22 * 60;
    private volatile int timeEndMin = 7 * 60;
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

    // Survives a crash / Shizuku restart of this process: the values the
    // power gesture had before we suppressed it. Without this a restarted
    // service read back its own suppressed values as "originals" and the
    // user's wallet / double-press gesture stayed off forever.
    private static final String POWER_ORIG_FILE =
            "/data/local/tmp/colorkeys_power_gesture.json";

    // Camera-control (Quick Button) original-action suppression.
    // There is no known settings key that disables the stock Quick
    // Button behaviour (double-press launches camera, press = shutter,
    // swipe = zoom; the only documented off switch is inside the
    // camera app's own settings). So when a camera_* trigger is
    // assigned, we EVIOCGRAB the input device that carries the button
    // code: the kernel then delivers its events only to us and the
    // system/camera app never sees them.
    //
    // libcore only offers ioctlInt(fd, cmd), which passes a POINTER to an
    // int (there is no (fd, cmd, int) variant -- v0.3.4/0.3.5 looked one
    // up by reflection, got NoSuchMethodException and never grabbed).
    // For EVIOCGRAB any non-NULL argument means "grab", so the grab works
    // through that call; it is released by closing the fd. The UI_SET_*
    // uinput ioctls need a plain int and cannot be done from Java, so the
    // forwarding device is created with the system "uinput" shell tool.
    private static final int EVIOCGRAB = 0x40044590;
    private static final String FORWARD_DEVICE_NAME = "ColorKeysForward";
    // CN wallet candidates come from OsProfile.walletPkgs(osProfile):
    // ColorOS com.finshell.wallet, OriginOS com.vivo.wallet,
    // HyperOS com.mipay.wallet / com.xiaomi.pass.
    private String[] walletPkgs() { return OsProfile.walletPkgs(osProfile); }

    private boolean anyWalletRunning() {
        for (String pkg : walletPkgs()) {
            if (processRunning(pkg)) return true;
        }
        return false;
    }

    private void forceStopWallets() {
        StringBuilder cmd = new StringBuilder();
        for (String pkg : walletPkgs()) {
            if (cmd.length() > 0) cmd.append("; ");
            cmd.append("am force-stop ").append(pkg);
        }
        if (cmd.length() > 0) shell(cmd.toString());
    }

    private String walletPkgsLabel() {
        return String.join(", ", walletPkgs());
    }
    private static final String STILL_IMAGE_CAMERA =
            "android.media.action.STILL_IMAGE_CAMERA";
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
    private final Map<String, Set<String>> deviceEvTypes =
            new ConcurrentHashMap<>();
    // keys currently held per device (code -> down time), used so the
    // grab is never taken or dropped in the middle of a press (that left
    // Android with a key that never came back up, e.g. power -> long press)
    private final Map<String, Map<Integer, Long>> heldKeys =
            new ConcurrentHashMap<>();
    private volatile String cameraGrabState = I18n.t("未判定");
    private volatile boolean cameraGrabbed = false;
    private volatile String grabbedPath = null;
    private volatile String grabWaitPath = null;
    private volatile long grabStartUs = 0;
    private FileInputStream grabIn = null; // guarded by grabLock
    private final Object grabLock = new Object();
    // uinput forwarding device (system "uinput -" tool fed with JSON)
    private final Object fwdLock = new Object(); // lock order: grabLock -> fwdLock
    private Process fwdProc = null;               // guarded by fwdLock
    private java.io.OutputStream fwdOut = null;   // guarded by fwdLock
    private String fwdForPath = null;             // guarded by fwdLock
    private final Set<Integer> fwdHeld = new HashSet<>(); // guarded by fwdLock
    private volatile String fwdName = null;
    private volatile String fwdEventPath = null;
    private volatile String fwdSourcePath = null;
    private volatile long fwdRetryAt = 0;
    private final ExecutorService grabExec =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "ck-grab-sync");
                t.setDaemon(true);
                return t;
            });
    private final java.util.concurrent.atomic.AtomicBoolean grabSyncQueued =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    // camera launch: resolved once, launched by a direct binder call.
    // Unlocked, the camera app's LAUNCHER component is started (the
    // same shape as a specified-app launch, which the user measured
    // faster than the STILL_IMAGE_CAMERA activity); over the keyguard
    // the secure still-image intent is used instead.
    private volatile android.content.ComponentName cameraComponent = null;
    private volatile android.content.ComponentName cameraLauncherComponent = null;
    // package the launcher resolution was attempted for (null = not yet);
    // keeps a failed resolution from re-running on every configure
    private volatile String cameraLauncherTriedPkg = null;
    private volatile String lastCameraRoute = "-";
    private final AtomicBoolean cameraResolving = new AtomicBoolean(false);
    private volatile boolean directStartBroken = false;
    private volatile Object atmService = null;
    private volatile Method startAsUser = null;
    private volatile boolean fastFgBroken = false;
    private volatile Object amService = null;
    private volatile Method getTasksMethod = null;
    // Spruce gesture codes (723 long / 724 double) vs. the 722 presses
    private volatile long cameraDoubleFiredAt = 0;
    private volatile long cameraGestureUntil = 0;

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
    private volatile String lastCts = I18n.t("未実行");
    private volatile String devicesInfo = I18n.t("未検出");
    private volatile long lastSnapInputAt = 0;

    public KeyService() {
        log("service start uid=" + android.os.Process.myUid());
        loadPowerOriginals();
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
            navDoubleMs = clamp(o.optInt("navDoubleMs", navDoubleMs), 200, 800);
            pausedAll = o.optBoolean("pausedAll", pausedAll);
            I18n.setEnglish(o.optBoolean("english", I18n.isEnglish()));
            cooldownMs = clamp(o.optInt("cooldownMs", cooldownMs), 0, 1500);
            screenOffKeys = o.optBoolean("screenOffKeys", screenOffKeys);
            navBandDepthScale = clamp(o.optInt("navBandDepthScale", navBandDepthScale), 50, 250);
            navBandWidthPct = clamp(o.optInt("navBandWidthPct", navBandWidthPct), 20, 100);
            navBandOffsetPct = clamp(o.optInt("navBandOffsetPct", navBandOffsetPct), -30, 30);
            ctsNavBarOnly = o.optBoolean("ctsNavBarOnly", ctsNavBarOnly);
            if (o.has("osProfile")) {
                String candOs = o.optString("osProfile", osProfile);
                for (String validOs : OsProfile.IDS) {
                    if (validOs.equals(candOs)) {
                        osProfile = candOs;
                        break;
                    }
                }
            }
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
            if (o.has("appOverrides")) appOverrides = o.getJSONObject("appOverrides");
            if (o.has("contextOverrides")) {
                contextOverrides = o.getJSONObject("contextOverrides");
            }
            if (o.has("macros")) macros = o.getJSONObject("macros");
            if (o.has("appPkgs")) appPkgs = o.getJSONObject("appPkgs");
            if (o.has("appComponents")) {
                appComponents = o.getJSONObject("appComponents");
            }
            timeStartMin = clamp(o.optInt("timeStartMin", timeStartMin), 0, 1439);
            timeEndMin = clamp(o.optInt("timeEndMin", timeEndMin), 0, 1439);
            // Tri-state: absent/null = toggle never touched, do not
            // touch the package (unless this process disabled it and
            // the setting vanished via import/reset, then re-enable).
            if (!OsProfile.walletGuard(osProfile)) {
                // No wallet candidate for this profile: never touch
                // any wallet package, but undo a disable applied
                // under a previous profile.
                if (Boolean.TRUE.equals(cnWalletApplied)) syncCnWallet(false);
            } else if (o.has("disableCnWallet") && !o.isNull("disableCnWallet")) {
                syncCnWallet(o.optBoolean("disableCnWallet", false));
            } else if (Boolean.TRUE.equals(cnWalletApplied)) {
                syncCnWallet(false);
            }
            fwdRetryAt = 0;
            syncPowerDoubleGesture();
            requestGrabSync();
            if (cameraActionAssigned()) prepareCameraLaunchAsync();
            log("configure snap=" + codeSnap + " camera=" + codeCamera
                    + " navHold=" + navHoldMs + "ms excluded=" + excludedPkgs.size());
        } catch (Exception e) {
            log("configure error: " + e);
        }
    }

    @Override public void setDisplayState(int rotation, boolean screenOn, boolean near,
                                           boolean isCharging, boolean locked,
                                           boolean btConnected, boolean wifiConn) {
        boolean wasOn = screenInteractive;
        displayRotation = rotation;
        screenInteractive = screenOn;
        pocketNear = near;
        charging = isCharging;
        keyguardLocked = locked;
        bluetoothConnected = btConnected;
        wifiConnected = wifiConn;
        // The camera-button grab is released while the screen is off
        // (physical power key stays direct for wake-up; the stock
        // screen-off double-click launching the camera is harmless
        // when camera_single also opens the camera) and re-acquired
        // when the screen comes back on.
        if (wasOn != screenOn) requestGrabSync();
    }

    @Override public String status() {
        StringBuilder sb = new StringBuilder();
        sb.append("shell uid=").append(android.os.Process.myUid())
          .append(" os=").append(osProfile).append('\n');
        sb.append("display: rot=").append(displayRotation)
          .append(" screenOn=").append(screenInteractive)
          .append(" charging=").append(charging)
          .append(" bt=").append(bluetoothConnected)
          .append(" wifi=").append(wifiConnected)
          .append(" timeRange=").append(timeStartMin).append('-').append(timeEndMin)
          .append(" keyguardLocked=").append(keyguardLocked)
          .append(" paused=").append(pausedAll)
          .append(" navDoubleMs=").append(navDoubleMs)
          .append(" navBand=depth").append(navBandDepthScale).append('%')
          .append("/width").append(navBandWidthPct).append('%')
          .append("/offset").append(navBandOffsetPct).append('%')
          .append(" ctsNavBarOnly=").append(ctsNavBarOnly).append('\n');
        sb.append("devices:\n").append(I18n.t(devicesInfo)).append('\n');
        sb.append(I18n.t("かこって検索: ")).append(I18n.t(lastCts)).append('\n');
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
        sb.append("camera button grab: ").append(I18n.t(cameraGrabState)).append('\n');
        sb.append("camera launch: launcher=")
          .append(cameraLauncherComponent != null
                  ? cameraLauncherComponent.flattenToShortString() : "(unresolved)")
          .append(" still=")
          .append(cameraComponent != null
                  ? cameraComponent.flattenToShortString() : "(implicit)")
          .append(directStartBroken ? " via am start" : " direct")
          .append(" lastRoute=").append(lastCameraRoute)
          .append('\n');
        sb.append("lockscreen_show_wallet=")
          .append(getSecure("lockscreen_show_wallet")).append('\n');
        sb.append("cn wallet disable: desired=").append(disableCnWallet)
          .append(" applied=").append(cnWalletApplied).append('\n');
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
        log("learn armed: " + target + I18n.t(" (次のキー押下を記録)"));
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
            try { p.getOutputStream().close(); } catch (Exception ignored) {}
            if (!p.waitFor(3, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                // TM-005: the command may be a user shell_cmd with
                // secrets; diagnostics are pasted into public issues.
                log("shell timeout (cmd len=" + cmd.length() + ")");
            }
            reader.join(500);
            synchronized (sb) { return sb.toString().trim(); }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "error: " + e;
        } catch (Exception e) {
            return "error: " + e;
        } finally {
            if (p != null) {
                try { p.getInputStream().close(); } catch (Exception ignored) {}
                p.destroyForcibly();
            }
        }
    }

    // ---------- targeted media keys ----------

    /**
     * Send a media key to one package's media session.
     *
     * `cmd media_session dispatch` only takes a key name (play-pause,
     * next, ...) and delivers to whichever session has priority -- there
     * is no package argument (verified on device; the old
     * `dispatch <pkg> <keycode>` form never worked). So go through
     * IMediaSessionManager directly: list session tokens, pick the one
     * whose package matches, and dispatchMediaButton on its ISession
     * binder. All hidden APIs, hence reflection; the shell uid is
     * expected to pass MediaSessionService's permission check (the same
     * identity `cmd media_session list-sessions` runs as), but that is
     * not device-verified yet, so every failure falls back:
     *   session -> `cmd media_session dispatch <keyname>` (untargeted)
     *   -> app-side AudioManager.dispatchMediaKeyEvent (WatchService,
     *      when this returns a non-"ok:" reason, incl. no session).
     */
    @Override public String mediaKey(String pkg, int keyCode) {
        try {
            Object session = findSessionBinder(pkg);
            if (session == null) {
                log("media target " + pkg + " has no session");
                return "no-session";
            }
            long now = SystemClock.uptimeMillis();
            Method dispatch = session.getClass().getMethod(
                    "dispatchMediaButton", KeyEvent.class);
            dispatch.invoke(session, new KeyEvent(now, now,
                    KeyEvent.ACTION_DOWN, keyCode, 0));
            dispatch.invoke(session, new KeyEvent(now, now,
                    KeyEvent.ACTION_UP, keyCode, 0));
            log("media key " + keyCode + " -> " + pkg + " session");
            return "ok:session";
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            log("media session route failed for " + pkg + ": " + c);
        }
        String keyName = mediaKeyName(keyCode);
        if (keyName != null) {
            String out = shell("cmd media_session dispatch " + keyName);
            boolean ok = out != null
                    && !out.toLowerCase(Locale.US).contains("error")
                    && !out.contains("Exception")
                    && !out.toLowerCase(Locale.US).contains("unknown");
            log("media key " + keyCode + " target=" + pkg
                    + " via cmd dispatch " + keyName + " ok=" + ok
                    + (out == null || out.isEmpty() ? "" : " out=" + out));
            if (ok) return "ok:cmd";
        }
        return "error: session route and cmd dispatch both failed";
    }

    private static String mediaKeyName(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: return "play-pause";
            case KeyEvent.KEYCODE_MEDIA_PLAY: return "play";
            case KeyEvent.KEYCODE_MEDIA_PAUSE: return "pause";
            case KeyEvent.KEYCODE_MEDIA_STOP: return "stop";
            case KeyEvent.KEYCODE_MEDIA_NEXT: return "next";
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: return "previous";
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: return "fast-forward";
            case KeyEvent.KEYCODE_MEDIA_REWIND: return "rewind";
            default: return null;
        }
    }

    /** ISession proxy for the named package's session, or null. */
    private Object findSessionBinder(String pkg) throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder binder = (IBinder) sm.getMethod("getService", String.class)
                .invoke(null, "media_session");
        if (binder == null) throw new IllegalStateException("media_session binder null");
        Class<?> stub = Class.forName(
                "android.media.session.IMediaSessionManager$Stub");
        Object mgr = stub.getMethod("asInterface", IBinder.class)
                .invoke(null, binder);
        java.util.List<?> tokens = null;
        // getSessions(ComponentName) on older releases,
        // getSessionsForUser(ComponentName, int) on newer ones. A null
        // listener component means "no notification listener", which
        // the shell identity is allowed to use.
        try {
            Method m = mgr.getClass().getMethod("getSessions",
                    android.content.ComponentName.class);
            tokens = (java.util.List<?>) m.invoke(mgr,
                    new Object[]{null});
        } catch (NoSuchMethodException e) {
            Method m = mgr.getClass().getMethod("getSessionsForUser",
                    android.content.ComponentName.class, int.class);
            tokens = (java.util.List<?>) m.invoke(mgr, null, 0);
        }
        if (tokens == null) return null;
        Class<?> sessionStub = Class.forName(
                "android.media.session.ISession$Stub");
        Method asInterface = sessionStub.getMethod("asInterface", IBinder.class);
        for (Object token : tokens) {
            IBinder sessionBinder = tokenBinder(token);
            if (sessionBinder == null) continue;
            Object session = asInterface.invoke(null, sessionBinder);
            if (session == null) continue;
            Object sessionPkg = session.getClass()
                    .getMethod("getPackageName").invoke(session);
            if (pkg.equals(sessionPkg)) return session;
        }
        return null;
    }

    private static IBinder tokenBinder(Object token) throws Exception {
        try {
            Object b = token.getClass().getMethod("getBinder").invoke(token);
            if (b instanceof IBinder) return (IBinder) b;
        } catch (NoSuchMethodException ignored) {}
        java.lang.reflect.Field f = token.getClass().getDeclaredField("mBinder");
        f.setAccessible(true);
        Object b = f.get(token);
        return b instanceof IBinder ? (IBinder) b : null;
    }

    @Override public void destroy() {
        alive = false;
        synchronized (this) {
            if (callback != null && callbackDeath != null) {
                try { callback.asBinder().unlinkToDeath(callbackDeath, 0); } catch (Exception ignored) {}
            }
            callback = null;
            callbackDeath = null;
        }
        synchronized (grabLock) { releaseCameraGrabLocked(); }
        stopForwarder();
        restorePowerDoubleGesture();
        timer.shutdownNow();
        dispatcher.shutdownNow();
        grabExec.shutdownNow();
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

    private final SimpleDateFormat logFmt =
            new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    @Override public void log(String msg) {
        Date now = new Date();
        synchronized (diag) {
            String ts = logFmt.format(now);
            diag.addLast(ts + " " + msg);
            while (diag.size() > 60) diag.removeFirst();
        }
    }

    /** Realtime event viewer line to the app (diagnostics tab).
     *  Best-effort: never blocks or throws into the key path. */
    private void emitKeyEvent(String line) {
        IActionCallback cb = callback;
        if (cb == null) return;
        try { cb.onKeyEvent(line); } catch (Exception ignored) {}
    }

    private String deviceLabel(String path) {
        String name = deviceNames.get(path);
        return (name != null && !name.isEmpty() ? name + " " : "") + "(" + path + ")";
    }

    private static String keyName(int code) {
        String n = spruceName(code);
        if (n != null) return n;
        switch (code) {
            case KEY_POWER: return "POWER";
            case KEY_VOLUMEUP: return "VOLUME_UP";
            case KEY_VOLUMEDOWN: return "VOLUME_DOWN";
            case 102: return "HOME";
            default: return "";
        }
    }

    /** CTS hold ramp start/stop to the app (haptic crescendo). */
    private void emitHoldRamp(String triggerId, boolean start, int durationMs) {
        IActionCallback cb = callback;
        if (cb == null) return;
        try { cb.onHoldRamp(triggerId, start, durationMs); }
        catch (Exception ignored) {}
    }

    /** True when this trigger may resolve to Circle to Search
     *  (directly, via an override, or inside a macro). */
    private boolean mayFireCts(String triggerId) {
        return anyActionIs(triggerId, "cts");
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
                requestGrabSync();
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
        devicesInfo = info.length() == 0 ? I18n.t("入力デバイスなし") : info.toString().trim();
    }

    private int[] queryAbsMax(String path) {
        int maxX = 0, maxY = 0;
        Set<Integer> keys = new HashSet<>();
        Set<String> types = new HashSet<>();
        // Event nodes are reused when devices come and go (our own
        // forwarding device included): never inherit a previous owner's
        // name or key codes.
        String prevName = deviceNames.remove(path);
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
                    java.util.regex.Matcher tm = EV_TYPE_HEADER.matcher(line);
                    if (tm.find()) types.add(tm.group(1));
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
            if (!p.waitFor(3, TimeUnit.SECONDS)) {
                p.destroyForcibly();
            }
        } catch (Exception e) {
            log("getevent query failed " + path + ": " + e.getMessage());
        } finally {
            if (p != null) p.destroyForcibly();
        }
        // Keep codes observed live before this (re)query, but only while
        // the node still belongs to the same device.
        Set<Integer> prev = deviceKeyCodes.get(path);
        if (prev != null && prevName != null
                && prevName.equals(deviceNames.get(path))) {
            keys.addAll(prev);
        }
        deviceEvTypes.put(path, types);
        deviceKeyCodes.put(path,
                Collections.synchronizedSet(new HashSet<>(keys)));
        return new int[]{maxX, maxY};
    }

    private static final java.util.regex.Pattern EV_TYPE_HEADER =
            java.util.regex.Pattern.compile("^\\s*([A-Z]+)\\s*\\(00[0-9a-f]{2}\\):");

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
        boolean skippedOwn = false;
        long openedAt = 0;
        try {
            int[] absMax = queryAbsMax(path);
            int maxX = absMax[0], maxY = absMax[1];
            if (isOwnForwardDevice(path)) {
                // Our own uinput forwarding device: reading it would
                // re-trigger on every forwarded power/volume press.
                skippedOwn = true;
                deviceLines.put(path, path + I18n.t(" (ColorKeys転送デバイス・読まない)"));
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
                requestGrabSync();
                while (alive) {
                    int n = in.read(buf);
                    if (n <= 0) break;
                    for (int o = 0; o + 24 <= n; o += 24) {
                        int type = u16(buf, o + 16);
                        int code = u16(buf, o + 18);
                        int value = s32(buf, o + 20);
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
            long delay = skippedOwn ? 30000
                    : !opened ? 60000 : (now - openedAt > 10000 ? 1000 : 30000);
            retryAfter.put(path, now + delay);
            deviceFds.remove(path);
            heldKeys.remove(path);
            synchronized (grabLock) {
                if (path.equals(grabbedPath)) releaseCameraGrabLocked();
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
            java.util.List<Integer> sorted;
            synchronized (kc) { sorted = new java.util.ArrayList<>(kc); }
            if (!sorted.isEmpty()) {
                Collections.sort(sorted);
                keys = " keys=" + sorted;
            }
        }
        deviceLines.put(path, base + keys);
        updateDevicesInfo();
    }

    private static int u16(byte[] b, int o) {
        return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8);
    }

    private static long s64(byte[] b, int o) {
        return (s32(b, o) & 0xffffffffL) | ((long) s32(b, o + 4) << 32);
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
        private boolean rampActive = false;
        // OriginOS: a nav-hold CTS fired while the finger is still
        // down ends with the launcher in front after the search
        // (device report 2026-12-17; with ColorKeys off the same
        // long press never goes home). Hold the fire until release
        // so the system gesture sequence is already finished.
        private boolean pendingFire = false;
        private long pendingDown = 0;

        TouchState(int maxX, int maxY) {
            this.maxX = maxX;
            this.maxY = maxY;
            java.util.Arrays.fill(ids, -1);
        }

        // Detection band (v0.5.0 adjustable): depth from the nav-bar
        // edge (portrait base 4% of height, landscape base 9% of
        // width, scaled by navBandDepthScale), width navBandWidthPct
        // of the bar centred at 50% + navBandOffsetPct. Defaults
        // (100 / 60 / 0) are exactly the old fixed band.
        //
        // Raw evdev coordinates stay in the panel's natural
        // (portrait) frame: x across the short edge, y along the
        // long edge, whatever the display rotation is. The logical
        // bottom edge (nav bar) in that frame is:
        //   ROTATION_0   -> y = maxY
        //   ROTATION_90  -> x = 0     (device turned CCW, top on
        //                              the left; logical bottom is
        //                              the panel's left long edge)
        //   ROTATION_180 -> y = 0
        //   ROTATION_270 -> x = maxX  (device turned CW, top on
        //                              the right; logical bottom is
        //                              the panel's right long edge)
        // This matches AOSP CoordinateTransforms
        // .transformPhysicalToLogicalCoordinates: ROTATION_90 maps
        // physical (x,y) to logical (y, width-x), so logical y is
        // maximal at x=0. The 90/270 edges were swapped here until
        // 2026-12-27, which put the landscape band on the status-bar
        // edge and made the nav bar never react in landscape.
        // u = position along the bar in logical left-to-right
        // order, so the offset setting means the same side in
        // every rotation (it flips in raw terms for 180/270).
        private boolean isPointOnGestureBar(int x, int y, int rot) {
            float scale = navBandDepthScale / 100f;
            float halfW = navBandWidthPct / 200f;
            float centre = 0.50f + navBandOffsetPct / 100f;
            float lo = Math.max(0f, centre - halfW);
            float hi = Math.min(1f, centre + halfW);
            float depthP = Math.min(0.30f, 0.04f * scale);
            float depthL = Math.min(0.30f, 0.09f * scale);
            float u;          // along the bar, logical left -> right
            float fromBottom; // distance from logical bottom edge
            float depth;
            switch (rot) {
                case Surface.ROTATION_90:
                    u = (float) y / maxY;
                    fromBottom = (float) x / maxX;
                    depth = depthL;
                    break;
                case Surface.ROTATION_270:
                    u = 1f - (float) y / maxY;
                    fromBottom = (float) (maxX - x) / maxX;
                    depth = depthL;
                    break;
                case Surface.ROTATION_180:
                    u = 1f - (float) x / maxX;
                    fromBottom = (float) y / maxY;
                    depth = depthP;
                    break;
                case Surface.ROTATION_0:
                default:
                    u = (float) x / maxX;
                    fromBottom = (float) (maxY - y) / maxY;
                    depth = depthP;
                    break;
            }
            return fromBottom <= depth && u >= lo && u <= hi;
        }

        private void stopRampLocked() {
            if (rampActive) {
                rampActive = false;
                emitHoldRamp("nav_hold", false, 0);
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
                            stopRampLocked();
                            downAt = SystemClock.elapsedRealtime();
                            startX = -1; startY = -1;
                            fired = false; cancelled = false; onBar = false;
                            pendingFire = false; pendingDown = 0;
                        } else {
                            cancelled = true;
                            pendingFire = false; pendingDown = 0;
                            stopRampLocked();
                        }
                    } else if (fingerCount() == 0) {
                        stopRampLocked();
                        if (pendingFire && !cancelled) {
                            long pd = pendingDown;
                            pendingFire = false; pendingDown = 0;
                            downAt = 0;
                            log("nav hold released -> nav_hold fired"
                                    + " (OriginOS CTS deferred)");
                            emitKeyEvent("nav hold released -> nav_hold fired");
                            fireTrigger("nav_hold", pd);
                            break;
                        }
                        pendingFire = false; pendingDown = 0;
                        long now = SystemClock.elapsedRealtime();
                        long maxTapMs = 350L;
                        boolean tap = downAt != 0 && onBar && !fired && !cancelled
                                && (now - downAt) < maxTapMs;
                        long tapDown = downAt;
                        downAt = 0;
                        if (tap && assigned("nav_double")) {
                            if (now - lastTapUpAt <= navDoubleMs) {
                                lastTapUpAt = 0;
                                log("nav double tap fired");
                                emitKeyEvent("nav double tap -> nav_double fired");
                                fireTrigger("nav_double", tapDown);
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
            if (downAt == 0 || cancelled || (fired && !pendingFire)) return;
            if (!screenInteractive || fingerCount() != 1) {
                cancelled = true;
                pendingFire = false; pendingDown = 0;
                stopRampLocked();
                return;
            }
            int s = -1;
            for (int i = 0; i < ids.length; i++) if (ids[i] >= 0) { s = i; break; }
            if (s < 0) return;
            int x = xs[s], y = ys[s];
            int rot = displayRotation;
            if (startX < 0) {
                startX = x; startY = y;
                onBar = isPointOnGestureBar(x, y, rot);
                // Viewer line only near an edge (every touch on the
                // screen would flood it); helps band adjustment. In
                // landscape log BOTH long edges: if the reported
                // rotation is stale, the real nav-bar touch shows up
                // on the "wrong" edge with its rot= value, which
                // separates a rotation-sync problem from a band
                // problem in the diagnostics.
                boolean nearEdge = (rot == Surface.ROTATION_90
                                || rot == Surface.ROTATION_270)
                        ? (x <= maxX * 0.15f || x >= maxX * 0.85f)
                        : rot == Surface.ROTATION_180 ? y <= maxY * 0.15f
                        : y >= maxY * 0.85f;
                if (nearEdge) {
                    emitKeyEvent("nav touch down x=" + x + "/" + maxX
                            + " y=" + y + "/" + maxY + " rot=" + rot
                            + " -> " + (onBar ? "on nav bar" : "off nav bar"));
                }
                if (!onBar || !assigned("nav_hold")) {
                    if (!onBar) cancelled = true;
                    return;
                }
                final long myDown = downAt;
                if (mayFireCts("nav_hold")) {
                    rampActive = true;
                    emitHoldRamp("nav_hold", true, navHoldMs);
                }
                timer.schedule(() -> {
                    boolean defer = OsProfile.ORIGINOS.equals(osProfile)
                            && mayFireCts("nav_hold");
                    synchronized (TouchState.this) {
                        if (downAt != myDown || fired || cancelled || !screenInteractive) return;
                        fired = true;
                        stopRampLocked();
                        if (defer) {
                            pendingFire = true;
                            pendingDown = myDown;
                        }
                    }
                    if (defer) {
                        log("nav hold reached; CTS deferred until release"
                                + " (OriginOS, rot=" + rot + ")");
                        emitKeyEvent("nav hold reached -> CTS on release");
                        return;
                    }
                    log("nav hold fired (rot=" + rot + ")");
                    emitKeyEvent("nav hold -> nav_hold fired");
                    fireTrigger("nav_hold", myDown);
                }, navHoldMs, TimeUnit.MILLISECONDS);
                return;
            }
            float tolX = maxX * 0.025f;
            float tolY = maxY * 0.012f;
            if (Math.abs(x - startX) > tolX || Math.abs(y - startY) > tolY) {
                if (!cancelled && onBar) {
                    emitKeyEvent("nav hold cancelled (moved)");
                }
                cancelled = true;
                pendingFire = false; pendingDown = 0;
                stopRampLocked();
            }
        }
    }

    // ---------- camera-button exclusive grab ----------

    private boolean cameraTriggerAssigned() {
        return assigned("camera_single") || assigned("camera_double")
                || assigned("camera_long") || assigned("camera_slide_up")
                || assigned("camera_slide_down") || assigned("camera_half")
                || assigned("chord_vol_up_camera")
                || assigned("chord_vol_down_camera");
    }

    /** Grab/forwarder changes run on one background thread: they can
     *  take a second (uinput tool start-up) and must never block a key
     *  reader or a binder call from the app. Coalesces bursts. */
    private void requestGrabSync() {
        if (!alive || !grabSyncQueued.compareAndSet(false, true)) return;
        try {
            grabExec.execute(() -> {
                grabSyncQueued.set(false);
                try {
                    syncCameraGrab();
                } catch (Throwable t) {
                    log("grab sync error: " + t);
                }
            });
        } catch (RejectedExecutionException e) {
            grabSyncQueued.set(false);
        }
    }

    private boolean isHeld(String path) {
        Map<Integer, Long> h = heldKeys.get(path);
        if (h == null || h.isEmpty()) return false;
        long now = SystemClock.elapsedRealtime();
        // A missed UP (reader restarted mid-press) must not block the
        // grab forever.
        h.values().removeIf(t -> now - t > 10000);
        return !h.isEmpty();
    }

    private void syncCameraGrab() {
        synchronized (grabLock) {
            syncCameraGrabLocked();
        }
    }

    private void syncCameraGrabLocked() {
        boolean assignedCam = cameraTriggerAssigned()
                && OsProfile.cameraControl(osProfile);
        boolean want = alive && assignedCam && screenInteractive;
        // Find the device carrying the camera code. On the target
        // device this is the same node as power/volume/home/Snap
        // (event8 keys=[102,114,115,116,720..728,735..]), so a plain
        // grab would kill those keys: we grab only together with a
        // uinput forwarding device that re-injects everything except
        // the Spruce codes. If uinput cannot be created we do not
        // grab at all (power/volume must never be sacrificed).
        String candidate = null;
        Set<Integer> candidateKeys = null;
        for (String p : deviceFds.keySet()) {
            Set<Integer> kc = deviceKeyCodes.get(p);
            if (kc != null && kc.contains(codeCamera)) {
                candidate = p;
                candidateKeys = kc;
                break;
            }
        }
        if (!want) {
            grabWaitPath = null;
            if (cameraGrabbed) {
                releaseCameraGrabLocked();
                log("camera button grab released ("
                        + (!assignedCam ? "unassigned" : "screen off") + ")");
            }
            // The forwarding device is kept while the screen is off so
            // re-grabbing on wake is instant; dropped when unassigned.
            if (!assignedCam || !alive) stopForwarder();
            cameraGrabState = assignedCam
                    ? I18n.t("画面OFF中は解放（画面ONで排他取得）")
                    : I18n.t("未取得（カメラトリガー未割当）");
            return;
        }
        if (candidate == null) {
            cameraGrabState = I18n.t("対象デバイス未検出（code=") + codeCamera
                    + I18n.t("、ボタン押下の観測待ち）");
            return;
        }
        boolean shared = candidateKeys.contains(KEY_POWER)
                || candidateKeys.contains(KEY_VOLUMEUP)
                || candidateKeys.contains(KEY_VOLUMEDOWN)
                || candidateKeys.contains(codeSnap)
                || candidateKeys.contains(102);
        if (cameraGrabbed && candidate.equals(grabbedPath)) {
            if (!shared || forwarderAlive(candidate)) {
                cameraGrabState = I18n.t("排他取得中 ") + candidate
                        + (shared ? I18n.t("（他キーはuinput転送、")
                                + I18n.t("Spruce 720-728は遮断）") : "")
                        + " keys=" + sortedKeys(candidateKeys);
                return;
            }
            // forwarder died while grabbed: power/volume would be dead
            log("uinput forwarder gone while grabbed; re-creating");
            releaseCameraGrabLocked();
        }
        if (cameraGrabbed) releaseCameraGrabLocked();
        Set<String> types = deviceEvTypes.get(candidate);
        if (shared && types != null
                && (types.contains("SW") || types.contains("REL"))) {
            cameraGrabState = I18n.t("不可: ") + candidate + I18n.t(" はスイッチ等も載っていて")
                    + I18n.t("転送できない（カメラアプリの設定でクイックボタンをOFFにして）");
            log("camera grab skipped: " + candidate + " also has " + types);
            return;
        }
        if (isHeld(candidate)) {
            grabWaitPath = candidate;
            cameraGrabState = I18n.t("待機中（キーが離されたら排他取得）");
            return;
        }
        if (shared) {
            if (SystemClock.elapsedRealtime() < fwdRetryAt) return; // keep last state
            String err = ensureForwarder(candidate, candidateKeys);
            if (err != null) {
                // don't respawn the tool every 30 s when it cannot work
                fwdRetryAt = SystemClock.elapsedRealtime() + 120000;
                cameraGrabState = I18n.t("不可: ") + candidate
                        + I18n.t(" は電源/音量等と共用で、uinput転送デバイスを")
                        + I18n.t("作れなかった: ") + err
                        + I18n.t("（カメラアプリの設定でクイックボタンをOFFにして）");
                log("camera grab skipped (shared, no uinput): " + err);
                return;
            }
            // a key may have gone down while the forwarder started
            if (isHeld(candidate)) {
                grabWaitPath = candidate;
                cameraGrabState = I18n.t("待機中（キーが離されたら排他取得）");
                return;
            }
        } else {
            stopForwarder();
        }
        grabWaitPath = null;
        String err = grabDeviceLocked(candidate, shared);
        if (err == null) {
            cameraGrabState = I18n.t("排他取得中 ") + candidate
                    + (shared ? I18n.t("（他キーはuinput転送、")
                            + I18n.t("Spruce 720-728は遮断）") : "")
                    + " keys=" + sortedKeys(candidateKeys);
            log("camera button grabbed " + candidate
                    + (shared ? " with uinput forwarding" : ""));
        } else {
            cameraGrabState = I18n.t("失敗 ") + candidate + ": " + err;
            log("camera grab failed " + candidate + ": " + err);
        }
    }

    private String sortedKeys(Set<Integer> kc) {
        if (kc == null) return "[]";
        java.util.List<Integer> sorted;
        synchronized (kc) { sorted = new java.util.ArrayList<>(kc); }
        Collections.sort(sorted);
        return sorted.toString();
    }

    /** Opens a second fd on the device and grabs through it; a dedicated
     *  thread reads the grabbed fd (forwarding + trigger detection) while
     *  the normal reader's fd simply receives nothing. Caller holds
     *  grabLock. */
    private String grabDeviceLocked(String path, boolean forward) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(path);
            String err = ioctlGrab(in.getFD());
            if (err != null) {
                try { in.close(); } catch (Exception ignored) {}
                return err;
            }
            // Events stamped before this were also delivered to Android
            // and to the normal reader: the grab thread drops them.
            grabStartUs = System.currentTimeMillis() * 1000L;
            grabIn = in;
            grabbedPath = path;
            cameraGrabbed = true;
            final FileInputStream fin = in;
            Thread t = new Thread(() -> grabReadLoop(path, fin, forward),
                    "ck-grab");
            t.setDaemon(true);
            t.start();
            return null;
        } catch (Exception e) {
            if (in != null) {
                try { in.close(); } catch (Exception ignored) {}
            }
            return String.valueOf(e);
        }
    }

    private void grabReadLoop(String path, FileInputStream in, boolean forward) {
        byte[] buf = new byte[24 * 64];
        StringBuilder frame = new StringBuilder();
        long started = SystemClock.elapsedRealtime();
        boolean forwardFailed = false;
        try {
            while (alive) {
                int n = in.read(buf);
                if (n <= 0) break;
                for (int o = 0; o + 24 <= n; o += 24) {
                    long tUs = s64(buf, o) * 1000000L + s64(buf, o + 8);
                    long g = grabStartUs;
                    if (tUs < g && g - tUs < 2000000L) continue;
                    int type = u16(buf, o + 16);
                    int code = u16(buf, o + 18);
                    int value = s32(buf, o + 20);
                    if (forward && !forwardEvent(frame, type, code, value)) {
                        // Keep draining this buffer through onKey: the
                        // events after the failed SYN are real presses
                        // and must not be dropped with the grab.
                        forwardFailed = true;
                    }
                    if (type == EV_KEY) onKey(path, code, value, false);
                }
                if (forwardFailed) break;
            }
        } catch (Exception e) {
            synchronized (grabLock) {
                if (grabIn == in) log("grab reader stopped " + path + ": " + e.getMessage());
            }
        } finally {
            boolean mine;
            synchronized (grabLock) {
                mine = grabIn == in;
                if (mine) releaseCameraGrabLocked();
            }
            if (mine && forwardFailed) {
                log("uinput forward failed; grab released (keys go direct)");
                stopForwarder();
            }
            if (mine && alive) {
                // retry later, not in a tight loop
                long wait = SystemClock.elapsedRealtime() - started < 5000 ? 5000 : 500;
                try {
                    timer.schedule(this::requestGrabSync, wait, TimeUnit.MILLISECONDS);
                } catch (RejectedExecutionException ignored) {}
            }
        }
    }

    /** Caller holds grabLock (or the service is going away). Closing the
     *  grabbing fd is what ends EVIOCGRAB. */
    private void releaseCameraGrabLocked() {
        cameraGrabbed = false;
        FileInputStream in = grabIn;
        grabIn = null;
        grabbedPath = null;
        if (in != null) {
            try { in.close(); } catch (Exception ignored) {}
        }
        releaseForwardedKeys();
    }

    // ---------- uinput forwarding (system "uinput -" tool) ----------

    private boolean isOwnForwardDevice(String path) {
        String ep = fwdEventPath;
        if (ep != null) return path.equals(ep);
        String name = deviceNames.get(path);
        if (name == null) return false;
        if (FORWARD_DEVICE_NAME.equals(name)) return isVirtualInput(path);
        // forwarder still starting: its node is not known yet
        String fn = fwdName;
        return fn != null && fn.equals(name) && !path.equals(fwdSourcePath)
                && isVirtualInput(path);
    }

    private static boolean isVirtualInput(String path) {
        try {
            String node = new File(path).getName();
            return new File("/sys/class/input/" + node + "/device")
                    .getCanonicalPath().contains("/devices/virtual/");
        } catch (Exception e) {
            return false;
        }
    }

    private static String readSys(String p) {
        try (BufferedReader r = new BufferedReader(new java.io.FileReader(p))) {
            String l = r.readLine();
            return l == null ? "" : l.trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static int sysHex(String p) {
        try { return Integer.parseInt(readSys(p), 16) & 0xffff; }
        catch (Exception e) { return 0; }
    }

    private static String jsonStr(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c >= 0x20) b.append(c);
        }
        return b.append('"').toString();
    }

    private boolean forwarderAlive(String path) {
        synchronized (fwdLock) {
            return fwdProc != null && fwdProc.isAlive() && path.equals(fwdForPath);
        }
    }

    /** Starts (or keeps) the forwarding device for the given node. The
     *  device copies the node's name and vendor/product, so Android picks
     *  the same key layout for it (with a made-up name, scan codes such as
     *  the Snap Key 735 had no mapping). Returns null on success. */
    private String ensureForwarder(String path, Set<Integer> keys) {
        if (forwarderAlive(path)) return null;
        stopForwarder();
        String bin = new File("/system/bin/uinput").exists()
                ? "/system/bin/uinput" : "uinput";
        String node = new File(path).getName();
        String name = deviceNames.get(path);
        if (name == null || name.isEmpty()) name = FORWARD_DEVICE_NAME;
        int vid = sysHex("/sys/class/input/" + node + "/device/id/vendor");
        int pid = sysHex("/sys/class/input/" + node + "/device/id/product");
        StringBuilder keyList = new StringBuilder();
        Set<Integer> forward;
        synchronized (keys) { forward = new java.util.TreeSet<>(keys); }
        forward.add(KEY_POWER);
        forward.add(KEY_VOLUMEUP);
        forward.add(KEY_VOLUMEDOWN);
        for (int code : forward) {
            if (isSpruceCode(code) || code <= 0 || code > 0x2ff) continue;
            if (keyList.length() > 0) keyList.append(',');
            keyList.append(code);
        }
        String register = "{\"id\":1,\"command\":\"register\",\"name\":"
                + jsonStr(name) + ",\"vid\":" + vid + ",\"pid\":" + pid
                + ",\"bus\":\"usb\",\"configuration\":["
                + "{\"type\":100,\"data\":[1]},"
                + "{\"type\":101,\"data\":[" + keyList + "]}]}\n";
        Set<String> before = listVirtualInputs();
        Process p = null;
        try {
            fwdName = name;
            fwdSourcePath = path;
            p = new ProcessBuilder(bin, "-").redirectErrorStream(true).start();
            final Process proc = p;
            Thread drain = new Thread(() -> drainForwarder(proc), "ck-uinput-out");
            drain.setDaemon(true);
            drain.start();
            java.io.OutputStream out = p.getOutputStream();
            out.write(register.getBytes("UTF-8"));
            out.flush();
            String evPath = null;
            long deadline = SystemClock.elapsedRealtime() + 3000;
            while (SystemClock.elapsedRealtime() < deadline && p.isAlive()) {
                evPath = findNewVirtualInput(before, name);
                if (evPath != null) break;
                Thread.sleep(20);
            }
            if (evPath == null) {
                String why = p.isAlive() ? "timeout" : "exit=" + p.exitValue();
                p.destroy();
                fwdName = null;
                return I18n.t("uinputツールで仮想デバイスを作れなかった（") + why + "）";
            }
            fwdEventPath = evPath;
            // let InputReader open the new node before anything is sent
            Thread.sleep(150);
            synchronized (fwdLock) {
                fwdProc = p;
                fwdOut = out;
                fwdForPath = path;
                fwdHeld.clear();
            }
            log("uinput forwarding device ready " + evPath + " name=\"" + name
                    + "\" vid=" + Integer.toHexString(vid)
                    + " pid=" + Integer.toHexString(pid));
            return null;
        } catch (Exception e) {
            if (p != null) p.destroy();
            fwdName = null;
            fwdEventPath = null;
            return String.valueOf(e);
        }
    }

    private void drainForwarder(Process proc) {
        int lines = 0;
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(proc.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (lines++ < 8) log("uinput: " + line);
            }
        } catch (Exception ignored) {}
        // The tool exited (EOF): if it was the live forwarder while the
        // device is grabbed, power/volume would be swallowed -> release.
        boolean current;
        synchronized (fwdLock) { current = fwdProc == proc; }
        if (current && alive) {
            log("uinput forwarder exited unexpectedly");
            synchronized (grabLock) {
                synchronized (fwdLock) {
                    if (fwdProc != proc) return;
                }
                if (cameraGrabbed) releaseCameraGrabLocked();
                stopForwarder();
            }
            try {
                timer.schedule(this::requestGrabSync, 3000, TimeUnit.MILLISECONDS);
            } catch (RejectedExecutionException ignored) {}
        }
    }

    private static Set<String> listVirtualInputs() {
        Set<String> out = new HashSet<>();
        String[] l = new File("/sys/devices/virtual/input").list();
        if (l != null) Collections.addAll(out, l);
        return out;
    }

    private static String findNewVirtualInput(Set<String> before, String name) {
        String[] l = new File("/sys/devices/virtual/input").list();
        if (l == null) return null;
        for (String d : l) {
            if (before.contains(d) || !d.startsWith("input")) continue;
            String base = "/sys/devices/virtual/input/" + d;
            if (!name.equals(readSys(base + "/name"))) continue;
            String[] sub = new File(base).list();
            if (sub == null) continue;
            for (String e : sub) {
                if (e.startsWith("event")) return "/dev/input/" + e;
            }
        }
        return null;
    }

    private void stopForwarder() {
        Process p;
        java.io.OutputStream out;
        synchronized (fwdLock) {
            p = fwdProc;
            out = fwdOut;
            fwdProc = null;
            fwdOut = null;
            fwdForPath = null;
            fwdHeld.clear();
        }
        fwdName = null;
        fwdEventPath = null;
        // EOF makes the tool unregister the device; the kernel then
        // releases any key still held on it.
        if (out != null) {
            try { out.close(); } catch (Exception ignored) {}
        }
        if (p != null) {
            try {
                if (!p.waitFor(500, TimeUnit.MILLISECONDS)) p.destroy();
            } catch (InterruptedException e) {
                p.destroy();
            }
        }
    }

    /** Grab thread only. Buffers one evdev frame and sends it as one
     *  inject command on SYN_REPORT. Spruce codes are swallowed (that is
     *  what stops the stock shutter/zoom/camera launch); only keys are
     *  forwarded. Returns false when the forwarder is gone. */
    private boolean forwardEvent(StringBuilder frame, int type, int code, int value) {
        if (type == EV_KEY) {
            if (isSpruceCode(code)) return true;
            frame.append(type).append(',').append(code).append(',')
                 .append(value).append(',');
            synchronized (fwdLock) {
                if (value == 0) fwdHeld.remove(code);
                else fwdHeld.add(code);
            }
            return true;
        }
        if (type != EV_SYN || code != 0 || frame.length() == 0) return true;
        frame.append("0,0,0");
        String cmd = "{\"id\":1,\"command\":\"inject\",\"events\":["
                + frame + "]}\n";
        frame.setLength(0);
        synchronized (fwdLock) {
            if (fwdOut == null || fwdProc == null || !fwdProc.isAlive()) {
                return false;
            }
            try {
                fwdOut.write(cmd.getBytes("UTF-8"));
                fwdOut.flush();
                return true;
            } catch (Exception e) {
                log("uinput forward failed: " + e.getMessage());
                return false;
            }
        }
    }

    /** On ungrab while a forwarded key is still down, Android would see
     *  its UP on the real node (never pressed there) and keep the
     *  forwarded copy held: send the UPs ourselves. */
    private void releaseForwardedKeys() {
        synchronized (fwdLock) {
            if (fwdHeld.isEmpty()) return;
            StringBuilder ev = new StringBuilder();
            for (int c : fwdHeld) ev.append("1,").append(c).append(",0,");
            fwdHeld.clear();
            if (fwdOut == null) return;
            try {
                fwdOut.write(("{\"id\":1,\"command\":\"inject\",\"events\":["
                        + ev + "0,0,0]}\n").getBytes("UTF-8"));
                fwdOut.flush();
            } catch (Exception ignored) {}
        }
    }

    /** EVIOCGRAB through libcore's ioctlInt(fd, cmd), which passes a
     *  pointer (non-NULL = grab). Older releases take a third
     *  MutableInt/Int32Ref argument, also passed by pointer. */
    private String ioctlGrab(FileDescriptor fd) {
        if (fd == null) return "fd null";
        try {
            Class<?> libcore = Class.forName("libcore.io.Libcore");
            Object os = libcore.getField("os").get(null);
            for (Method m : os.getClass().getMethods()) {
                if (!m.getName().equals("ioctlInt")) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 2 && pt[0] == FileDescriptor.class
                        && pt[1] == int.class) {
                    m.invoke(os, fd, EVIOCGRAB);
                    return null;
                }
                if (pt.length == 3 && pt[0] == FileDescriptor.class
                        && pt[1] == int.class) {
                    Object ref = pt[2].getConstructor(int.class).newInstance(0);
                    m.invoke(os, fd, EVIOCGRAB, ref);
                    return null;
                }
            }
            return "ioctlInt not found";
        } catch (Exception e) {
            Throwable c = e.getCause() != null ? e.getCause() : e;
            return String.valueOf(c);
        }
    }

    // ---------- hardware keys ----------

    private static final class KeyState {
        long downAt = 0;
        long firstDownAt = 0; // first press of a single/double/triple sequence
        long lastUpAt = 0;
        boolean longFired = false;
        boolean singlePending = false;
        boolean secondPress = false;
        boolean doubleFired = false;
        boolean singleFiredOnDown = false;
        // v0.4.0: triple press + chord suppression
        int pendingCount = 0; // completed presses waiting for the next
        boolean thirdPress = false;
        boolean tripleFired = false;
        boolean chordConsumed = false;
        int token = 0;
        // v0.5.0 camera_long via 721/727 hold: resolution deferred
        // while the button is still held ("single"/"double"/
        // "pendingSingle"), so a hold cannot also fire the single.
        String deferredKind = null;
        boolean rampActive = false;
    }

    // Codes currently held (any device, incl. logcat-sourced Snap),
    // for chord detection.
    private final Map<Integer, Long> heldCodes = new ConcurrentHashMap<>();
    private final Map<String, Long> lastSlideAt = new ConcurrentHashMap<>();

    /** Chord trigger for a pair of codes, or null. */
    private String chordFor(int a, int b) {
        int lo = Math.min(a, b), hi = Math.max(a, b);
        if (lo == KEY_VOLUMEUP && hi == codeSnap) return "chord_snap_vol_up";
        if (lo == KEY_VOLUMEDOWN && hi == codeSnap) return "chord_snap_vol_down";
        if (lo == KEY_VOLUMEUP && hi == codeCamera) return "chord_vol_up_camera";
        if (lo == KEY_VOLUMEDOWN && hi == codeCamera) {
            return "chord_vol_down_camera";
        }
        if (lo == KEY_VOLUMEUP && hi == KEY_POWER) {
            return "chord_power_vol_up";
        }
        return null;
    }

    private final Map<Integer, KeyState> keyStates = new HashMap<>();
    private final Map<Integer, Long> spruceDownAt = new ConcurrentHashMap<>();
    // Camera-control hold episode (v0.5.0): 723 never arrives on the
    // target device, and 722 is only a short pulse, so camera_long
    // is judged from how long 721 (hard press) / 727 (finger detect)
    // stay down after a real press (721 or 722). Guarded by the
    // KeyState(722) lock where noted; token cancels stale timers.
    private long cameraHoldPressAt = 0;
    private int cameraHoldToken = 0;

    private String prefixFor(int code) {
        if (code == KEY_POWER) return "power";
        if (code == KEY_VOLUMEUP) return "vol_up";
        if (code == KEY_VOLUMEDOWN) return "vol_down";
        if (code == codeSnap) return "snap";
        if (code == codeCamera) return "camera";
        return null;
    }

    /** True when the trigger can fire in some situation: a non-"none"
     *  default action, or any per-app / per-context override. The
     *  single/double/triple waiting logic, the camera grab and the
     *  power-gesture suppression all key off this, so an override-only
     *  assignment must count. */
    private boolean assigned(String triggerId) {
        if (!"none".equals(actions.optString(triggerId, "none"))) return true;
        return overrideAssigned(appOverrides, triggerId)
                || overrideAssigned(contextOverrides, triggerId);
    }

    private static boolean overrideAssigned(JSONObject root, String triggerId) {
        java.util.Iterator<String> it = root.keys();
        while (it.hasNext()) {
            JSONObject inner = root.optJSONObject(it.next());
            if (inner != null && inner.has(triggerId)
                    && !"none".equals(inner.optString(triggerId, "none"))) {
                return true;
            }
        }
        return false;
    }

    /** True when the trigger's macro contains this action. */
    private boolean macroContains(String triggerId, String action) {
        for (String step : macroSteps(triggerId)) {
            if (action.equals(step)) return true;
        }
        return false;
    }

    private java.util.List<String> macroSteps(String triggerId) {
        java.util.List<String> out = new java.util.ArrayList<>();
        JSONArray steps = macros.optJSONArray(triggerId);
        if (steps != null) {
            for (int i = 0; i < steps.length(); i++) {
                out.add(steps.optString(i, ""));
            }
        }
        return out;
    }

    /** True when the trigger's default or any override is this action
     *  (a macro containing the action also counts). */
    private boolean anyActionIs(String triggerId, String action) {
        if (action.equals(actions.optString(triggerId, "none"))) return true;
        if (macroContains(triggerId, action)
                && ("macro".equals(actions.optString(triggerId, "none"))
                        || overrideActionIs(appOverrides, triggerId, "macro")
                        || overrideActionIs(contextOverrides, triggerId, "macro"))) {
            return true;
        }
        return overrideActionIs(appOverrides, triggerId, action)
                || overrideActionIs(contextOverrides, triggerId, action);
    }

    private static boolean overrideActionIs(JSONObject root, String triggerId,
                                            String action) {
        java.util.Iterator<String> it = root.keys();
        while (it.hasNext()) {
            JSONObject inner = root.optJSONObject(it.next());
            if (inner != null && action.equals(inner.optString(triggerId, ""))) {
                return true;
            }
        }
        return false;
    }

    private KeyState stateFor(int code) {
        synchronized (keyStates) {
            return keyStates.computeIfAbsent(code, k -> new KeyState());
        }
    }

    /** Spruce codes that are not a press of the button (touch, light
     *  touch, slide): never usable as the camera trigger code. */
    private static boolean isSpruceNonPress(int code) {
        return code == 720 || code == 725 || code == 726 || code == 727;
    }

    /** 721/727 still down (finger still on the camera control). */
    private boolean cameraHoldActive() {
        long now = SystemClock.elapsedRealtime();
        Long a = spruceDownAt.get(721);
        Long b = spruceDownAt.get(727);
        // A missed UP must not look like a forever hold.
        return (a != null && now - a < 5000) || (b != null && now - b < 5000);
    }

    /** A real camera-control press started (721 hard press or 722
     *  short press): arm the camera_long hold timer. 727 alone
     *  (finger resting, no press) never arms it. */
    private void armCameraHold(long now, int sourceCode) {
        if (codeCamera != 722 || !assigned("camera_long")) return;
        KeyState st = stateFor(722);
        final int token;
        final long pressAt;
        synchronized (st) {
            if (cameraHoldPressAt != 0) return; // episode already armed
            cameraHoldPressAt = now;
            pressAt = now;
            token = ++cameraHoldToken;
        }
        log("camera hold armed via code=" + sourceCode
                + " (721/727 hold judgement, longMs=" + longMs + ")");
        if (mayFireCts("camera_long")) {
            synchronized (st) {
                if (!st.rampActive) {
                    st.rampActive = true;
                    emitHoldRamp("camera_long", true, longMs);
                }
            }
        }
        timer.schedule(() -> {
            synchronized (st) {
                if (cameraHoldToken != token || cameraHoldPressAt != pressAt) return;
                if (!cameraHoldActive()) {
                    cameraHoldPressAt = 0;
                    if (st.rampActive) {
                        st.rampActive = false;
                        emitHoldRamp("camera_long", false, 0);
                    }
                    return; // released; UP path resolves
                }
                if (st.longFired || st.chordConsumed) return;
                if (!assigned("camera_long")) return;
                st.longFired = true;
                if (st.rampActive) {
                    st.rampActive = false;
                    emitHoldRamp("camera_long", false, 0);
                }
                st.deferredKind = null;
                st.singlePending = false;
                st.pendingCount = 0;
                st.secondPress = false;
                st.token++;
                cameraGestureUntil = SystemClock.elapsedRealtime() + 400;
            }
            log("camera_long fired via 721/727 hold (held>="
                    + longMs + "ms, no 723)");
            emitKeyEvent("camera hold -> camera_long fired (721/727 hold)");
            fireTrigger("camera_long", pressAt);
        }, longMs, TimeUnit.MILLISECONDS);
    }

    /** 721/727 released: if the hold episode is over, resolve a
     *  deferred single/double (short press) now. */
    private void maybeEndCameraHold(long now) {
        if (codeCamera != 722 || cameraHoldActive()) return;
        KeyState st = stateFor(722);
        String kind;
        long pressAt;
        synchronized (st) {
            if (cameraHoldPressAt == 0 && st.deferredKind == null) return;
            cameraHoldPressAt = 0;
            cameraHoldToken++; // cancel the hold timer
            kind = st.deferredKind;
            st.deferredKind = null;
            if (st.rampActive) {
                st.rampActive = false;
                emitHoldRamp("camera_long", false, 0);
            }
            pressAt = st.firstDownAt != 0 ? st.firstDownAt : now;
            if (st.longFired) kind = null;
        }
        if (kind == null) return;
        log("camera hold released early -> deferred " + kind);
        if ("double".equals(kind)) {
            if (assigned("camera_double")) {
                cameraDoubleFiredAt = now;
                fireTrigger("camera_double", pressAt);
            } else if (assigned("camera_single")) {
                fireTrigger("camera_single", pressAt);
            }
        } else if ("pendingSingle".equals(kind)) {
            // Double-press may still follow: start the usual wait.
            final int token;
            synchronized (st) {
                st.singlePending = true;
                st.pendingCount = 1;
                st.lastUpAt = now;
                token = ++st.token;
            }
            timer.schedule(() -> {
                synchronized (st) {
                    if (st.token != token || st.pendingCount != 1) return;
                    st.pendingCount = 0;
                    st.singlePending = false;
                }
                if (assigned("camera_single")) {
                    fireTrigger("camera_single", pressAt);
                }
            }, doubleMs, TimeUnit.MILLISECONDS);
        } else if (assigned("camera_single")) {
            fireTrigger("camera_single", pressAt);
        }
    }

    private void onKey(String path, int code, int value, boolean fromTouch) {
        if (value != 0 && value != 1) return;
        boolean touchKey = fromTouch || (code >= 0x140 && code <= 0x14f);
        boolean raw = !touchKey && !"logcat".equals(path);
        long now = SystemClock.elapsedRealtime();
        if (raw) {
            Map<Integer, Long> h = heldKeys.computeIfAbsent(path,
                    k -> new ConcurrentHashMap<>());
            if (value == 1) {
                h.put(code, now);
            } else {
                h.remove(code);
                // a grab that waited for this key to be released
                if (path.equals(grabWaitPath) && h.isEmpty()) requestGrabSync();
            }
        }
        if (value == 1 && raw) {
            // Learn the device -> codes mapping from live presses too,
            // so grab detection works even if getevent parsing misses
            // a label on some build.
            Set<Integer> kc = deviceKeyCodes.get(path);
            if (kc != null && kc.add(code)) {
                refreshDeviceLine(path);
                if (code == codeCamera) requestGrabSync();
            }
            String name = spruceName(code);
            if (name != null) {
                if (isSpruceCode(code)) spruceDownAt.put(code, now);
                log("key down code=" + code + " " + name
                        + " (" + path + (path.equals(grabbedPath) ? " grabbed" : "")
                        + ")");
            }
        } else if (value == 0 && raw && isSpruceCode(code)) {
            // How long the driver holds each synthesized code down: tells
            // whether 722 is a real hold or an instant pulse.
            Long d = spruceDownAt.remove(code);
            log("key up code=" + code + " " + spruceName(code)
                    + (d != null ? " held=" + (now - d) + "ms" : ""));
        }
        if (raw) {
            String pf = prefixFor(code);
            emitKeyEvent("code=" + code
                    + (keyName(code).isEmpty() ? "" : " " + keyName(code))
                    + (value == 1 ? " DOWN" : " UP")
                    + " dev=" + deviceLabel(path)
                    + " -> " + (pf != null ? pf + " judgement"
                            : code == 723 || code == 724 ? "camera gesture"
                            : code == 720 || code == 725 || code == 726
                                    ? "camera slide/half"
                            : code == 721 || code == 727
                                    ? "camera hold tracking"
                            : "unassigned code"));
        }
        String armedTarget = learnTarget;
        if (value == 1 && armedTarget != null && !touchKey) {
            if (now - learnArmedAt > 30000) {
                learnTarget = null;
                log("learn expired");
            } else if (("snap".equals(armedTarget) && isSpruceCode(code))
                    || ("camera".equals(armedTarget)
                            && ((code >= 735 && code <= 738)
                                || isSpruceNonPress(code)))) {
                // Wrong button pressed during learning (e.g. camera
                // 722 while learning Snap), or the camera control's
                // touch/slide codes that arrive before the press code:
                // keep waiting instead of consuming the learn slot.
                log("learn ignored " + code + " " + spruceName(code)
                        + " for " + armedTarget);
            } else {
                learnTarget = null;
                log("learned " + armedTarget + " code=" + code + " (" + path + ")");
                IActionCallback cb = callback;
                if (cb != null) {
                    try { cb.onLearned(armedTarget, code); } catch (RemoteException ignored) {}
                }
                return;
            }
        }
        // Camera control: the driver reports long press and double click
        // as their own codes (723 / 724) instead of holding or repeating
        // 722, so camera_long / camera_double never fired from 722 alone.
        if (codeCamera == 722 && (code == 723 || code == 724) && raw) {
            if (value == 1) onSpruceGesture(code, now);
            return;
        }
        // Camera hold tracking (v0.5.0): 721 hard press arms the
        // camera_long hold timer; releasing 721+727 ends the episode
        // and resolves a deferred short press. 727 alone (finger
        // resting) does not arm, so it cannot fire camera_long.
        if (codeCamera == 722 && raw && (code == 721 || code == 727)) {
            if (value == 1 && code == 721) armCameraHold(now, code);
            if (value == 0) maybeEndCameraHold(now);
            return;
        }
        // Slide / half-press (720/725/726): own triggers since v0.4.0.
        // 727 (finger detect) and 728 stay non-triggers. These fire
        // from the grabbed fd too, because onKey is the shared path.
        // Direction of 725/726 is from the Spruce code names and is
        // not yet verified on device; the log line names both.
        if (codeCamera == 722 && raw
                && (code == 720 || code == 725 || code == 726)) {
            if (value == 1) {
                String trig = code == 725 ? "camera_slide_up"
                        : code == 726 ? "camera_slide_down" : "camera_half";
                if (assigned(trig)) {
                    Long last = lastSlideAt.get(trig);
                    if (last == null || now - last >= 80) {
                        lastSlideAt.put(trig, now);
                        log("camera slide/half code=" + code + " "
                                + spruceName(code) + " -> " + trig);
                        fireTrigger(trig, now);
                    }
                }
            }
            return;
        }
        String prefix = prefixFor(code);
        if (prefix == null) {
            if (value == 1 && !touchKey && spruceName(code) == null) {
                log("key down code=" + code + " (" + path + ")");
            }
            return;
        }
        if ("camera".equals(prefix) && now < cameraGestureUntil) {
            // trailing 722 of a gesture already handled via 723/724
            if (value == 1) log("camera press ignored (part of handled gesture)");
            else synchronized (heldCodes) { heldCodes.remove(code); }
            return;
        }
        // Only record raw /dev/input timestamp so logcat ACTION_UP isn't dropped
        if ("snap".equals(prefix) && !"logcat".equals(path)) {
            lastSnapInputAt = now;
        }
        KeyState st = stateFor(code);
        if (value == 1 && "camera".equals(prefix)) armCameraHold(now, code);
        if (value == 1 && "power".equals(prefix)) {
            // A fresh power press cancels any wake guard still
            // watching the previous long press, so an intentional
            // short press to sleep is never fought.
            powerLongWakeGen++;
            powerLongReleaseAt = 0;
        }
        if (value == 1) {
            // Chord: this key went down while a partner key is held.
            // Fires on the second key's DOWN; both keys' own
            // single/double/long judgement is suppressed from here
            // (anything already fired cannot be taken back).
            String chord = null;
            int chordPartner = -1;
            synchronized (heldCodes) {
                for (Map.Entry<Integer, Long> e : heldCodes.entrySet()) {
                    int other = e.getKey();
                    if (other == code) continue;
                    // A missed UP (reader restart) must not leave a
                    // phantom held key that chords forever.
                    if (now - e.getValue() > 10000) {
                        heldCodes.remove(other);
                        continue;
                    }
                    String c = chordFor(code, other);
                    if (c != null && assigned(c)) { chord = c; chordPartner = other; break; }
                }
                heldCodes.put(code, now);
            }
            if (chord != null) {
                KeyState other = stateFor(chordPartner);
                String otherPrefix = prefixFor(chordPartner);
                synchronized (st) {
                    st.chordConsumed = true;
                    st.downAt = now;
                    st.pendingCount = 0;
                    st.singlePending = false;
                    st.secondPress = false;
                    st.thirdPress = false;
                    st.token++;
                }
                synchronized (other) {
                    other.chordConsumed = true;
                    other.pendingCount = 0;
                    other.singlePending = false;
                    other.secondPress = false;
                    other.thirdPress = false;
                    other.deferredKind = null;
                    other.token++;
                    if (other.rampActive) {
                        other.rampActive = false;
                        emitHoldRamp(otherPrefix != null ? otherPrefix + "_long" : "chord", false, 0);
                    }
                }
                synchronized (st) {
                    st.deferredKind = null;
                    if (st.rampActive) {
                        st.rampActive = false;
                        emitHoldRamp(prefix + "_long", false, 0);
                    }
                }
                log("chord " + chord + " (codes " + chordPartner + "+" + code + ")");
                fireTrigger(chord, now);
                return;
            }
            boolean firePowerDoubleNow = false;
            boolean fireSingleNow = false;
            boolean fireTripleNow = false;
            boolean snapshotWallet = false;
            boolean hasDouble = assigned(prefix + "_double");
            boolean hasTriple = assigned(prefix + "_triple");
            boolean hasLong = assigned(prefix + "_long");
            synchronized (st) {
                st.downAt = now;
                st.longFired = false;
                st.doubleFired = false;
                st.tripleFired = false;
                st.singleFiredOnDown = false;
                st.chordConsumed = false;
                if (st.pendingCount == 2 && now - st.lastUpAt <= doubleMs) {
                    st.pendingCount = 0;
                    st.singlePending = false;
                    st.token++;
                    st.secondPress = false;
                    st.thirdPress = true;
                    // Triple fires on the third DOWN (for power this
                    // also races the wallet gesture least).
                    st.tripleFired = true;
                    fireTripleNow = true;
                    if ("power".equals(prefix)) {
                        log("power_triple third press down"
                                + " (wallet guard applies in doFire)");
                    }
                } else if (st.pendingCount == 1 && now - st.lastUpAt <= doubleMs) {
                    st.pendingCount = 0;
                    st.singlePending = false;
                    st.token++;
                    st.secondPress = true;
                    st.thirdPress = false;
                    // Power double-press races the system wallet/camera
                    // gesture, which fires on the second press itself.
                    // Firing on DOWN (not UP) plus handling the camera
                    // launch in this shell process is what keeps the
                    // wallet from flashing in front first. With a
                    // triple assigned we must wait for a possible
                    // third press, so the double is confirmed on
                    // release + timeout instead (only then).
                    if ("power".equals(prefix) && hasDouble && !hasTriple) {
                        st.doubleFired = true;
                        firePowerDoubleNow = true;
                    }
                } else {
                    st.pendingCount = 0;
                    st.secondPress = false;
                    st.thirdPress = false;
                    st.firstDownAt = now;
                    // First press of a possible double/triple: record
                    // the wallet state now, before the second press
                    // can launch it (see walletSnap* fields).
                    if ("power".equals(prefix) && (hasDouble || hasTriple)) {
                        snapshotWallet = true;
                    }
                    // Nothing to tell apart (no double/triple/long
                    // assigned): fire on DOWN instead of waiting for
                    // the release.
                    if (!hasDouble && !hasTriple && !hasLong
                            && assigned(prefix + "_single")) {
                        st.singleFiredOnDown = true;
                        fireSingleNow = true;
                    }
                }
            }
            long pressAt;
            synchronized (st) { pressAt = st.firstDownAt != 0 ? st.firstDownAt : now; }
            if (snapshotWallet) snapshotWalletState(now);
            if (fireTripleNow) fireTrigger(prefix + "_triple", pressAt);
            if (firePowerDoubleNow) fireTrigger("power_double", pressAt);
            if (fireSingleNow) fireTrigger(prefix + "_single", pressAt);
            if (!hasLong || fireTripleNow) return;
            if (mayFireCts(prefix + "_long")) {
                boolean startRamp;
                synchronized (st) {
                    startRamp = !st.rampActive;
                    st.rampActive = true;
                }
                if (startRamp) emitHoldRamp(prefix + "_long", true, longMs);
            }
            final long myDown = now;
            timer.schedule(() -> {
                boolean firstTapToo;
                synchronized (st) {
                    if (st.downAt != myDown || st.longFired || st.doubleFired
                            || st.tripleFired || st.chordConsumed) return;
                    if (!assigned(prefix + "_long")) return;
                    st.longFired = true;
                    if (st.rampActive) {
                        st.rampActive = false;
                        emitHoldRamp(prefix + "_long", false, 0);
                    }
                    firstTapToo = st.secondPress;
                    st.secondPress = false;
                    st.pendingCount = 0;
                }
                long pressAt2;
                synchronized (st) { pressAt2 = st.firstDownAt != 0 ? st.firstDownAt : myDown; }
                if (firstTapToo && assigned(prefix + "_single")) {
                    fireTrigger(prefix + "_single", pressAt2);
                }
                fireTrigger(prefix + "_long", pressAt2);
            }, longMs, TimeUnit.MILLISECONDS);
        } else {
            synchronized (heldCodes) { heldCodes.remove(code); }
            synchronized (st) {
                // Camera: 722 pulses up early while 721/727 keep the
                // hold (and the ramp) going until camera_long fires
                // or the hold is released (maybeEndCameraHold stops).
                boolean keepRamp = "camera".equals(prefix)
                        && assigned("camera_long") && cameraHoldActive();
                if (st.rampActive && !keepRamp) {
                    st.rampActive = false;
                    emitHoldRamp(prefix + "_long", false, 0);
                }
            }
            String fire = null;
            synchronized (st) {
                if (st.chordConsumed) {
                    st.chordConsumed = false;
                    st.downAt = 0;
                    st.secondPress = false;
                    st.thirdPress = false;
                    return;
                }
                if (st.downAt == 0) return;
                boolean wasLong = st.longFired;
                boolean wasDouble = st.doubleFired;
                boolean wasTriple = st.tripleFired;
                boolean wasInstant = st.singleFiredOnDown;
                st.doubleFired = false;
                st.tripleFired = false;
                st.singleFiredOnDown = false;
                st.downAt = 0;
                if (wasLong || wasDouble || wasTriple || wasInstant) {
                    if (wasLong && "power".equals(prefix)) {
                        powerLongReleaseAt = now;
                    }
                    st.secondPress = false;
                    st.thirdPress = false;
                    return;
                }
                boolean hasDouble = assigned(prefix + "_double");
                boolean hasTriple = assigned(prefix + "_triple");
                // Camera: 722 is a short pulse while 721/727 stay
                // down for the whole hold. Defer the single/double
                // resolution until the hold ends (maybeEndCameraHold)
                // or the hold timer fires camera_long -- otherwise
                // the single fires first and the long double-fires.
                if ("camera".equals(prefix) && assigned("camera_long")
                        && cameraHoldActive() && !st.thirdPress) {
                    st.deferredKind = st.secondPress
                            ? (hasDouble ? "double" : "single")
                            : (hasDouble || hasTriple)
                                    ? "pendingSingle" : "single";
                    st.secondPress = false;
                    log("camera press deferred (" + st.deferredKind
                            + ") while 721/727 held");
                    // Safety net: a missed 721/727 UP must not leave
                    // the deferred press unresolved forever.
                    timer.schedule(() -> {
                        synchronized (st) {
                            if (st.deferredKind == null) return;
                        }
                        if (!cameraHoldActive()) {
                            maybeEndCameraHold(
                                    SystemClock.elapsedRealtime());
                        }
                    }, longMs + 1000, TimeUnit.MILLISECONDS);
                    return;
                }
                if (st.thirdPress) {
                    // Triple already fired on DOWN.
                    st.thirdPress = false;
                } else if (st.secondPress) {
                    st.secondPress = false;
                    if (hasTriple) {
                        // Wait for a possible third press; confirm the
                        // double (or single fallback) on timeout.
                        st.pendingCount = 2;
                        st.lastUpAt = now;
                        final int token = ++st.token;
                        timer.schedule(() -> {
                            synchronized (st) {
                                if (st.token != token || st.pendingCount != 2) return;
                                st.pendingCount = 0;
                            }
                            long pressAt;
                            synchronized (st) { pressAt = st.firstDownAt; }
                            if (assigned(prefix + "_double")) {
                                if ("camera".equals(prefix)) {
                                    cameraDoubleFiredAt = SystemClock.elapsedRealtime();
                                }
                                fireTrigger(prefix + "_double", pressAt);
                            } else if (assigned(prefix + "_single")) {
                                fireTrigger(prefix + "_single", pressAt);
                            }
                        }, doubleMs, TimeUnit.MILLISECONDS);
                    } else if (hasDouble) {
                        fire = prefix + "_double";
                        if ("camera".equals(prefix)) cameraDoubleFiredAt = now;
                    } else if (assigned(prefix + "_single")) {
                        fire = prefix + "_single";
                    }
                } else if (!hasDouble && !hasTriple) {
                    if (assigned(prefix + "_single")) fire = prefix + "_single";
                } else {
                    st.singlePending = true;
                    st.pendingCount = 1;
                    st.lastUpAt = now;
                    final int token = ++st.token;
                    timer.schedule(() -> {
                        synchronized (st) {
                            if (st.token != token || st.pendingCount != 1) return;
                            st.pendingCount = 0;
                            st.singlePending = false;
                        }
                        if (assigned(prefix + "_single")) {
                            long pressAt;
                            synchronized (st) { pressAt = st.firstDownAt; }
                            fireTrigger(prefix + "_single", pressAt);
                        }
                    }, doubleMs, TimeUnit.MILLISECONDS);
                }
            }
            if (fire != null) {
                long pressAt;
                synchronized (st) { pressAt = st.firstDownAt; }
                fireTrigger(fire, pressAt);
            }
        }
    }

    /** 723 (long) / 724 (double) from the camera control driver. */
    private void onSpruceGesture(int code, long now) {
        String trig = code == 723 ? "camera_long" : "camera_double";
        KeyState st = stateFor(722);
        synchronized (st) {
            if (st.chordConsumed) return;
            if (code == 724 && now - cameraDoubleFiredAt < 700) return; // already via two 722s
            if (code == 723 && st.longFired) return;                     // already via hold timer
            if (!assigned(trig)) return;
            // cancel the single still waiting for a second press, and
            // keep the 722 release of this same press from firing
            st.singlePending = false;
            st.deferredKind = null;
            cameraHoldPressAt = 0;
            cameraHoldToken++;
            if (st.rampActive) {
                st.rampActive = false;
                emitHoldRamp("camera_long", false, 0);
            }
            st.token++;
            st.secondPress = false;
            if (st.downAt != 0) {
                if (code == 723) st.longFired = true;
                else st.doubleFired = true;
            }
            if (code == 724) cameraDoubleFiredAt = now;
            cameraGestureUntil = now + 400;
        }
        log("camera gesture " + spruceName(code) + " -> " + trig
                + " (driver code route)");
        emitKeyEvent("camera gesture code=" + code + " -> " + trig + " fired");
        fireTrigger(trig, now);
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
        // Some OEM builds (OriginOS confirmed) silently ignore
        // `settings put`; writing through the settings provider as well
        // makes the value stick there too. Harmless where put works.
        shell("settings put secure " + key + " " + value + "; "
                + "content insert --uri content://settings/secure"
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
        // A triple press passes through a double press on the way, so
        // it needs the same system-gesture suppression (and wallet
        // guard) as power_double.
        boolean need = assigned("power_double") || assigned("power_triple");
        String action = !need ? "none"
                : (anyActionIs("power_double", "camera")
                        || anyActionIs("power_triple", "camera"))
                        ? "camera"
                        : actions.optString("power_double", "none");
        if ("none".equals(action) && !need) {
            restorePowerDoubleGestureLocked();
            return;
        }
        if ("none".equals(action)) action = "power_triple";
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
        // wallet guard started in doFire (startWalletGuard).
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
        savePowerOriginals();
        log("power_double system gesture suppressed (action=" + action + ")");
    }

    private void savePowerOriginals() {
        try {
            JSONObject o = new JSONObject();
            o.put("action", powerGestureAppliedFor);
            o.put("targetChanged", powerGestureTargetChanged);
            o.put("enabled", origGestureEnabled == null ? "" : origGestureEnabled);
            o.put("target", origGestureTarget == null ? "" : origGestureTarget);
            o.put("cameraDisabled",
                    origCameraGestureDisabled == null ? "" : origCameraGestureDisabled);
            o.put("lockscreenWallet",
                    origLockscreenShowWallet == null ? "" : origLockscreenShowWallet);
            try (FileOutputStream out = new FileOutputStream(POWER_ORIG_FILE)) {
                out.write(o.toString().getBytes("UTF-8"));
            }
        } catch (Exception e) {
            log("power gesture originals not saved: " + e.getMessage());
        }
    }

    /** A previous instance died (crash, Shizuku restart, reboot) with the
     *  gesture still suppressed: take over its originals instead of
     *  reading back our own suppressed values. */
    private synchronized void loadPowerOriginals() {
        File f = new File(POWER_ORIG_FILE);
        if (!f.exists()) return;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 8192)];
            int n = in.read(b);
            JSONObject o = new JSONObject(new String(b, 0, Math.max(n, 0), "UTF-8"));
            powerGestureAppliedFor = o.optString("action", "camera");
            powerGestureTargetChanged = o.optBoolean("targetChanged", false);
            origGestureEnabled = o.optString("enabled", "");
            origGestureTarget = o.optString("target", "");
            origCameraGestureDisabled = o.optString("cameraDisabled", "");
            origLockscreenShowWallet = o.optString("lockscreenWallet", "");
            log("power gesture originals restored from previous run: enabled="
                    + origGestureEnabled + " target=" + origGestureTarget
                    + " lockscreenWallet=" + origLockscreenShowWallet);
        } catch (Exception e) {
            log("power gesture originals unreadable: " + e.getMessage());
        }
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
        new File(POWER_ORIG_FILE).delete();
        log("power_double system gesture restored");
    }

    // ---------- trigger dispatch & foreground app exclusion ----------

    /** Package of the front task. A direct binder call (~1 ms) instead of
     *  spawning dumpsys (hundreds of ms, which every trigger paid when an
     *  excluded app was set, and the wallet guard paid per check). */
    private String foregroundPackage() {
        if (!fastFgBroken) {
            try {
                Object am = amService;
                Method gt = getTasksMethod;
                if (am == null || gt == null) {
                    am = Class.forName("android.app.ActivityManager")
                            .getMethod("getService").invoke(null);
                    gt = am.getClass().getMethod("getTasks", int.class);
                    amService = am;
                    getTasksMethod = gt;
                }
                java.util.List<?> tasks = (java.util.List<?>) gt.invoke(am, 1);
                if (tasks != null && !tasks.isEmpty()) {
                    Object info = tasks.get(0);
                    Object top = info.getClass().getField("topActivity").get(info);
                    if (top instanceof android.content.ComponentName) {
                        return ((android.content.ComponentName) top).getPackageName();
                    }
                }
                throw new IllegalStateException("no task info");
            } catch (Throwable t) {
                fastFgBroken = true;
                Throwable c = t.getCause() != null ? t.getCause() : t;
                log("fast foreground lookup unavailable (dumpsys fallback): " + c);
            }
        }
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
        fireTrigger(triggerId, SystemClock.elapsedRealtime());
    }

    private void fireTrigger(String triggerId, long pressAt) {
        final long queuedAt = SystemClock.elapsedRealtime();
        final long press = pressAt != 0 ? pressAt : queuedAt;
        try {
            dispatcher.execute(() -> doFire(triggerId, queuedAt, press));
        } catch (RejectedExecutionException ignored) {}
    }

    private void notifyApp(String triggerId, String action, boolean handled) {
        IActionCallback cb = callback;
        if (cb != null) {
            try {
                cb.onTrigger(triggerId, action, handled);
            } catch (RemoteException e) {
                log("app callback failed: " + e);
            }
        } else if (!handled) {
            log("no app callback; action dropped: " + triggerId);
        }
    }

    /** Resolved action + where it came from. */
    private static final class Resolved {
        final String action;
        final String source; // default / app / screen_off / landscape / charging
        final String fg;
        Resolved(String a, String src, String fg) {
            action = a; source = src; this.fg = fg;
        }
    }

    /** Priority: per-app override > screen-off > landscape >
     *  time_range > bluetooth > wifi > charging > default. The
     *  foreground package is only looked up when an app override or
     *  the excluded list could matter. */
    private boolean inTimeRange() {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        int now = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60
                + cal.get(java.util.Calendar.MINUTE);
        int start = timeStartMin, end = timeEndMin;
        if (start == end) return true; // same start/end = all day
        if (start < end) return now >= start && now < end;
        return now >= start || now < end; // wraps midnight
    }
    private Resolved resolveAction(String triggerId) {
        String fg = "";
        JSONObject appOv = appOverrides;
        boolean appOvForTrigger = false;
        java.util.Iterator<String> ait = appOv.keys();
        while (ait.hasNext()) {
            JSONObject inner = appOv.optJSONObject(ait.next());
            if (inner != null && inner.has(triggerId)) {
                appOvForTrigger = true;
                break;
            }
        }
        if (appOvForTrigger || !excludedPkgs.isEmpty()) {
            fg = foregroundPackage();
        }
        if (!fg.isEmpty()) {
            JSONObject inner = appOv.optJSONObject(fg);
            if (inner != null && inner.has(triggerId)) {
                return new Resolved(inner.optString(triggerId, "none"), "app", fg);
            }
        }
        JSONObject ctx = contextOverrides;
        if (!screenInteractive) {
            JSONObject inner = ctx.optJSONObject("screen_off");
            if (inner != null && inner.has(triggerId)) {
                return new Resolved(inner.optString(triggerId, "none"),
                        "screen_off", fg);
            }
        }
        if (displayRotation == Surface.ROTATION_90
                || displayRotation == Surface.ROTATION_270) {
            JSONObject inner = ctx.optJSONObject("landscape");
            if (inner != null && inner.has(triggerId)) {
                return new Resolved(inner.optString(triggerId, "none"),
                        "landscape", fg);
            }
        }
        if (inTimeRange()) {
            JSONObject inner = ctx.optJSONObject("time_range");
            if (inner != null && inner.has(triggerId)) {
                return new Resolved(inner.optString(triggerId, "none"),
                        "time_range", fg);
            }
        }
        if (bluetoothConnected) {
            JSONObject inner = ctx.optJSONObject("bluetooth");
            if (inner != null && inner.has(triggerId)) {
                return new Resolved(inner.optString(triggerId, "none"),
                        "bluetooth", fg);
            }
        }
        if (wifiConnected) {
            JSONObject inner = ctx.optJSONObject("wifi");
            if (inner != null && inner.has(triggerId)) {
                return new Resolved(inner.optString(triggerId, "none"),
                        "wifi", fg);
            }
        }
        if (charging) {
            JSONObject inner = ctx.optJSONObject("charging");
            if (inner != null && inner.has(triggerId)) {
                return new Resolved(inner.optString(triggerId, "none"),
                        "charging", fg);
            }
        }
        return new Resolved(actions.optString(triggerId, "none"), "default", fg);
    }

    /**
     * Is the navigation bar currently visible? Returns null when it
     * cannot be determined on this build -- callers must then allow
     * the action (never break CTS on a parse failure) and log it.
     *
     * Signals, strongest first (2026-12-29: the plain
     * isVisible/mViewVisibility check let CTS fire in fullscreen on
     * some builds, where the NavigationBar window stays "visible"
     * but transparent / hidden by the policy):
     *  1. PhoneWindowManager mSystemUiFlags HIDE_NAVIGATION (0x2)
     *     from `dumpsys window policy` -- the app asked to hide it.
     *  2. Per NavigationBar window in `dumpsys window windows`:
     *     isVisible, else mViewVisibility, overridden to hidden by
     *     mShownAlpha/mAlpha == 0, mLastHidden=true, or an empty
     *     mFrame. Any truly visible nav window wins (landscape can
     *     list a hidden portrait window first; 2026-12-27 report).
     */
    private Boolean navBarVisible() {
        try {
            String out = shell("dumpsys window policy"
                    + " | grep -E 'mSystemUiFlags=|mForceShowSystemBars='"
                    + " | head -n 4"
                    + " ; dumpsys window windows"
                    + " | grep -A 60 -i 'NavigationBar' | head -n 360");
            if (out == null || out.isEmpty()) return null;
            boolean inNav = false;
            Boolean winIsVisible = null;
            Boolean winViewVis = null;
            boolean winHiddenMark = false;
            boolean seenHidden = false;
            boolean anyVisible = false;
            boolean policyHideNav = false;
            boolean forceShowBars = false;
            for (String line : out.split("\n")) {
                String t = line.trim();
                int f = t.indexOf("mSystemUiFlags=");
                if (f >= 0 && !t.contains("mLastSystemUiFlags=")) {
                    String v = t.substring(f + "mSystemUiFlags=".length())
                            .trim().split("\\s+")[0];
                    try {
                        long flags = v.startsWith("0x")
                                ? Long.parseLong(v.substring(2), 16)
                                : Long.parseLong(v);
                        // SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        if ((flags & 0x2L) != 0) policyHideNav = true;
                    } catch (NumberFormatException ignored) {}
                    continue;
                }
                if (t.contains("mForceShowSystemBars=true")) {
                    // Bars transiently revealed by an edge swipe in
                    // immersive mode: the user can see the bar, so
                    // the hide-navigation flag alone must not block.
                    forceShowBars = true;
                    continue;
                }
                boolean isNavHeader = t.contains("NavigationBar")
                        && (t.contains("WindowState")
                                || t.startsWith("Window #"));
                if (isNavHeader || t.startsWith("Window #")) {
                    if (inNav) {
                        Boolean vis = winHiddenMark ? Boolean.FALSE
                                : winIsVisible != null ? winIsVisible
                                : winViewVis;
                        if (Boolean.TRUE.equals(vis)) anyVisible = true;
                        if (Boolean.FALSE.equals(vis)) seenHidden = true;
                    }
                    inNav = isNavHeader;
                    winIsVisible = null;
                    winViewVis = null;
                    winHiddenMark = false;
                    continue;
                }
                if (!inNav) continue;
                if (t.contains("isVisible=true")) winIsVisible = Boolean.TRUE;
                else if (t.contains("isVisible=false")) winIsVisible = Boolean.FALSE;
                if (t.contains("mViewVisibility=0x0")) winViewVis = Boolean.TRUE;
                else if (t.contains("mViewVisibility=0x4")
                        || t.contains("mViewVisibility=0x8")) {
                    winViewVis = Boolean.FALSE;
                }
                if (t.contains("mLastHidden=true")
                        || t.contains("mShownAlpha=0.0 ")
                        || t.contains("mShownAlpha=0 ")
                        || t.contains(" mAlpha=0.0 ")
                        || t.contains(" mAlpha=0 ")) {
                    winHiddenMark = true;
                }
                int fr = t.indexOf("mFrame=[");
                if (fr >= 0) {
                    // mFrame=[l,t][r,b]: empty when r<=l or b<=t.
                    String rest = t.substring(fr + 8);
                    try {
                        String[] nums = rest.replaceAll("[^0-9,-]", " ")
                                .trim().split("\\s+");
                        String[] a = nums[0].split(",");
                        String[] b = nums[1].split(",");
                        if (Integer.parseInt(b[0]) <= Integer.parseInt(a[0])
                                || Integer.parseInt(b[1])
                                        <= Integer.parseInt(a[1])) {
                            winHiddenMark = true;
                        }
                    } catch (Exception ignored) {}
                }
            }
            if (inNav) {
                Boolean vis = winHiddenMark ? Boolean.FALSE
                        : winIsVisible != null ? winIsVisible : winViewVis;
                if (Boolean.TRUE.equals(vis)) anyVisible = true;
                if (Boolean.FALSE.equals(vis)) seenHidden = true;
            }
            if (policyHideNav && !forceShowBars) return Boolean.FALSE;
            if (anyVisible) return Boolean.TRUE;
            return seenHidden ? Boolean.FALSE : null;
        } catch (Exception e) {
            return null;
        }
    }

    private void doFire(String triggerId, long queuedAt, long pressAt) {
        if (pausedAll) {
            log("trigger " + triggerId + " suppressed (paused)");
            return;
        }
        Resolved r = resolveAction(triggerId);
        String action = r.action;
        if ("none".equals(action)) {
            if (!"default".equals(r.source)) {
                log("trigger " + triggerId + " -> none (" + r.source + " override)");
            }
            return;
        }
        if (pocketNear && !triggerId.startsWith("nav_")) {
            log("trigger " + triggerId + " suppressed (pocket guard)");
            return;
        }
        if (!screenInteractive && !screenOffKeys && !triggerId.startsWith("nav_")
                && !"screen_off".equals(r.source)) {
            log("trigger " + triggerId + " suppressed (screen off)");
            return;
        }
        // An explicit per-app override wins over the excluded list.
        if (!"app".equals(r.source) && !r.fg.isEmpty()
                && excludedPkgs.contains(r.fg)) {
            log("trigger " + triggerId + " suppressed (excluded app: " + r.fg + ")");
            return;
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
        // CTS from the nav bar only while the nav bar is visible
        // (v0.5.0, setting ctsNavBarOnly, default on): in fullscreen
        // (immersive) the bottom-edge hold must not open CTS. Scope
        // is nav_hold / nav_double resolving to cts (or a macro
        // containing cts); other triggers are unaffected. Unknown
        // visibility (parse failure) allows it and logs the fallback.
        if (ctsNavBarOnly
                && ("nav_hold".equals(triggerId) || "nav_double".equals(triggerId))
                && ("cts".equals(action)
                        || ("macro".equals(action)
                                && macroContains(triggerId, "cts")))) {
            Boolean visible = navBarVisible();
            if (visible == null) {
                log("cts nav-bar visibility unknown; allowing (fallback,"
                        + " rot=" + displayRotation + ")");
            } else if (!visible) {
                log("trigger " + triggerId + " -> " + action
                        + " suppressed (nav bar hidden / fullscreen,"
                        + " ctsNavBarOnly, rot=" + displayRotation + ")");
                emitKeyEvent(triggerId + " -> " + action
                        + " suppressed (fullscreen)");
                return;
            }
        }
        if ("power_long".equals(triggerId) && screenInteractive
                && !"lock".equals(action) && !"power_menu".equals(action)
                && !("macro".equals(action)
                        && (macroContains(triggerId, "lock")
                                || macroContains(triggerId, "power_menu")))) {
            startPowerLongWakeGuard();
        }
        log("trigger " + triggerId + " -> " + action
                + ("default".equals(r.source) ? "" : " (" + r.source + ")"));
        emitKeyEvent("trigger " + triggerId + " -> " + action);
        if ("camera".equals(action)) {
            // Haptic first (oneway call, the app vibrates in parallel),
            // then launch from here: no hop through the app. The wallet
            // guard runs on its own thread, so it never delays launch.
            long dispatchStart = SystemClock.elapsedRealtime();
            notifyApp(triggerId, action, true);
            if (isPowerMulti(triggerId)) {
                startWalletGuard(triggerId, action, pressAt);
            }
            long launchStart = SystemClock.elapsedRealtime();
            String route = launchCamera();
            long done = SystemClock.elapsedRealtime();
            android.content.ComponentName shown =
                    route.startsWith("launcher") && cameraLauncherComponent != null
                            ? cameraLauncherComponent : cameraComponent;
            log("camera timing trigger=" + triggerId
                    + " route=" + route
                    + " pressToLaunch=" + (launchStart - pressAt) + "ms"
                    + " judgement=" + (queuedAt - pressAt) + "ms"
                    + " queue=" + (dispatchStart - queuedAt) + "ms"
                    + " preLaunch=" + (launchStart - dispatchStart) + "ms"
                    + " launchCall=" + (done - launchStart) + "ms"
                    + " total=" + (done - queuedAt) + "ms"
                    + " component=" + (shown != null
                            ? shown.flattenToShortString() : "(implicit)"));
            return;
        }
        // Any action fired by power double/triple races ColorOS's own
        // wallet path (the secure-settings suppression does not stop
        // it), not just camera: app launches used to end with the
        // wallet on top. Guard before dispatch so polling is already
        // running when the app side launches the intended target.
        // startWalletGuard itself skips wallet-intended actions.
        if (isPowerMulti(triggerId)) {
            startWalletGuard(triggerId, action, pressAt);
        }
        boolean handled = false;
        if ("cts".equals(action)) handled = fireCts();
        else if ("gemini".equals(action)) handled = fireGemini();
        else if ("power_menu".equals(action)) handled = firePowerMenu();
        notifyApp(triggerId, action, handled);
    }

    /** Watch the display from a power long press until shortly
     *  after release; if the system blacks it on release (short
     *  press reading), wake it again. A fresh power press bumps
     *  the generation and cancels the watch. */
    private void startPowerLongWakeGuard() {
        final long gen = ++powerLongWakeGen;
        Thread t = new Thread(() -> {
            long start = SystemClock.elapsedRealtime();
            int wakes = 0;
            while (alive && gen == powerLongWakeGen) {
                long now = SystemClock.elapsedRealtime();
                long release = powerLongReleaseAt;
                if (release != 0 && now - release > 1800) break;
                if (release == 0 && now - start > 15000) break;
                if (!displayOnNow()) {
                    if (wakes >= 3) break;
                    wakes++;
                    log("power_long wake guard: display off after long"
                            + " press, waking (" + wakes + ")");
                    emitKeyEvent("power_long wake guard -> wakeup");
                    shell("input keyevent 224");
                    try { Thread.sleep(350); }
                    catch (InterruptedException e) { return; }
                    if (!displayOnNow()) {
                        shell("cmd input keyevent KEYCODE_WAKEUP");
                        try { Thread.sleep(350); }
                        catch (InterruptedException e) { return; }
                    }
                    continue;
                }
                try { Thread.sleep(120); }
                catch (InterruptedException e) { return; }
            }
        }, "ck-power-wake-guard");
        t.setDaemon(true);
        t.start();
    }

    /** Display on? The pushed flag can lag a screen-off, so ask
     *  dumpsys power directly; unknown falls back to the flag. */
    private boolean displayOnNow() {
        String out = shell("dumpsys power"
                + " | grep -E 'mWakefulness=|Display Power: state='"
                + " | head -n 4");
        if (out != null && !out.isEmpty()) {
            if (out.contains("mWakefulness=Awake")
                    || out.contains("state=ON")) return true;
            if (out.contains("mWakefulness=Asleep")
                    || out.contains("mWakefulness=Dozing")
                    || out.contains("state=OFF")
                    || out.contains("state=DOZE")) return false;
        }
        return screenInteractive;
    }

    private boolean cameraActionAssigned() {
        if (hasActionInRoot(actions, "camera")) return true;
        if (hasActionInNested(appOverrides, "camera")
                || hasActionInNested(contextOverrides, "camera")) return true;
        java.util.Iterator<String> it = macros.keys();
        while (it.hasNext()) {
            if (macroContains(it.next(), "camera")) return true;
        }
        return false;
    }

    private static boolean hasActionInRoot(JSONObject obj, String action) {
        java.util.Iterator<String> it = obj.keys();
        while (it.hasNext()) {
            if (action.equals(obj.optString(it.next(), ""))) return true;
        }
        return false;
    }

    private static boolean hasActionInNested(JSONObject root, String action) {
        java.util.Iterator<String> it = root.keys();
        while (it.hasNext()) {
            JSONObject inner = root.optJSONObject(it.next());
            if (inner != null && hasActionInRoot(inner, action)) return true;
        }
        return false;
    }

    /** Resolve the camera activity and its package's launcher activity
     *  once (and load the reflection used to start them), so a press
     *  does no lookup work. */
    private void prepareCameraLaunchAsync() {
        android.content.ComponentName cn = cameraComponent;
        if (cn != null && cn.getPackageName().equals(cameraLauncherTriedPkg)) {
            return; // still-image + launcher resolution already attempted
        }
        if (!cameraResolving.compareAndSet(false, true)) return;
        Thread t = new Thread(() -> {
            try {
                if (cameraComponent == null) {
                    cameraComponent = resolveCamera();
                    log("camera activity: " + (cameraComponent != null
                            ? cameraComponent.flattenToShortString()
                            : "unresolved (implicit intent)"));
                }
                android.content.ComponentName cam = cameraComponent;
                if (cam != null
                        && !cam.getPackageName().equals(cameraLauncherTriedPkg)) {
                    cameraLauncherComponent =
                            resolveCameraLauncher(cam.getPackageName());
                    cameraLauncherTriedPkg = cam.getPackageName();
                    log("camera launcher activity: "
                            + (cameraLauncherComponent != null
                                    ? cameraLauncherComponent.flattenToShortString()
                                    : "unresolved (still-image fallback)"));
                }
                if (!directStartBroken) {
                    try { startActivityMethod(); } catch (Throwable e) {
                        directStartBroken = true;
                        log("direct start unavailable (am start fallback): " + e);
                    }
                }
            } finally {
                cameraResolving.set(false);
            }
        }, "ck-camera-resolve");
        t.setDaemon(true);
        t.start();
    }

    /** MAIN/LAUNCHER activity of the camera package -- what a
     *  specified-app launch of the camera app would start. */
    private android.content.ComponentName resolveCameraLauncher(String pkg) {
        if (pkg == null || !pkg.matches("[A-Za-z0-9._]+")) return null;
        android.content.ComponentName cn = parseResolved(shell(
                "cmd package resolve-activity --brief"
                + " -a android.intent.action.MAIN"
                + " -c android.intent.category.LAUNCHER"
                + " -p " + pkg));
        if (cn == null || isChooser(cn) || !pkg.equals(cn.getPackageName())) {
            return null;
        }
        return cn;
    }

    private android.content.ComponentName resolveCamera() {
        String base = "cmd package resolve-activity --brief -a " + STILL_IMAGE_CAMERA
                + " -c android.intent.category.DEFAULT";
        android.content.ComponentName cn = parseResolved(shell(base));
        if (cn != null && !isChooser(cn)) return cn;
        // Several camera apps and no default: the implicit intent would
        // show a chooser. Use the stock OPLUS camera explicitly.
        for (String pkg : new String[]{"com.oplus.camera", "com.oppo.camera"}) {
            android.content.ComponentName c = parseResolved(shell(base + " -p " + pkg));
            if (c != null && !isChooser(c)) return c;
        }
        return null;
    }

    private static boolean isChooser(android.content.ComponentName cn) {
        String c = cn.getClassName();
        return "android".equals(cn.getPackageName())
                || c.contains("Resolver") || c.contains("Chooser");
    }

    private static android.content.ComponentName parseResolved(String out) {
        if (out == null) return null;
        String[] lines = out.trim().split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String l = lines[i].trim();
            if (l.matches("[A-Za-z0-9._]+/[A-Za-z0-9._$]+")) {
                return android.content.ComponentName.unflattenFromString(l);
            }
        }
        return null;
    }

    private Method startActivityMethod() throws Exception {
        Method m = startAsUser;
        if (m != null) return m;
        Object svc;
        try {
            svc = Class.forName("android.app.ActivityTaskManager")
                    .getMethod("getService").invoke(null);
        } catch (Throwable t) {
            svc = Class.forName("android.app.ActivityManager")
                    .getMethod("getService").invoke(null);
        }
        for (Method c : svc.getClass().getMethods()) {
            if (!c.getName().equals("startActivityAsUser")) continue;
            int ints = 0;
            boolean hasIntent = false;
            for (Class<?> p : c.getParameterTypes()) {
                if (p == int.class) ints++;
                if (p == android.content.Intent.class) hasIntent = true;
            }
            if (hasIntent && ints == 3) {
                atmService = svc;
                startAsUser = c;
                return c;
            }
        }
        throw new NoSuchMethodException("startActivityAsUser");
    }

    /** IActivityTaskManager.startActivityAsUser as the shell package --
     *  what `am start` ends up calling, minus spawning sh + am. */
    private int startActivityDirect(android.content.Intent intent) throws Exception {
        Method m = startActivityMethod();
        Class<?>[] pt = m.getParameterTypes();
        Object[] args = new Object[pt.length];
        int strings = 0, ints = 0;
        int[] intValues = {-1 /*requestCode*/, 0 /*flags*/, -2 /*USER_CURRENT*/};
        for (int i = 0; i < pt.length; i++) {
            Class<?> p = pt[i];
            if (p == android.content.Intent.class) args[i] = intent;
            else if (p == String.class) args[i] = strings++ == 0 ? "com.android.shell" : null;
            else if (p == int.class) args[i] = intValues[ints++];
            else if (p == boolean.class) args[i] = Boolean.FALSE;
            else if (p == long.class) args[i] = 0L;
            else args[i] = null;
        }
        Object r = m.invoke(atmService, args);
        return r instanceof Integer ? (Integer) r : 0;
    }

    /** Launch the camera; returns the route taken ("launcher",
     *  "secure" or "still-image", with "-am" when the am start
     *  fallback ran it) for the timing diagnostics.
     *
     *  Unlocked: start the camera package's MAIN/LAUNCHER component --
     *  the same shape as a specified-app launch (MAIN + LAUNCHER +
     *  0x10200000), which the user measured faster than starting the
     *  STILL_IMAGE_CAMERA activity directly. Over the keyguard a
     *  launcher start would open behind the lock screen, so the
     *  secure still-image intent is used there. Any launcher failure
     *  falls back to the still-image route. */
    private String launchCamera() {
        android.content.ComponentName cn = cameraComponent;
        android.content.ComponentName launcher = cameraLauncherComponent;
        boolean secure = keyguardLocked;
        String camAction = secure
                ? "android.media.action.STILL_IMAGE_CAMERA_SECURE"
                : STILL_IMAGE_CAMERA;
        String route = secure ? "secure" : "still-image";
        if (secure) log("camera launch over keyguard (secure intent)");
        if (!directStartBroken) {
            try {
                android.content.Intent i;
                if (!secure && launcher != null) {
                    i = new android.content.Intent(
                            android.content.Intent.ACTION_MAIN);
                    i.addCategory(android.content.Intent.CATEGORY_LAUNCHER);
                    i.setComponent(launcher);
                    // NEW_TASK | RESET_TASK_IF_NEEDED, as in the
                    // specified-app am start (-f 0x10200000)
                    i.addFlags(0x10200000);
                    route = "launcher";
                } else {
                    i = new android.content.Intent(camAction);
                    if (cn != null) i.setComponent(cn);
                    i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                }
                int r = startActivityDirect(i);
                // START_SUCCESS / RETURN_INTENT / TASK_TO_FRONT / DELIVERED_TO_TOP
                if (r >= 0 && r <= 3) {
                    lastCameraRoute = route;
                    if (cn == null || (!secure && launcher == null)) {
                        prepareCameraLaunchAsync();
                    }
                    return route;
                }
                log("direct camera start (" + route + ") returned " + r
                        + "; am start fallback");
                if ("launcher".equals(route)) {
                    // Stale launcher component: drop the cached
                    // resolution and let am try still-image below.
                    cameraLauncherComponent = null;
                    cameraLauncherTriedPkg = null;
                    launcher = null;
                } else if (cn != null) {
                    cameraComponent = null; // re-resolve next time
                    cameraLauncherComponent = null;
                    cameraLauncherTriedPkg = null;
                }
            } catch (Throwable t) {
                directStartBroken = true;
                Throwable c = t.getCause() != null ? t.getCause() : t;
                log("direct camera start failed (am start from now on): " + c);
            }
        }
        // am start fallback: launcher component first when unlocked,
        // then the still-image intent (explicit, then implicit), then
        // the camera key as a last resort.
        StringBuilder cmd = new StringBuilder();
        if (!secure && launcher != null
                && launcher.flattenToShortString().matches("[A-Za-z0-9._$/]+")) {
            cmd.append("am start -n '").append(launcher.flattenToShortString())
               .append("' -a android.intent.action.MAIN")
               .append(" -c android.intent.category.LAUNCHER -f 0x10200000");
            route = "launcher-am";
        }
        String explicit = cn != null
                && cn.flattenToShortString().matches("[A-Za-z0-9._$/]+")
                ? " -n '" + cn.flattenToShortString() + "'" : "";
        if (cmd.length() > 0) cmd.append(" || ");
        else route = (secure ? "secure" : "still-image") + "-am";
        cmd.append("am start -a ").append(camAction).append(explicit);
        if (!explicit.isEmpty()) {
            cmd.append(" || am start -a ").append(camAction);
        }
        if (secure) cmd.append(" || am start -a ").append(STILL_IMAGE_CAMERA);
        cmd.append(" || input keyevent 27");
        shell(cmd.toString());
        lastCameraRoute = route;
        if (cameraComponent == null || (!secure && cameraLauncherComponent == null
                && cameraLauncherTriedPkg == null)) {
            prepareCameraLaunchAsync();
        }
        return route;
    }

    private boolean isWalletPkg(String pkg) {
        if (OsProfile.isWalletCandidate(osProfile, pkg)) return true;
        String lower = pkg.toLowerCase(Locale.US);
        return lower.contains("wallet")
                || "com.google.android.apps.nbu.paisa.user".equals(lower);
    }

    /** /proc scan (no process spawn). Shell can read other cmdlines. */
    private static boolean processRunning(String pkg) {
        String[] pids = new File("/proc").list();
        if (pids == null) return false;
        byte[] target = pkg.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] b = new byte[128];
        for (String pid : pids) {
            if (pid.isEmpty() || !Character.isDigit(pid.charAt(0))) continue;
            try (FileInputStream in = new FileInputStream("/proc/" + pid + "/cmdline")) {
                int n = in.read(b);
                if (n < target.length) continue;
                if (n > target.length && b[target.length] != 0 && b[target.length] != ':') {
                    continue;
                }
                boolean match = true;
                for (int i = 0; i < target.length; i++) {
                    if (b[i] != target[i]) { match = false; break; }
                }
                if (match) return true;
            } catch (Exception ignored) {}
        }
        return false;
    }

    private static boolean isPowerMulti(String triggerId) {
        return "power_double".equals(triggerId)
                || "power_triple".equals(triggerId);
    }

    /** Record wallet running/foreground state at the first power press
     *  of a sequence (async: the press path must not wait on it; the
     *  second press is normally far enough away for this to land). */
    private void snapshotWalletState(final long pressAt) {
        Thread t = new Thread(() -> {
            boolean running = anyWalletRunning();
            String fg = foregroundPackage();
            synchronized (walletGuardGen) {
                if (pressAt < walletSnapAt) return; // newer snapshot won
                walletSnapRunning = running;
                walletSnapFg = fg;
                walletSnapAt = pressAt;
            }
        }, "ck-wallet-snap");
        t.setDaemon(true);
        t.start();
    }

    /** True when this action itself intends to open a wallet: the
     *  Google Wallet action, an app launch targeting a wallet package,
     *  or a macro containing either. Those must not be guarded. */
    private boolean walletIntended(String triggerId, String action) {
        if ("wallet".equals(action)) return true;
        if (isAppLaunch(action)) {
            return isWalletPkg(appPkgs.optString(triggerId, ""));
        }
        if ("macro".equals(action)) {
            for (String step : macroSteps(triggerId)) {
                if ("wallet".equals(step)) return true;
                if (isAppLaunch(step)
                        && isWalletPkg(appPkgs.optString(triggerId, ""))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isAppLaunch(String action) {
        return "app".equals(action) || "app_split".equals(action)
                || "app_freeform".equals(action);
    }

    /** What to bring back to front after force-stopping a raced wallet:
     *  "camera", an app package (with windowing mode), or null when the
     *  action has no foreground target (force-stop only). For a macro
     *  the last camera/app step wins -- that is the final intended
     *  foreground. Returns {kind, pkg, mode, component}. */
    private String[] walletRestoreTarget(String triggerId, String action) {
        if ("camera".equals(action)) {
            return new String[]{"camera", "", "0", ""};
        }
        if (isAppLaunch(action)) {
            String pkg = appPkgs.optString(triggerId, "");
            if (!pkg.matches("[A-Za-z0-9._]+")) return null;
            int mode = "app_split".equals(action) ? 3
                    : "app_freeform".equals(action) ? 5 : 0;
            String comp = appComponents.optString(triggerId, "");
            if (!comp.matches("[A-Za-z0-9._$/]+")) comp = "";
            return new String[]{"app", pkg, String.valueOf(mode), comp};
        }
        if ("macro".equals(action)) {
            String[] target = null;
            for (String step : macroSteps(triggerId)) {
                if ("macro".equals(step)) continue; // no nested macros
                String[] t = walletRestoreTarget(triggerId, step);
                if (t != null) target = t;
            }
            return target;
        }
        return null;
    }

    private void restoreAfterWallet(String[] target, String triggerId,
                                      String action) {
        if (target == null) {
            log("wallet guard: no restore target for " + triggerId
                    + " -> " + action + " (force-stop only)");
            return;
        }
        if ("camera".equals(target[0])) {
            log("wallet guard: camera back to front");
            launchCamera();
            return;
        }
        int mode = Integer.parseInt(target[2]);
        // Same launch shape the app side uses: explicit launcher
        // component when known, package-restricted intent otherwise.
        String where = target[3].isEmpty()
                ? " -p " + target[1]
                : " -n '" + target[3] + "'";
        String base = "am start"
                + " -a android.intent.action.MAIN"
                + " -c android.intent.category.LAUNCHER"
                + where + " -f 0x10200000";
        String cmd = mode == 0 ? base
                : "am start --windowing-mode " + mode
                        + (mode == 3 ? " --activity-launch-adjacent" : "")
                        + base.substring("am start".length());
        String out = shell(cmd);
        boolean bad = out == null || out.contains("Error")
                || out.contains("Exception") || out.contains("Unknown option");
        log("wallet guard: re-front " + target[1]
                + (mode != 0 ? " windowing-mode=" + mode : "")
                + (bad ? " failed (" + out + "), retrying plain" : ""));
        if (bad && mode != 0) shell(base);
    }

    /** Sync the optional hard disable of the CN wallet packages.
     *  Runs the pm command on its own thread (configure must not block
     *  on it) and records the result in the diagnostics log. Repeated
     *  configure pushes with the same value are no-ops; the first sync
     *  in a process always applies, which is what re-applies the
     *  disable on service start. */
    private void syncCnWallet(boolean want) {
        final String os = osProfile;
        synchronized (walletGuardGen) {
            disableCnWallet = want;
            if (cnWalletApplying) return;
            if (cnWalletApplied != null && cnWalletApplied == want
                    && os.equals(cnWalletAppliedOs)) return;
            cnWalletApplying = true;
        }
        Thread t = new Thread(() -> {
            // If a previous profile's packages are still disabled,
            // re-enable those first (profile switch mid-disable).
            String prevOs = cnWalletAppliedOs;
            boolean reenabledPrev = false;
            if (Boolean.TRUE.equals(cnWalletApplied) && prevOs != null
                    && !prevOs.equals(os)) {
                for (String pkg : OsProfile.walletPkgs(prevOs)) {
                    shell("pm enable " + pkg);
                }
                reenabledPrev = true;
                log("cn wallet: re-enabled " + prevOs
                        + " packages after profile switch");
            }
            // Candidate list: a package that does not exist on this
            // build (e.g. com.xiaomi.pass) just fails its pm call;
            // success = at least one candidate confirmed.
            boolean ok = false;
            StringBuilder detail = new StringBuilder();
            for (String pkg : OsProfile.walletPkgs(os)) {
                String cmd = want
                        ? "pm disable-user --user 0 " + pkg
                        : "pm enable " + pkg;
                String out = shell(cmd);
                boolean thisOk = out != null && (out.contains("disabled")
                        || out.contains("enabled")
                        || out.contains("new state"));
                ok = ok || thisOk;
                if (detail.length() > 0) detail.append(" | ");
                detail.append(pkg).append(": ")
                        .append(out == null || out.isEmpty()
                                ? "(no output)" : out.trim());
            }
            String[] pkgs = OsProfile.walletPkgs(os);
            if (!want && pkgs.length == 0 && reenabledPrev) {
                ok = true;
            }
            boolean resync = false;
            boolean nextWant = false;
            synchronized (walletGuardGen) {
                cnWalletApplying = false;
                if (ok) {
                    cnWalletApplied = want;
                    cnWalletAppliedOs = os;
                }
                if (disableCnWallet != want || !os.equals(osProfile)) {
                    resync = true;
                    nextWant = disableCnWallet;
                }
            }
            log("cn wallet " + (want ? "disable" : "enable") + " (" + os
                    + "): " + detail + (ok ? "" : " [unconfirmed]"));
            // A toggle flipped while the pm command ran: sync again.
            if (resync) syncCnWallet(nextWant);
        }, "ck-cn-wallet");
        t.setDaemon(true);
        t.start();
    }

    /** power double/triple -> any action: ColorOS's quick-service path
     *  may still open a wallet on top of whatever the action launched
     *  (the secure-settings suppression does not stop that path, and
     *  turning the wallet's own double-press setting off makes the
     *  second press just turn the screen off). Since v0.4.7 this is
     *  pre-emptive, not reactive: the ColorOS wallet is force-stopped
     *  blindly the moment the press fires (own thread, so the launch
     *  is never delayed), then watched for ~2.5 s in case the system
     *  path relaunches it -- a wallet that comes to the front is
     *  force-stopped again with the intended target brought back, and
     *  a wallet process that reappears is force-stopped again. This
     *  also kills a wallet idling in the background (cards, NFC) on
     *  every assigned power double/triple press; that is the point.
     *  Wallet-intended actions are not guarded. The first press of a
     *  sequence never force-stops anything, so a plain single press
     *  (screen off) is untouched. */
    private void startWalletGuard(String triggerId, String action,
                                    long pressAt) {
        if (!OsProfile.walletGuard(osProfile)) return;
        if (walletIntended(triggerId, action)) {
            log("wallet guard skipped (wallet-intended) trigger=" + triggerId
                    + " action=" + action);
            return;
        }
        final String[] target = walletRestoreTarget(triggerId, action);
        final int gen = walletGuardGen.incrementAndGet();
        log("wallet guard start trigger=" + triggerId + " action=" + action
                + " restore=" + (target == null ? "none"
                        : "camera".equals(target[0]) ? "camera"
                        : target[1] + " mode=" + target[2]));
        Thread t = new Thread(() -> {
            // Prefer the first-press snapshot: by now a wallet this
            // press launched is already running and would look
            // pre-existing. Fall back to a fresh check when no
            // snapshot matches this press sequence.
            boolean snap;
            boolean snapRunning;
            String snapFg;
            synchronized (walletGuardGen) {
                snap = walletSnapAt != 0
                        && Math.abs(walletSnapAt - pressAt) <= 1000;
                snapRunning = walletSnapRunning;
                snapFg = walletSnapFg;
            }
            boolean wasRunning = snap ? snapRunning
                    : anyWalletRunning();
            if (snap) {
                log("wallet guard: first-press snapshot running=" + wasRunning
                        + " fg=" + snapFg);
            }
            // Pre-emptive removal: do not wait for the wallet to race
            // to the front. If the system path launches it after this,
            // the polling below catches the relaunch.
            forceStopWallets();
            log("wallet guard: blind force-stop " + walletPkgsLabel()
                    + " trigger=" + triggerId + " action=" + action);
            int restores = 0;
            long end = SystemClock.elapsedRealtime() + 2500;
            int round = 0;
            while (alive && walletGuardGen.get() == gen
                    && SystemClock.elapsedRealtime() < end) {
                String fg = foregroundPackage();
                if (!fg.isEmpty() && isWalletPkg(fg)) {
                    log("wallet raced to foreground (" + fg
                            + ") trigger=" + triggerId + " action=" + action
                            + "; force-stop + restore");
                    if (fg.matches("[A-Za-z0-9._]+")) shell("am force-stop " + fg);
                    forceStopWallets();
                    // Cap re-fronting so a wallet that keeps relaunching
                    // cannot fight the intended app forever; the
                    // force-stops above continue for the whole watch.
                    if (restores < 3) {
                        restoreAfterWallet(target, triggerId, action);
                        restores++;
                    }
                } else if (round % 5 == 0 && anyWalletRunning()) {
                    // Relaunched by the system path after the blind
                    // force-stop (or the stop has not landed yet).
                    log("wallet process (re)appeared trigger=" + triggerId
                            + " action=" + action + "; force-stop");
                    forceStopWallets();
                }
                round++;
                try { Thread.sleep(40); } catch (InterruptedException e) { return; }
            }
        }, "ck-wallet-guard");
        t.setDaemon(true);
        t.start();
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
                // "hyperOS_home" is MiCTS's HyperOS attribution tag.
                // Only lead with it on HyperOS; elsewhere (OriginOS
                // included) try the plain null tag first so a foreign
                // home attribution cannot colour the session, and
                // keep the tagged call as fallback.
                String[] tags = OsProfile.HYPEROS.equals(osProfile)
                        ? new String[]{"hyperOS_home", null}
                        : new String[]{null, "hyperOS_home"};
                for (String tag : tags) {
                    try {
                        r = show.invoke(vims, null, args, flags, tag);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        log("showSession(tag=" + tag + ") threw: "
                                + e.getCause());
                        r = null;
                    }
                    log("showSession tag=" + tag + " -> " + r);
                    if (Boolean.TRUE.equals(r)) break;
                }
            } else {
                r = show.invoke(vims, null, args, flags);
            }
            return Boolean.TRUE.equals(r);
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            lastCts = I18n.t("失敗: ") + cause;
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
        lastCts = ok ? I18n.t("成功 ") + new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date())
                : lastCts;
        log("cts -> " + ok);
        return ok;
    }

    /** Power menu (global actions) via a synthetic long-press of the
     *  power key. There is no accessibility service here, so
     *  GLOBAL_ACTION_POWER_DIALOG is not available; the shell `input`
     *  tool's --longpress is the route. Runs on its own thread (the
     *  long-press injection itself takes ~0.5 s) and falls back to
     *  other spellings only when the command reports an error, so a
     *  menu that did open is never toggled twice. Whether the menu
     *  actually appeared cannot be confirmed from here; the command
     *  output is logged. Note the physical power press that fired
     *  this may already have toggled the screen -- that system
     *  behaviour cannot be stopped from observation-only key reading. */
    private final AtomicBoolean powerMenuBusy = new AtomicBoolean(false);

    private boolean firePowerMenu() {
        if (!powerMenuBusy.compareAndSet(false, true)) {
            log("power_menu: already running, skipped");
            return true;
        }
        Thread t = new Thread(() -> {
            try {
                // Wait for physical keys (especially chord_power_vol_up)
                // to be released so the synthetic power event does not
                // collide with held Power / Volume keys.
                long deadline = SystemClock.elapsedRealtime() + 900;
                while (alive && SystemClock.elapsedRealtime() < deadline) {
                    if (!heldCodes.containsKey(KEY_POWER)
                            && !heldCodes.containsKey(KEY_VOLUMEUP)
                            && !heldCodes.containsKey(KEY_VOLUMEDOWN)) {
                        break;
                    }
                    try { Thread.sleep(25); } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                try { Thread.sleep(100); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                String lp = shell("settings get global power_button_long_press");
                boolean longPressIsMenu = "1".equals(lp == null ? "" : lp.trim());
                log("power_menu: power_button_long_press=" + lp);
                // If power long-press is routed to an assistant (not 1),
                // try Power+VolUp keycombination first (Android 12+ global
                // actions chord) before falling back to --longpress 26.
                String[] cmds = longPressIsMenu ? new String[] {
                    "input keyevent --longpress 26",
                    "input keycombination 26 24",
                    "input keyevent --longpress KEYCODE_POWER",
                    "cmd input keyevent --longpress 26",
                } : new String[] {
                    "input keycombination 26 24",
                    "input keyevent --longpress 26",
                    "input keyevent --longpress KEYCODE_POWER",
                    "cmd input keyevent --longpress 26",
                };
                for (String cmd : cmds) {
                    String out = shell(cmd);
                    boolean bad = out == null || out.toLowerCase(Locale.US)
                            .matches(".*(error|exception|unknown|usage|invalid).*");
                    log("power_menu: " + cmd + " -> "
                            + (out == null || out.isEmpty() ? "(no output)" : out.trim())
                            + (bad ? " [failed, trying next]" : ""));
                    if (!bad) return;
                }
                log("power_menu: all routes failed");
            } finally {
                powerMenuBusy.set(false);
            }
        }, "ck-power-menu");
        t.setDaemon(true);
        t.start();
        return true;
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
