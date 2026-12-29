package com.kabukabu.colorkeys;

import java.util.concurrent.atomic.AtomicBoolean;

import android.app.AlarmManager;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.res.Configuration;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.display.DisplayManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.SystemClock;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.Display;
import android.view.KeyEvent;
import android.view.Surface;
import android.widget.Toast;
import android.widget.TextView;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import rikka.shizuku.Shizuku;
import com.topjohnwu.superuser.Shell;
import com.topjohnwu.superuser.ipc.RootService;

/** Foreground service: binds the Shizuku shell service and runs actions. */
public class WatchService extends Service {
    static final String ACTION_START = "start";
    static final String ACTION_STOP = "stop";
    static final String ACTION_PUSH = "push";
    static final String ACTION_TEST_CTS = "test_cts";
    static final String ACTION_LEARN = "learn";
    static final String ACTION_TEST_TRIGGER = "test_trigger";
    static final String ACTION_RESTART = "restart";
    static final String ACTION_PAUSE = "pause";
    static final String ACTION_RESUME = "resume";
    static final String EXTRA_TARGET = "target";
    static final String EXTRA_TRIGGER = "trigger";

    static volatile IKeyService service;
    static volatile boolean running = false;
    static volatile boolean waiting = false;
    static volatile String message = I18n.t("停止中");
    static volatile String lastTrigger = "";
    // Realtime key-event viewer (v0.5.0): newest last, capped.
    // MainActivity registers keyEventListener while alive.
    static final java.util.ArrayDeque<String> keyEvents =
            new java.util.ArrayDeque<>();
    static volatile java.util.function.Consumer<String> keyEventListener;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final java.util.Map<String, Boolean> torchState = new java.util.HashMap<>();
    private CameraManager.TorchCallback torchCallback;
    private boolean bindPending = false;
    private boolean waitingForShizuku = false;
    private volatile String activeMode = "shizuku";
    private int generation = 0;
    private int rebindAttempts = 0;
    private final java.util.concurrent.ExecutorService binderExec =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "ck-binder");
                t.setDaemon(true);
                return t;
            });

    // Proximity pocket guard
    private SensorManager sensorManager;
    private Sensor proximitySensor;
    private volatile boolean proximityNear = false;
    private boolean proximityRegistered = false;

    // Display rotation & screen state sync
    private DisplayManager displayManager;
    private BroadcastReceiver screenReceiver;
    private final java.util.Set<String> btConnectedAddrs =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private ConnectivityManager.NetworkCallback wifiCallback;
    private final java.util.Map<String, Integer> torchLevel =
            new java.util.HashMap<>();
    // Cached MAIN/LAUNCHER component of the camera app (unlocked
    // camera launches go through it, like a specified-app launch;
    // resolved lazily, null + tried flag = still-image fallback)
    private volatile ComponentName cameraLauncherComponent;
    private volatile boolean cameraLauncherTried = false;

    private static final long SHIZUKU_WAIT_MS = 60000;
    private static final long REBIND_DELAY_MS = 2000;

    private final SensorEventListener proximityListener = new SensorEventListener() {
        @Override public void onSensorChanged(SensorEvent event) {
            if (event.values != null && event.values.length > 0 && proximitySensor != null) {
                float d = event.values[0];
                float max = proximitySensor.getMaximumRange();
                boolean near = (d < max && d < 5.0f);
                if (near != proximityNear) {
                    proximityNear = near;
                    pushDisplayState();
                }
            }
        }
        @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    };

    private final DisplayManager.DisplayListener displayListener =
            new DisplayManager.DisplayListener() {
                @Override public void onDisplayAdded(int displayId) {}
                @Override public void onDisplayRemoved(int displayId) {}
                @Override public void onDisplayChanged(int displayId) {
                    if (displayId == Display.DEFAULT_DISPLAY) pushDisplayState();
                }
            };

    private final Runnable giveUpWaiting = () -> {
        if (!waitingForShizuku) return;
        waitingForShizuku = false;
        if (!shizukuUpQuiet()) {
            message = I18n.t("Shizukuが起動していない");
            running = false;
            waiting = false;
            Config.prefs(this).edit().putBoolean("desiredRunning", false).apply();
            notifyTile();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    };

    private final Runnable rebind = () -> {
        if (running && service == null && !bindPending) start();
    };

    private void scheduleRebind() {
        handler.removeCallbacks(rebind);
        long delay = Math.min(30000L, REBIND_DELAY_MS << Math.min(rebindAttempts, 4));
        rebindAttempts++;
        handler.postDelayed(rebind, delay);
    }

    private final Runnable bindTimeout = () -> {
        if (!bindPending || service != null) return;
        bindPending = false;
        message = I18n.t("接続がタイムアウトした（再接続中）");
        unbindConn();
        if (running) scheduleRebind();
    };

    private final Shizuku.OnBinderReceivedListener binderReceived = () -> {
        if (!"shizuku".equals(activeMode)) return;
        if (waitingForShizuku) {
            waitingForShizuku = false;
            waiting = false;
            handler.removeCallbacks(giveUpWaiting);
            start();
        } else if (running && service == null) {
            scheduleRebind();
        }
    };

    private final Shizuku.OnBinderDeadListener binderDead = () -> {
        if (!"shizuku".equals(activeMode)) return;
        service = null;
        bindPending = false;
        handler.removeCallbacks(rebind);
        handler.removeCallbacks(bindTimeout);
        if (running) {
            message = I18n.t("Shizukuが停止した（再起動を待っている）");
            notifyTile();
        }
    };

    static Shizuku.UserServiceArgs args(String pkg) {
        return new Shizuku.UserServiceArgs(
                new ComponentName(pkg, KeyService.class.getName()))
                .daemon(false).processNameSuffix("keys").debuggable(false).version(7);
    }

    static boolean shizukuReady() {
        try {
            return Shizuku.pingBinder()
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private static final Handler APP_HANDLER = new Handler(Looper.getMainLooper());
    private static Runnable pendingRestart = null;

    static void send(Context c, String action) {
        Intent i = new Intent(c, WatchService.class).setAction(action);
        try {
            if (running) c.startService(i);
            else c.startForegroundService(i);
        } catch (Throwable t) {
            try { c.startService(i); } catch (Throwable ignored) {}
        }
    }

    /** Stops and restarts WatchService using the application context so
     *  Activity.recreate() never cancels the delayed ACTION_START. */
    static void restart(Context c) {
        final Context app = c.getApplicationContext();
        if (pendingRestart != null) APP_HANDLER.removeCallbacks(pendingRestart);
        send(app, ACTION_STOP);
        pendingRestart = () -> {
            pendingRestart = null;
            send(app, ACTION_START);
        };
        APP_HANDLER.postDelayed(pendingRestart, 800);
    }

    static void push(Context c) {
        if (running || waiting) {
            send(c, ACTION_PUSH);
        } else if (service != null) {
            IKeyService s = service;
            new Thread(() -> {
                try { s.configure(Config.toJson(c)); } catch (RemoteException ignored) {}
            }).start();
        }
    }

    /** binderExec is shut down in onDestroy; a callback racing the
     *  destroy must not crash on RejectedExecutionException. */
    private void binderRun(Runnable r) {
        try {
            binderExec.execute(r);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {}
    }

    private void configureDirect() {
        IKeyService s = service;
        if (s == null) return;
        binderRun(() -> {
            try { s.configure(Config.toJson(this)); } catch (RemoteException ignored) {}
        });
    }

    private void notifyTile() {
        try {
            android.service.quicksettings.TileService.requestListeningState(
                    this, new ComponentName(this, ColorKeysTileService.class));
        } catch (Throwable ignored) {}
    }

    private static boolean shizukuUpQuiet() {
        try { return Shizuku.pingBinder(); } catch (Throwable t) { return false; }
    }

    // ---- island feedback (v0.6.0): a small Dynamic-Island-style
    // pill at the top of the screen on trigger fire, auto-dismissed
    // after ~1.1 s. Needs the overlay permission; without it this
    // silently does nothing and never blocks the action. Glass-like
    // translucent dark pill (real liquid-glass backdrop binding is
    // not available for a standalone overlay window).
    private TextView islandView;
    private final Runnable islandDismiss = this::hideIsland;

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void showIsland(String text) {
        if (!Settings.canDrawOverlays(this)) return;
        WindowManager wm = getSystemService(WindowManager.class);
        if (wm == null) return;
        handler.removeCallbacks(islandDismiss);
        try {
            if (islandView == null) {
                TextView tv = new TextView(this);
                tv.setTextColor(0xFFFFFFFF);
                tv.setTextSize(13.5f);
                tv.setSingleLine(true);
                tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                tv.setPadding(dp(16), dp(8), dp(16), dp(8));
                GradientDrawable bg = new GradientDrawable();
                bg.setShape(GradientDrawable.RECTANGLE);
                bg.setCornerRadius(dp(24));
                bg.setColor(0xB3141418);
                bg.setStroke(dp(1), 0x33FFFFFF);
                tv.setBackground(bg);
                tv.setElevation(dp(6));
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                lp.y = dp(12);
                tv.setText(text);
                wm.addView(tv, lp);
                islandView = tv;
                tv.setScaleX(0.7f);
                tv.setScaleY(0.7f);
                tv.setAlpha(0f);
                tv.animate().scaleX(1f).scaleY(1f).alpha(1f)
                        .setDuration(180).start();
            } else {
                islandView.setText(text);
                islandView.animate().cancel();
                islandView.setAlpha(1f);
                islandView.setScaleX(1f);
                islandView.setScaleY(1f);
            }
        } catch (Throwable t) {
            islandView = null;
            return;
        }
        handler.postDelayed(islandDismiss, 1100);
    }

    private void hideIsland() {
        TextView tv = islandView;
        if (tv == null) return;
        tv.animate().alpha(0f).scaleX(0.8f).scaleY(0.8f)
                .setDuration(160)
                .withEndAction(() -> {
                    if (islandView == tv) islandView = null;
                    try {
                        WindowManager wm = getSystemService(
                                WindowManager.class);
                        if (wm != null) wm.removeView(tv);
                    } catch (Throwable ignored) {}
                }).start();
    }

    private final IActionCallback callback = new IActionCallback.Stub() {
        @Override public void onTrigger(String triggerId, String actionId,
                                        boolean handledInShell) {
            handler.post(() -> {
                if (Config.prefs(WatchService.this).getBoolean("pausedAll", false)) {
                    return;
                }
                if (!Config.enabled(WatchService.this, triggerId)) return;
                // Pocket mistouch prevention for hardware keys
                if (!triggerId.startsWith("nav_")
                        && Config.prefs(WatchService.this).getBoolean("pocketGuard", true)
                        && proximityNear) {
                    return;
                }
                lastTrigger = triggerId;
                // Toggle actions give their own ON/OFF haptic+toast
                // once the result is known (v0.5.0), so skip the
                // generic vibrate / feedback toast for them here.
                boolean toggle = !handledInShell && isToggleAction(actionId);
                if (!toggle
                        && Config.prefs(WatchService.this).getBoolean("vibrate", true)) {
                    vibrate();
                }
                if (Config.prefs(WatchService.this)
                        .getBoolean("islandFeedback", true)) {
                    showIsland(Config.actionLabel(actionId));
                }
                if (!toggle && Config.prefs(WatchService.this)
                        .getBoolean("feedbackToast", false)) {
                    Toast.makeText(WatchService.this,
                            Config.triggerLabel(triggerId) + " → "
                                    + Config.actionLabel(actionId),
                            Toast.LENGTH_SHORT).show();
                }
                if (!handledInShell) execute(triggerId, actionId);
            });
        }

        @Override public void onKeyEvent(String line) {
            handler.post(() -> {
                synchronized (keyEvents) {
                    keyEvents.addLast(line);
                    while (keyEvents.size() > 40) keyEvents.removeFirst();
                }
                java.util.function.Consumer<String> l = keyEventListener;
                if (l != null) {
                    try { l.accept(line); } catch (Throwable ignored) {}
                }
            });
        }

        @Override public void onHoldRamp(String triggerId, boolean start,
                                         int durationMs) {
            handler.post(() -> {
                if (start) startHoldRamp(triggerId, durationMs);
                else stopHoldRamp();
            });
        }

        @Override public void onLearned(String target, int code) {
            handler.post(() -> {
                int other = "snap".equals(target)
                        ? Config.codeCamera(WatchService.this)
                        : Config.prefs(WatchService.this).getInt("codeSnap", 735);
                if (code <= 0 || code > 0x2ff || code == 114 || code == 115
                        || code == 116 || code == other) {
                    Toast.makeText(WatchService.this,
                            I18n.t("そのコードは使えない（電源/音量/重複）: ") + code,
                            Toast.LENGTH_LONG).show();
                    return;
                }
                if ("camera".equals(target)
                        && (code == 720 || code == 725 || code == 726 || code == 727)) {
                    Toast.makeText(WatchService.this,
                            I18n.t("そのコードは使えない（カメラのタッチ/スライド等）: ") + code,
                            Toast.LENGTH_LONG).show();
                    return;
                }
                if ("snap".equals(target)) {
                    Config.prefs(WatchService.this).edit().putInt("codeSnap", code).apply();
                } else if ("camera".equals(target)) {
                    Config.prefs(WatchService.this).edit().putInt("codeCamera", code).apply();
                }
                Toast.makeText(WatchService.this,
                        I18n.t("記録した: ") + target + " code=" + code, Toast.LENGTH_LONG).show();
                push(WatchService.this);
            });
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            bindPending = false;
            handler.removeCallbacks(bindTimeout);
            if (!running) {
                unbindConn();
                return;
            }
            if (binder == null || !binder.pingBinder()) {
                message = I18n.t("接続に失敗（サービスが応答しない）");
                unbindConn();
                if (running) scheduleRebind();
                return;
            }
            IKeyService s = IKeyService.Stub.asInterface(binder);
            service = s;
            rebindAttempts = 0;
            message = I18n.t("稼働中");
            notifyTile();
            binderRun(() -> {
                try {
                    s.setCallback(callback);
                    s.configure(Config.toJson(WatchService.this));
                } catch (RemoteException ignored) {}
            });
            pushDisplayState();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            service = null;
            bindPending = false;
            if (running) {
                message = I18n.t("切断された（再接続中）");
                notifyTile();
                scheduleRebind();
            }
        }
    };

    private void unbindConn() {
        if ("root".equals(activeMode)) {
            try { RootService.unbind(conn); } catch (Throwable ignored) {}
        } else if ("shizuku".equals(activeMode)) {
            try { Shizuku.unbindUserService(args(getPackageName()), conn, true); }
            catch (Throwable ignored) {}
        }
    }

    private void syncProximitySensor() {
        boolean want = running && Config.prefs(this).getBoolean("pocketGuard", true);
        if (want && !proximityRegistered) {
            if (sensorManager == null) sensorManager = getSystemService(SensorManager.class);
            if (sensorManager != null) {
                if (proximitySensor == null) {
                    proximitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY);
                }
                if (proximitySensor != null) {
                    proximityRegistered = sensorManager.registerListener(
                            proximityListener, proximitySensor,
                            SensorManager.SENSOR_DELAY_NORMAL);
                }
            }
        } else if (!want && proximityRegistered) {
            if (sensorManager != null) sensorManager.unregisterListener(proximityListener);
            proximityRegistered = false;
            proximityNear = false;
        }
        pushDisplayState();
    }

    private void pushDisplayState() {
        IKeyService s = service;
        if (s == null) return;
        int rot = Surface.ROTATION_0;
        if (displayManager != null) {
            Display d = displayManager.getDisplay(Display.DEFAULT_DISPLAY);
            if (d != null) rot = d.getRotation();
        }
        PowerManager pm = getSystemService(PowerManager.class);
        boolean on = pm == null || pm.isInteractive();
        boolean near = proximityNear
                && Config.prefs(this).getBoolean("pocketGuard", true);
        final int fRot = rot;
        final boolean fOn = on;
        final boolean fCharging = isCharging();
        KeyguardManager kg = getSystemService(KeyguardManager.class);
        final boolean fLocked = kg != null && kg.isKeyguardLocked();
        final boolean fBt = isBluetoothConnected();
        final boolean fWifi = isWifiConnected();
        binderRun(() -> {
            try {
                s.setDisplayState(fRot, fOn, near, fCharging, fLocked, fBt, fWifi);
            } catch (RemoteException ignored) {}
        });
    }

    private boolean isCharging() {
        Intent sticky = registerReceiver(null,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (sticky == null) return false;
        int status = sticky.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        int plugged = sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        return status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL
                || plugged != 0;
    }

    private boolean keyguardLocked() {
        KeyguardManager kg = getSystemService(KeyguardManager.class);
        return kg != null && kg.isKeyguardLocked();
    }

    private boolean isBluetoothConnected() {
        try {
            BluetoothManager bm = getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = bm != null ? bm.getAdapter() : null;
            if (adapter == null || !adapter.isEnabled()) {
                btConnectedAddrs.clear();
                return false;
            }
            if (!btConnectedAddrs.isEmpty()) return true;
            // 4 = HID_HOST (no public constant in this SDK stub)
            int[] profiles = {BluetoothProfile.HEADSET, BluetoothProfile.A2DP,
                    4, BluetoothProfile.GATT};
            for (int profile : profiles) {
                try {
                    if (adapter.getProfileConnectionState(profile)
                            == BluetoothProfile.STATE_CONNECTED) return true;
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private boolean isWifiConnected() {
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            if (cm == null) return false;
            Network net = cm.getActiveNetwork();
            if (net == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(net);
            return caps != null
                    && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        } catch (Throwable t) {
            return false;
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        I18n.init(this);
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceived);
            Shizuku.addBinderDeadListener(binderDead);
        } catch (Throwable ignored) {}
        displayManager = getSystemService(DisplayManager.class);
        if (displayManager != null) {
            displayManager.registerDisplayListener(displayListener, handler);
        }
        screenReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                String a = intent != null ? intent.getAction() : null;
                if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(a)) {
                    int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE,
                            BluetoothAdapter.ERROR);
                    if (state == BluetoothAdapter.STATE_OFF
                            || state == BluetoothAdapter.STATE_TURNING_OFF) {
                        btConnectedAddrs.clear();
                    }
                } else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(a)
                        || BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(a)) {
                    try {
                        BluetoothDevice dev = intent.getParcelableExtra(
                                BluetoothDevice.EXTRA_DEVICE);
                        if (dev != null) {
                            if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(a)) {
                                btConnectedAddrs.add(dev.getAddress());
                            } else {
                                btConnectedAddrs.remove(dev.getAddress());
                            }
                        }
                    } catch (Throwable ignored) {}
                }
                pushDisplayState();
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(Intent.ACTION_POWER_CONNECTED);
        filter.addAction(Intent.ACTION_POWER_DISCONNECTED);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            if (cm != null) {
                wifiCallback = new ConnectivityManager.NetworkCallback() {
                    @Override public void onAvailable(Network network) {
                        pushDisplayState();
                    }
                    @Override public void onLost(Network network) {
                        pushDisplayState();
                    }
                    @Override public void onCapabilitiesChanged(
                            Network network, NetworkCapabilities caps) {
                        pushDisplayState();
                    }
                };
                cm.registerDefaultNetworkCallback(wifiCallback);
            }
        } catch (Throwable ignored) {
            wifiCallback = null;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(screenReceiver, filter);
        }

        CameraManager cm = getSystemService(CameraManager.class);
        if (cm != null) {
            torchCallback = new CameraManager.TorchCallback() {
                @Override public void onTorchModeChanged(String cameraId, boolean enabled) {
                    torchState.put(cameraId, enabled);
                    if (!enabled) torchLevel.remove(cameraId);
                }
                @Override public void onTorchModeUnavailable(String cameraId) {
                    torchState.put(cameraId, false);
                    torchLevel.remove(cameraId);
                }
            };
            try { cm.registerTorchCallback(torchCallback, handler); } catch (Throwable ignored) {}
        }
    }

    @Override public void onDestroy() {
        // Revive if the system tore us down while the user still
        // wants us running. Every intentional stop path clears
        // desiredRunning or sets manualStop first, so this cannot
        // resurrect a manually stopped service.
        scheduleRestart();
        stopHoldRamp();
        handler.removeCallbacksAndMessages(null);
        if (islandView != null) {
            TextView tv = islandView;
            islandView = null;
            tv.animate().cancel();
            try {
                WindowManager wm = getSystemService(WindowManager.class);
                if (wm != null) wm.removeView(tv);
            } catch (Throwable ignored) {}
        }
        waitingForShizuku = false;
        if (proximityRegistered && sensorManager != null) {
            sensorManager.unregisterListener(proximityListener);
            proximityRegistered = false;
        }
        if (displayManager != null) {
            displayManager.unregisterDisplayListener(displayListener);
        }
        if (screenReceiver != null) {
            try { unregisterReceiver(screenReceiver); } catch (Throwable ignored) {}
        }
        if (wifiCallback != null) {
            try {
                ConnectivityManager cm = getSystemService(ConnectivityManager.class);
                if (cm != null) cm.unregisterNetworkCallback(wifiCallback);
            } catch (Throwable ignored) {}
            wifiCallback = null;
        }
        try {
            Shizuku.removeBinderReceivedListener(binderReceived);
            Shizuku.removeBinderDeadListener(binderDead);
        } catch (Throwable ignored) {}
        CameraManager cm = getSystemService(CameraManager.class);
        if (cm != null && torchCallback != null) {
            try { cm.unregisterTorchCallback(torchCallback); } catch (Throwable ignored) {}
        }
        if (running) {
            IKeyService s = service;
            String mode = activeMode;
            running = false;
            waiting = false;
            bindPending = false;
            service = null;
            generation++;
            message = I18n.t("停止中");
            if ("wireless".equals(mode) && s != null) {
                new Thread(() -> {
                    try { s.destroy(); } catch (Throwable ignored) {}
                }, "ck-wireless-close").start();
            }
            try { Shizuku.unbindUserService(args(getPackageName()), conn, false); }
            catch (Throwable ignored) {}
            try { RootService.unbind(conn); }
            catch (Throwable ignored) {}
        }
        binderExec.shutdownNow();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    // HyperOS task-removal survival (K100 Pro / HyperOS 4.0.7.0):
    // swiping ColorKeys out of Recents killed the watcher even with
    // autostart allowed, battery unrestricted and the task locked --
    // the FGS notification stayed up but the nav-bar trigger was
    // dead. stopWithTask=false in the manifest is the first line of
    // defence; this is the second, for ROMs that kill the process
    // anyway (or leave the service alive with a dead KeyService
    // binder, which a plain ACTION_START would not rebind).
    // Only revives when the user actually wants it running:
    // desiredRunning && !manualStop, same gate as BootReceiver.
    // ACTION_STOP cancels the pending alarm in stopAll(), and the
    // restart itself re-checks the gate, so a manual stop can
    // never be undone by a stale alarm.
    private static final int RESTART_REQUEST = 2;
    private static final long RESTART_DELAY_MS = 1000;

    private PendingIntent restartPendingIntent() {
        return PendingIntent.getForegroundService(this, RESTART_REQUEST,
                new Intent(this, WatchService.class).setAction(ACTION_RESTART),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private boolean shouldRevive() {
        return Config.prefs(this).getBoolean("desiredRunning", false)
                && !Config.prefs(this).getBoolean("manualStop", false);
    }

    private void scheduleRestart() {
        if (!shouldRevive()) return;
        AlarmManager am = getSystemService(AlarmManager.class);
        if (am == null) return;
        long at = SystemClock.elapsedRealtime() + RESTART_DELAY_MS;
        PendingIntent pi = restartPendingIntent();
        try {
            am.setExactAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
        } catch (Throwable t) {
            // No exact-alarm permission (Android 12+ default): an
            // inexact alarm still revives us, just possibly later.
            try {
                am.setAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
            } catch (Throwable ignored) {}
        }
    }

    private void cancelScheduledRestart() {
        AlarmManager am = getSystemService(AlarmManager.class);
        if (am != null) {
            try { am.cancel(restartPendingIntent()); }
            catch (Throwable ignored) {}
        }
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        scheduleRestart();
        super.onTaskRemoved(rootIntent);
    }

    /** Forced rebind after task removal: the service may still be
     *  alive with a stale/dead KeyService, in which case start()
     *  would see running && service != null and do nothing. Tear
     *  the binding down (without touching desiredRunning /
     *  manualStop -- this is not a user stop) and start fresh. */
    private void restartService() {
        if (!shouldRevive()) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        IKeyService s = service;
        service = null;
        running = false;
        waiting = false;
        bindPending = false;
        waitingForShizuku = false;
        generation++;
        handler.removeCallbacks(bindTimeout);
        handler.removeCallbacks(giveUpWaiting);
        handler.removeCallbacks(rebind);
        new Thread(() -> {
            try { if (s != null) s.destroy(); } catch (Exception ignored) {}
        }).start();
        try { Shizuku.unbindUserService(args(getPackageName()), conn, true); }
        catch (Throwable ignored) {}
        try { RootService.unbind(conn); } catch (Throwable ignored) {}
        start();
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Redundant rotation sync: DisplayListener alone can miss
        // the rotation change on some builds, leaving KeyService
        // with a stale portrait rotation in landscape (nav-bar
        // band then never matches). Config changes always fire.
        pushDisplayState();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        startForeground(1, notification());
        if (ACTION_STOP.equals(action)) {
            stopAll();
            return START_NOT_STICKY;
        }
        if (ACTION_RESTART.equals(action)) {
            restartService();
            return START_STICKY;
        }
        if (ACTION_TEST_CTS.equals(action)) {
            IKeyService s = service;
            if (s == null) {
                Toast.makeText(this, I18n.t("Shizukuに接続していない"), Toast.LENGTH_SHORT).show();
            } else new Thread(() -> {
                try {
                    boolean ok = s.triggerCts();
                    handler.post(() -> Toast.makeText(this,
                            ok ? I18n.t("かこって検索を呼んだ") : I18n.t("かこって検索が開かなかった（診断タブ確認）"),
                            Toast.LENGTH_LONG).show());
                } catch (RemoteException ignored) {}
            }).start();
            return stopIfIdle(startId);
        }
        if (ACTION_LEARN.equals(action)) {
            IKeyService s = service;
            String target = intent.getStringExtra(EXTRA_TARGET);
            if (s == null) {
                Toast.makeText(this, I18n.t("Shizukuに接続していない"), Toast.LENGTH_SHORT).show();
            } else if (target != null) new Thread(() -> {
                try { s.learn(target); } catch (RemoteException ignored) {}
            }).start();
            return stopIfIdle(startId);
        }
        if (ACTION_TEST_TRIGGER.equals(action)) {
            String trigger = intent.getStringExtra(EXTRA_TRIGGER);
            if (trigger != null) {
                lastTrigger = trigger + I18n.t("（テスト）");
                execute(trigger, Config.action(this, trigger));
            }
            return stopIfIdle(startId);
        }
        if (ACTION_PAUSE.equals(action) || ACTION_RESUME.equals(action)) {
            boolean pause = ACTION_PAUSE.equals(action);
            Config.prefs(this).edit().putBoolean("pausedAll", pause).apply();
            message = pause ? I18n.t("一時停止中")
                    : (service != null ? I18n.t("稼働中")
                            : waiting ? I18n.t("Shizukuの起動を待っている…")
                            : running ? I18n.t("接続中…") : I18n.t("停止中"));
            notifyTile();
            if (service != null) configureDirect();
            startForeground(1, notification());
            return stopIfIdle(startId);
        }
        if (ACTION_PUSH.equals(action)) {
            syncProximitySensor();
            if (service != null) configureDirect();
            else if (running && !bindPending) start();
            return stopIfIdle(startId);
        }
        start();
        return START_STICKY;
    }

    private int stopIfIdle(int startId) {
        if (!running && !waitingForShizuku) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    private void start() {
        String mode = Config.connectionMode(this);
        activeMode = mode;
        if ("root".equals(mode)) { startRoot(); return; }
        if ("wireless".equals(mode)) { startWireless(); return; }
        if (running && service != null) {
            syncProximitySensor();
            configureDirect();
            return;
        }
        if (running && bindPending) return;
        boolean up, granted;
        try {
            up = Shizuku.pingBinder();
            granted = up && Shizuku.checkSelfPermission()
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            up = false;
            granted = false;
        }
        if (!up) {
            if (running) {
                message = I18n.t("Shizukuが停止した（再起動を待っている）");
                return;
            }
            if (!waitingForShizuku) {
                waitingForShizuku = true;
                waiting = true;
                message = I18n.t("Shizukuの起動を待っている…");
                notifyTile();
                handler.postDelayed(giveUpWaiting, SHIZUKU_WAIT_MS);
            }
            return;
        }
        if (!granted) {
            message = I18n.t("Shizukuの許可が必要");
            running = false;
            waiting = false;
            Config.prefs(this).edit().putBoolean("desiredRunning", false).apply();
            notifyTile();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        try {
            running = true;
            generation++;
            bindPending = true;
            Shizuku.bindUserService(args(getPackageName()), conn);
            handler.removeCallbacks(bindTimeout);
            handler.postDelayed(bindTimeout, 10000);
        } catch (Throwable t) {
            bindPending = false;
            message = I18n.t("接続に失敗: ") + t.getMessage();
            running = false;
            waiting = false;
            Config.prefs(this).edit().putBoolean("desiredRunning", false).apply();
            notifyTile();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        notifyTile();
        syncProximitySensor();
        Config.prefs(this).edit()
                .putBoolean("desiredRunning", true).putBoolean("manualStop", false).apply();
        message = I18n.t("接続中…");
    }

    /** Root mode (v0.6.0): KeyService in a root process via libsu. */
    private void startRoot() {
        waitingForShizuku = false;
        waiting = false;
        handler.removeCallbacks(giveUpWaiting);
        if (running && service != null) {
            syncProximitySensor();
            configureDirect();
            return;
        }
        if (running && bindPending) return;
        running = true;
        bindPending = true;
        final int gen = ++generation;
        message = I18n.t("接続中…");
        notifyTile();
        syncProximitySensor();
        Config.prefs(this).edit()
                .putBoolean("desiredRunning", true)
                .putBoolean("manualStop", false).apply();
        new Thread(() -> {
            boolean rootOk;
            try { rootOk = Shell.getShell().isRoot(); }
            catch (Throwable t) { rootOk = false; }
            final boolean ok = rootOk;
            handler.post(() -> {
                if (!running || gen != generation) return;
                if (!ok) {
                    // libsu caches a non-root shell; drop it so a later
                    // grant can succeed without restarting the app.
                    try { Shell.getCachedShell().close(); }
                    catch (Throwable ignored) {}
                    failStart(I18n.t("rootが使えない（suが許可されていない）"));
                    return;
                }
                try {
                    RootService.bind(new Intent(this, RootKeyService.class), conn);
                    handler.removeCallbacks(bindTimeout);
                    handler.postDelayed(bindTimeout, 10000);
                } catch (Throwable t) {
                    failStart(I18n.t("接続に失敗: ") + t.getMessage());
                }
            });
        }).start();
    }

    /** Wireless-debugging mode (v0.6.0): self-connect via libadb. */
    private void startWireless() {
        waitingForShizuku = false;
        waiting = false;
        handler.removeCallbacks(giveUpWaiting);
        if (running && service != null) {
            syncProximitySensor();
            configureDirect();
            return;
        }
        if (running && bindPending) return;
        if (!WirelessAdb.isPaired(this)) {
            message = I18n.t("ワイヤレスデバッグのペアリングが必要（設定タブ）");
            running = false;
            waiting = false;
            Config.prefs(this).edit().putBoolean("desiredRunning", false).apply();
            notifyTile();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        running = true;
        bindPending = true;
        final int gen = ++generation;
        message = I18n.t("接続中…");
        notifyTile();
        syncProximitySensor();
        Config.prefs(this).edit()
                .putBoolean("desiredRunning", true)
                .putBoolean("manualStop", false).apply();
        new Thread(() -> {
            try {
                Runnable onClose = () -> handler.post(() -> {
                    if (gen != generation || !"wireless".equals(activeMode)) return;
                    service = null;
                    bindPending = false;
                    if (running) {
                        message = I18n.t("切断された（再接続中）");
                        notifyTile();
                        scheduleRebind();
                    }
                });
                IKeyService s = WirelessAdb.connectAndLaunch(this, onClose);
                handler.post(() -> {
                    if (!running || gen != generation) {
                        try { s.destroy(); } catch (Throwable ignored) {}
                        return;
                    }
                    bindPending = false;
                    service = s;
                    rebindAttempts = 0;
                    message = I18n.t("稼働中");
                    notifyTile();
                    binderRun(() -> {
                        try {
                            s.setCallback(callback);
                            s.configure(Config.toJson(WatchService.this));
                        } catch (RemoteException ignored) {}
                    });
                    pushDisplayState();
                });
            } catch (Throwable t) {
                handler.post(() -> {
                    if (running && gen == generation) {
                        failStart(I18n.t("接続に失敗: ") + t.getMessage());
                    }
                });
            }
        }).start();
    }

    private void failStart(String msg) {
        bindPending = false;
        running = false;
        waiting = false;
        message = msg;
        Config.prefs(this).edit().putBoolean("desiredRunning", false).apply();
        notifyTile();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void stopAll() {
        cancelScheduledRestart();
        stopHoldRamp();
        IKeyService s = service;
        service = null;
        running = false;
        waiting = false;
        bindPending = false;
        waitingForShizuku = false;
        final int gen = ++generation;
        handler.removeCallbacks(bindTimeout);
        notifyTile();
        syncProximitySensor();
        handler.removeCallbacks(giveUpWaiting);
        handler.removeCallbacks(rebind);
        Config.prefs(this).edit()
                .putBoolean("desiredRunning", false).putBoolean("manualStop", true)
                .putBoolean("pausedAll", false).apply();
        message = I18n.t("停止中");
        new Thread(() -> {
            try { if (s != null) s.destroy(); } catch (Exception ignored) {}
            handler.post(() -> {
                if (gen != generation || running) return;
                try { Shizuku.unbindUserService(args(getPackageName()), conn, true); }
                catch (Throwable ignored) {}
                try { RootService.unbind(conn); } catch (Throwable ignored) {}
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            });
        }).start();
    }

    private Notification notification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null && nm.getNotificationChannel("keys") == null) {
            nm.createNotificationChannel(new NotificationChannel(
                    "keys", "ColorKeys", NotificationManager.IMPORTANCE_LOW));
        }
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, WatchService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "keys")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(Config.prefs(this).getBoolean("pausedAll", false)
                        ? I18n.t("ColorKeys 一時停止中") : I18n.t("ColorKeys 稼働中"))
                .setContentText(Config.prefs(this).getBoolean("pausedAll", false)
                        ? I18n.t("トリガーを一時停止している（タイル／アプリで再開）")
                        : I18n.t("ボタンとナビバーを見張っている"))
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, I18n.t("停止"), stop).build())
                .setOngoing(true)
                .build();
    }

    private void vibrate() {
        Vibrator v = getSystemService(Vibrator.class);
        if (v == null) return;
        int style = Config.prefs(this).getInt("hapticStyle", 0);
        int ms = Config.prefs(this).getInt("vibrateMs", 28);
        if (ms <= 0) return;

        VibrationEffect effect;
        if (Build.VERSION.SDK_INT >= 29 && style == 1) {
            effect = VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK);
        } else if (style == 2) {
            long[] timings = new long[]{0, Math.max(15, ms / 2), 45, Math.max(15, ms / 2)};
            int[] amps = new int[]{0, 220, 0, 255};
            effect = VibrationEffect.createWaveform(timings, amps, -1);
        } else if (style == 3) {
            effect = VibrationEffect.createOneShot(Math.min(150, ms + 35), 255);
        } else {
            effect = VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE);
        }

        if (Build.VERSION.SDK_INT >= 33) {
            VibrationAttributes attrs = new VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_ACCESSIBILITY)
                    .build();
            v.vibrate(effect, attrs);
        } else {
            v.vibrate(effect);
        }
    }

    // ---------- CTS hold ramp + toggle feedback (v0.5.0) ----------

    private long rampEndsAt = 0;
    private int rampGen = 0;
    private boolean rampPlaying = false;
    private Runnable pendingRampTask = null;

    /** Haptic crescendo while a CTS hold is in progress.
     *  For nav_hold, vibrate is NOT called at all during the initial
     *  grace period (navHoldRampDelayMs, default 180 ms, clamped so
     *  short navHoldMs values such as 200 ms still work cleanly).
     *  Using postDelayed instead of a leading zero-amplitude waveform
     *  segment guarantees no motor kick on brief taps or on the first
     *  tap of a double tap across all vibrator HALs. */
    private void startHoldRamp(String triggerId, int durationMs) {
        stopHoldRamp();
        if (Config.prefs(this).getBoolean("pausedAll", false)) return;
        if (!Config.prefs(this).getBoolean("vibrate", true)) return;
        Vibrator v = getSystemService(Vibrator.class);
        if (v == null || !v.hasVibrator()) return;
        final int total = Math.max(120, Math.min(1000, durationMs));
        final int rawDelay = "nav_hold".equals(triggerId)
                ? Config.prefs(this).getInt("navHoldRampDelayMs", 180) : 0;
        // Always leave at least 80 ms for the crescendo so navHoldMs=200
        // becomes e.g. 120 ms silent + 80 ms ramp.
        final int delay = Math.max(0, Math.min(rawDelay, total - 80));
        final int rampDuration = total - delay;
        final int myGen = ++rampGen;
        Runnable startTask = () -> {
            if (myGen != rampGen) return;
            pendingRampTask = null;
            if (Config.prefs(this).getBoolean("pausedAll", false)) return;
            if (!Config.prefs(this).getBoolean("vibrate", true)) return;
            Vibrator vib = getSystemService(Vibrator.class);
            if (vib == null || !vib.hasVibrator()) return;
            int steps = Math.max(3, Math.min(8, rampDuration / 40));
            long[] timings = new long[steps + 1];
            int[] amps = new int[steps + 1];
            timings[0] = 0;
            amps[0] = 0;
            int stepMs = rampDuration / steps;
            int sum = 0;
            for (int i = 1; i <= steps; i++) {
                int seg = (i == steps) ? (rampDuration - sum) : stepMs;
                timings[i] = Math.max(1, seg);
                sum += seg;
                // 40 -> 255 ramp
                amps[i] = 40 + (215 * i) / steps;
            }
            rampEndsAt = System.currentTimeMillis() + rampDuration;
            rampPlaying = true;
            try {
                VibrationEffect effect =
                        VibrationEffect.createWaveform(timings, amps, -1);
                if (Build.VERSION.SDK_INT >= 33) {
                    vib.vibrate(effect, new VibrationAttributes.Builder()
                            .setUsage(VibrationAttributes.USAGE_ACCESSIBILITY)
                            .build());
                } else {
                    vib.vibrate(effect);
                }
            } catch (Throwable ignored) {
                rampPlaying = false;
                rampEndsAt = 0;
            }
        };
        if (delay <= 0) {
            startTask.run();
        } else {
            pendingRampTask = startTask;
            handler.postDelayed(startTask, delay);
        }
    }

    private void stopHoldRamp() {
        rampGen++;
        if (pendingRampTask != null) {
            handler.removeCallbacks(pendingRampTask);
            pendingRampTask = null;
        }
        // Only cancel an actively playing ramp cut short before its
        // natural end; never touch a fire-time vibration (e.g.
        // nav_double firing right after the first tap is cancelled).
        if (!rampPlaying) return;
        rampPlaying = false;
        if (System.currentTimeMillis() > rampEndsAt - 40) {
            rampEndsAt = 0;
            return;
        }
        Vibrator v = getSystemService(Vibrator.class);
        if (v != null) {
            try { v.cancel(); } catch (Throwable ignored) {}
        }
        rampEndsAt = 0;
    }

    static boolean isToggleAction(String action) {
        switch (action) {
            case "sound_cycle":
            case "dnd_toggle":
            case "flashlight":
            case "rotate_toggle":
            case "screen_record":
            case "wifi_toggle":
            case "bluetooth_toggle":
            case "keep_awake":
            case "nfc_toggle":
            case "hotspot_toggle":
            case "torch_strength":
                return true;
            default:
                return false;
        }
    }

    /** ON = rising double pulse, OFF = single low pulse, so the
     *  resulting state is readable by touch. Respects the vibrate
     *  setting. Call only with a known result state. */
    private void toggleHaptic(boolean on) {
        if (!Config.prefs(this).getBoolean("vibrate", true)) return;
        Vibrator v = getSystemService(Vibrator.class);
        if (v == null || !v.hasVibrator()) return;
        int base = Math.max(15, Config.prefs(this).getInt("vibrateMs", 28));
        long[] timings;
        int[] amps;
        if (on) {
            timings = new long[]{0, base, 40, base + 15};
            amps = new int[]{0, 130, 0, 255};
        } else {
            timings = new long[]{0, base + 30};
            amps = new int[]{0, 90};
        }
        try {
            VibrationEffect effect =
                    VibrationEffect.createWaveform(timings, amps, -1);
            if (Build.VERSION.SDK_INT >= 33) {
                v.vibrate(effect, new VibrationAttributes.Builder()
                        .setUsage(VibrationAttributes.USAGE_ACCESSIBILITY)
                        .build());
            } else {
                v.vibrate(effect);
            }
        } catch (Throwable ignored) {}
    }

    /** Toast (always, like the existing toggle toasts) + ON/OFF
     *  haptic. Safe from any thread. */
    private void toggleFeedback(String label, boolean on) {
        handler.post(() -> {
            Toast.makeText(this, label, Toast.LENGTH_SHORT).show();
            toggleHaptic(on);
        });
    }

    // ---------- actions (app side) ----------

    private void execute(String triggerId, String action) {
        switch (action) {
            case "none": break;
            case "camera": {
                launchCamera();
                if ("power_double".equals(triggerId)) {
                    // The system double-press gesture is suppressed in
                    // KeyService, but if a wallet still races to the
                    // foreground, pull the camera back in front of it.
                    handler.postDelayed(this::guardWalletForeground, 150);
                    handler.postDelayed(this::guardWalletForeground, 400);
                    handler.postDelayed(this::guardWalletForeground, 900);
                }
                break;
            }
            case "sound_cycle": cycleSoundMode(); break;
            case "dnd_toggle": toggleDnd(); break;
            case "volume_panel": showVolumePanel(); break;
            case "rotate_toggle": toggleAutoRotate(); break;
            case "last_app": switchToLastApp(); break;
            case "flashlight": toggleTorch(); break;
            case "screenshot": shell("input keyevent 120"); break;
            case "home": shell("input keyevent 3"); break;
            case "recents": shell("input keyevent 187"); break;
            case "notifications": shell("cmd statusbar expand-notifications"); break;
            case "qs": shell("cmd statusbar expand-settings"); break;
            case "media": mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); break;
            case "next": mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT); break;
            case "prev": mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS); break;
            case "media_stop": mediaKey(KeyEvent.KEYCODE_MEDIA_STOP); break;
            case "seek_forward": mediaKey(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD); break;
            case "seek_back": mediaKey(KeyEvent.KEYCODE_MEDIA_REWIND); break;
            case "volume_up": adjustVolume(true); break;
            case "volume_down": adjustVolume(false); break;
            case "brightness_up": adjustBrightness(true); break;
            case "brightness_down": adjustBrightness(false); break;
            case "zoom_in": shellOrToast("input keyevent 168"); break;
            case "zoom_out": shellOrToast("input keyevent 169"); break;
            case "screen_record": toggleScreenRecord(); break;
            case "wifi_toggle": toggleWifi(); break;
            case "bluetooth_toggle": toggleBluetooth(); break;
            case "shell_cmd": runShellCmd(triggerId); break;
            case "intent": openIntentUri(triggerId); break;
            case "shortcut": openShortcut(triggerId); break;
            case "lock": shell("input keyevent 223"); break;
            case "power_menu": showPowerMenu(); break;
            case "wallet": launchPackage("com.google.android.apps.walletnfcrel",
                    I18n.t("Googleウォレットが見つからない")); break;
            case "lens": launchPackage("com.google.ar.lens",
                    I18n.t("Googleレンズが見つからない")); break;
            case "app_split": launchAppWindowed(triggerId, 3); break;
            case "app_freeform": launchAppWindowed(triggerId, 5); break;
            case "keep_awake": toggleKeepAwake(); break;
            case "nfc_toggle": toggleNfc(); break;
            case "hotspot_toggle": toggleHotspot(); break;
            case "camera_video": launchCameraMode(true); break;
            case "camera_selfie": launchCameraMode(false); break;
            case "paste_clipboard": pasteClipboard(); break;
            case "torch_strength": cycleTorchStrength(); break;
            case "macro": runMacro(triggerId); break;
            case "app": {
                String pkg = Config.appPkg(this, triggerId);
                Intent i = pkg.isEmpty() ? null
                        : getPackageManager().getLaunchIntentForPackage(pkg);
                ComponentName cn = i != null ? i.getComponent() : null;
                if (cn != null && service != null
                        && cn.flattenToString().matches("[A-Za-z0-9._$/]+")) {
                    shell("am start -n '" + cn.flattenToString() + "'"
                            + " -a android.intent.action.MAIN"
                            + " -c android.intent.category.LAUNCHER -f 0x10200000");
                } else if (i != null) {
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { startActivity(i); } catch (Exception e) {
                        Toast.makeText(this, I18n.t("指定アプリが開けない"), Toast.LENGTH_LONG).show();
                    }
                } else {
                    Toast.makeText(this, I18n.t("指定アプリが開けない（未選択か削除済み）"),
                            Toast.LENGTH_LONG).show();
                }
                break;
            }
            case "url": {
                String url = Config.triggerUrl(this, triggerId).trim();
                if (url.isEmpty()) {
                    Toast.makeText(this, I18n.t("URLが未設定だよ"), Toast.LENGTH_SHORT).show();
                    break;
                }
                if (service != null) {
                    String safe = url.replace("'", "'\\''");
                    shell("am start -a android.intent.action.VIEW -d '" + safe + "'");
                } else {
                    try {
                        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(i);
                    } catch (Exception e) {
                        Toast.makeText(this, I18n.t("URLを開けなかった"), Toast.LENGTH_SHORT).show();
                    }
                }
                break;
            }
            default:
                IKeyService s = service;
                if (s != null) new Thread(() -> {
                    try {
                        if ("cts".equals(action)) s.triggerCts();
                        else if ("gemini".equals(action)) s.triggerGemini();
                    } catch (RemoteException ignored) {}
                }).start();
                break;
        }
    }



    /** App-side twin of KeyService.firePowerMenu (macro steps and
     *  test execution run here): synthetic power-key long-press via
     *  the shell service, falling back only on command errors. */
    private final AtomicBoolean powerMenuBusy = new AtomicBoolean(false);

    private void showPowerMenu() {
        if (service == null) {
            Toast.makeText(this, I18n.t("Shizukuに接続していない"),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        if (!powerMenuBusy.compareAndSet(false, true)) return;
        new Thread(() -> {
            try {
                try { Thread.sleep(150); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                String lp = shellSync("settings get global power_button_long_press");
                boolean longPressIsMenu = "1".equals(lp == null ? "" : lp.trim());
                diagLog("power_menu: power_button_long_press=" + lp);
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
                    String out = shellSync(cmd);
                    boolean bad = out == null || out.toLowerCase(java.util.Locale.US)
                            .matches(".*(error|exception|unknown|usage|invalid).*");
                    diagLog("power_menu: " + cmd + " -> "
                            + (out == null || out.isEmpty() ? "(no output)" : out)
                            + (bad ? " [failed, trying next]" : ""));
                    if (!bad) return;
                }
                diagLog("power_menu: all routes failed");
            } finally {
                powerMenuBusy.set(false);
            }
        }).start();
    }

    private void launchPackage(String pkg, String missingMsg) {
        Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) {
            Toast.makeText(this, missingMsg, Toast.LENGTH_LONG).show();
            diagLog("launchPackage missing: " + pkg);
            return;
        }
        ComponentName cn = i.getComponent();
        // Shell start is preferred: it also works while the keyguard is
        // up (the app may still require unlocking to show contents).
        if (service != null && cn != null
                && cn.flattenToString().matches("[A-Za-z0-9._$/]+")) {
            shell("am start -n '" + cn.flattenToString() + "'"
                    + " -a android.intent.action.MAIN"
                    + " -c android.intent.category.LAUNCHER -f 0x10200000");
            diagLog("launchPackage " + pkg + " via shell"
                    + (keyguardLocked() ? " (locked)" : ""));
            return;
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { startActivity(i); } catch (Exception e) {
            Toast.makeText(this, missingMsg, Toast.LENGTH_LONG).show();
        }
    }

    /** Split-screen (mode 3) / freeform (mode 5) launch via shell
     *  `am start --windowing-mode`. Unverified on ColorOS: if the
     *  command errors, fall back to a normal launch and log it. */
    private void launchAppWindowed(String triggerId, int mode) {
        String pkg = Config.appPkg(this, triggerId);
        Intent i = pkg.isEmpty() ? null
                : getPackageManager().getLaunchIntentForPackage(pkg);
        ComponentName cn = i != null ? i.getComponent() : null;
        if (cn == null) {
            Toast.makeText(this, I18n.t("指定アプリが開けない（未選択か削除済み）"),
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (service == null) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { startActivity(i); } catch (Exception ignored) {}
            diagLog("windowed launch mode=" + mode
                    + " fell back (no shell): " + pkg);
            return;
        }
        new Thread(() -> {
            String comp = cn.flattenToString();
            String cmd = "am start --windowing-mode " + mode
                    + (mode == 3 ? " --activity-launch-adjacent" : "")
                    + " -n '" + comp + "' -a android.intent.action.MAIN"
                    + " -c android.intent.category.LAUNCHER -f 0x10200000";
            String out = shellSync(cmd);
            boolean bad = out == null || out.contains("Error")
                    || out.contains("Exception") || out.contains("Unknown option");
            diagLog("windowed launch mode=" + mode + " pkg=" + pkg
                    + " out=" + out + (bad ? " -> fallback" : ""));
            if (bad) {
                shellSync("am start -n '" + comp + "'"
                        + " -a android.intent.action.MAIN"
                        + " -c android.intent.category.LAUNCHER -f 0x10200000");
            }
        }).start();
    }

    private void toggleKeepAwake() {
        boolean on = Config.prefs(this).getBoolean("keepAwakeOn", false);
        if (service == null) {
            Toast.makeText(this, I18n.t("Shizukuに接続していない"),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            if (!on) {
                String cur = shellSync("settings get system screen_off_timeout");
                int orig = 30000;
                try { orig = Integer.parseInt(cur.trim()); } catch (Exception ignored) {}
                String putOut = shellSync("settings put system screen_off_timeout 2147483647");
                if (putOut == null) {
                    toastAsync(I18n.t("画面常時点灯の切替に失敗した"));
                    return;
                }
                Config.prefs(this).edit()
                        .putInt("keepAwakeOrigTimeout", orig)
                        .putBoolean("keepAwakeOn", true).apply();
                diagLog("keep_awake on (orig timeout=" + orig + ")");
                toggleFeedback(I18n.t("画面常時点灯 ON"), true);
            } else {
                int orig = Config.prefs(this).getInt("keepAwakeOrigTimeout", 30000);
                if (orig <= 0 || orig == Integer.MAX_VALUE) orig = 30000;
                String putOut = shellSync("settings put system screen_off_timeout " + orig);
                if (putOut == null) {
                    toastAsync(I18n.t("画面常時点灯の切替に失敗した"));
                    return;
                }
                Config.prefs(this).edit().putBoolean("keepAwakeOn", false).apply();
                diagLog("keep_awake off (timeout restored=" + orig + ")");
                toggleFeedback(I18n.t("画面常時点灯 OFF"), false);
            }
        }).start();
    }

    private void toggleNfc() {
        if (service == null) {
            Toast.makeText(this, I18n.t("Shizukuに接続していない"),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            boolean on = "1".equals(shellSync("settings get global nfc_on"));
            String out = shellSync("cmd nfc " + (on ? "disable" : "enable"));
            if (out == null || out.toLowerCase(java.util.Locale.US).contains("error")
                    || out.contains("Exception")
                    || out.toLowerCase(java.util.Locale.US).contains("unknown")) {
                out = shellSync("svc nfc " + (on ? "disable" : "enable"));
            }
            String after = shellSync("settings get global nfc_on");
            boolean ok = on ? !"1".equals(after) : "1".equals(after);
            diagLog("nfc_toggle " + (on ? "on->off" : "off->on")
                    + " out=" + out + " after=" + after);
            if (ok) toggleFeedback("NFC " + (on ? "OFF" : "ON"), !on);
            else toastAsync(I18n.t("NFC の切替に失敗"));
        }).start();
    }

    private void toggleHotspot() {
        if (service == null) {
            Toast.makeText(this, I18n.t("Shizukuに接続していない"),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            String status = shellSync("cmd wifi status");
            String low = status == null ? ""
                    : status.toLowerCase(java.util.Locale.US);
            boolean on = low.contains("soft ap") && low.contains("enabled")
                    || "1".equals(shellSync("settings get global wifi_ap_on"));
            String out = shellSync("cmd connectivity tether "
                    + (on ? "stop" : "start"));
            if (out == null || out.toLowerCase(java.util.Locale.US).contains("error")
                    || out.contains("Exception")
                    || out.toLowerCase(java.util.Locale.US).contains("unknown")) {
                // stop-softap only stops; starting needs a saved config,
                // which start-softap without arguments may reuse on
                // some builds. Never create an open network ourselves.
                out = shellSync(on ? "cmd wifi stop-softap"
                        : "cmd wifi start-softap");
            }
            diagLog("hotspot_toggle " + (on ? "on->off" : "off->on")
                    + " out=" + out);
            boolean ok = out != null
                    && !out.toLowerCase(java.util.Locale.US).contains("error")
                    && !out.contains("Exception")
                    && !out.toLowerCase(java.util.Locale.US).contains("unknown");
            if (ok) {
                toggleFeedback(I18n.t("テザリング ") + (on ? "OFF" : "ON"), !on);
            } else toastAsync(I18n.t("テザリングの切替に失敗"));
        }).start();
    }

    private void launchCameraMode(boolean video) {
        boolean secure = keyguardLocked();
        String act = video
                ? (secure ? "android.media.action.VIDEO_CAPTURE_SECURE"
                        : MediaStore.ACTION_VIDEO_CAPTURE)
                : (secure ? MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE
                        : MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
        if (service != null) {
            String extra = video ? ""
                    : " --ei android.intent.extras.CAMERA_FACING 1"
                            + " --ez android.intent.extra.USE_FRONT_CAMERA true";
            shell("am start -a " + act + extra
                    + " || am start -a " + (video
                            ? MediaStore.ACTION_VIDEO_CAPTURE
                            : MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                    + extra);
            diagLog("camera_mode " + (video ? "video" : "selfie")
                    + " secure=" + secure);
        } else {
            Intent i = new Intent(act);
            if (!video) {
                i.putExtra("android.intent.extras.CAMERA_FACING", 1);
                i.putExtra("android.intent.extra.USE_FRONT_CAMERA", true);
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { startActivity(i); } catch (Exception e) {
                Toast.makeText(this, I18n.t("カメラを開けなかった"),
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    /** Paste via KEYCODE_PASTE: the focused app inserts the clipboard
     *  itself, so Japanese / long text survive (unlike `input text`).
     *  Needs a focused text field; reading the clipboard from the
     *  background is restricted, so we never inspect its contents. */
    private void pasteClipboard() {
        if (!shell("input keyevent 279")) {
            Toast.makeText(this, I18n.t("Shizukuに接続していない"),
                    Toast.LENGTH_SHORT).show();
            diagLog("paste_clipboard: no shell");
            return;
        }
        diagLog("paste_clipboard: KEYCODE_PASTE sent"
                + " (needs a focused text field)");
    }

    private void cycleTorchStrength() {
        CameraManager cm = getSystemService(CameraManager.class);
        if (cm == null) return;
        if (Build.VERSION.SDK_INT < 33) {
            Toast.makeText(this, I18n.t("この端末は懐中電灯の明るさ調整に未対応"),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            for (String id : cm.getCameraIdList()) {
                CameraCharacteristics cc = cm.getCameraCharacteristics(id);
                if (!Boolean.TRUE.equals(
                        cc.get(CameraCharacteristics.FLASH_INFO_AVAILABLE))) {
                    continue;
                }
                Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                if (facing != null
                        && facing != CameraCharacteristics.LENS_FACING_BACK) {
                    continue;
                }
                Integer max = cc.get(CameraCharacteristics
                        .FLASH_INFO_STRENGTH_MAXIMUM_LEVEL);
                if (max == null || max <= 1) {
                    Toast.makeText(this,
                            I18n.t("この端末は懐中電灯の明るさ調整に未対応"),
                            Toast.LENGTH_SHORT).show();
                    diagLog("torch_strength unsupported max=" + max);
                    return;
                }
                boolean on = Boolean.TRUE.equals(torchState.get(id));
                int cur = on ? torchLevel.getOrDefault(id, max) : 0;
                int[] levels = {Math.max(1, max / 3),
                        Math.max(1, (max * 2) / 3), max};
                int next = levels[0];
                for (int lv : levels) {
                    if (lv > cur) { next = lv; break; }
                }
                cm.turnOnTorchWithStrengthLevel(id, next);
                torchState.put(id, true);
                torchLevel.put(id, next);
                diagLog("torch_strength level=" + next + "/" + max);
                toggleFeedback(I18n.t("懐中電灯の明るさ ") + next + "/" + max, true);
                return;
            }
            Toast.makeText(this, I18n.t("この端末は懐中電灯の明るさ調整に未対応"),
                    Toast.LENGTH_SHORT).show();
        } catch (CameraAccessException | RuntimeException e) {
            Toast.makeText(this, I18n.t("ライトを切り替えられない（カメラ使用中など）"),
                    Toast.LENGTH_SHORT).show();
            diagLog("torch_strength failed: " + e);
        }
    }

    /** Up to 3 actions in sequence with per-step delays. Steps run
     *  through execute(), so parameter actions share this trigger's
     *  app/url/shell parameters. */
    private void runMacro(String triggerId) {
        String[][] steps = Config.macroSteps(this, triggerId);
        if (steps.length == 0) {
            Toast.makeText(this, I18n.t("マクロが未設定だよ"),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        diagLog("macro " + triggerId + " steps=" + steps.length);
        long at = 0;
        for (String[] step : steps) {
            final String act = step[0];
            handler.postDelayed(() -> execute(triggerId, act), at);
            int delay = 0;
            try { delay = Integer.parseInt(step[1]); } catch (Exception ignored) {}
            at += delay;
        }
    }

    private void shellOrToast(String cmd) {
        if (!shell(cmd)) {
            Toast.makeText(this, I18n.t("Shizukuに接続していない"), Toast.LENGTH_SHORT).show();
        }
    }

    /** Runs a shell command via the Shizuku service and returns its
     *  output ("" when unavailable). Call off the main thread. */
    private String shellSync(String cmd) {
        IKeyService s = service;
        if (s == null) return null;
        try {
            String out = s.shell(cmd);
            return out == null ? "" : out.trim();
        } catch (RemoteException e) {
            return null;
        }
    }

    private void diagLog(String msg) {
        IKeyService s = service;
        if (s == null) return;
        binderRun(() -> {
            try { s.log(msg); } catch (RemoteException ignored) {}
        });
    }

    private void toastAsync(String msg) {
        handler.post(() -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show());
    }

    private void adjustVolume(boolean up) {
        AudioManager am = getSystemService(AudioManager.class);
        if (am == null) { shellOrToast("input keyevent " + (up ? 24 : 25)); return; }
        try {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    up ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                    AudioManager.FLAG_SHOW_UI);
        } catch (Exception e) {
            shellOrToast("input keyevent " + (up ? 24 : 25));
        }
    }

    private void adjustBrightness(boolean up) {
        int mode = Settings.System.getInt(getContentResolver(),
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
        if (mode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC) {
            Toast.makeText(this, I18n.t("自動明るさONのため明るさ変更は効かないよ"),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        int cur = Settings.System.getInt(getContentResolver(),
                Settings.System.SCREEN_BRIGHTNESS, 128);
        int next = Math.max(5, Math.min(255, cur + (up ? 26 : -26)));
        if (!shell("settings put system screen_brightness " + next)) {
            try {
                Settings.System.putInt(getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS, next);
            } catch (Exception e) {
                Toast.makeText(this, I18n.t("明るさを変更できなかった"),
                        Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void toggleScreenRecord() {
        if (service == null) {
            Toast.makeText(this, I18n.t("Shizukuに接続していない"), Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            String pidFile = "/data/local/tmp/colorkeys_screenrecord.pid";
            String pid = shellSync("cat " + pidFile + " 2>/dev/null");
            boolean alive = pid != null && pid.matches("[0-9]+")
                    && "alive".equals(shellSync(
                            "kill -0 " + pid + " 2>/dev/null && echo alive"));
            if (alive) {
                shellSync("kill -INT " + pid + "; rm -f " + pidFile);
                diagLog("screen_record stopped pid=" + pid);
                toggleFeedback(I18n.t("画面録画を停止した（Movies/ColorKeys）"), false);
                return;
            }
            String ts = new java.text.SimpleDateFormat("yyyyMMdd_HHmmss",
                    java.util.Locale.US).format(new java.util.Date());
            String path = "/sdcard/Movies/ColorKeys/colorkeys_" + ts + ".mp4";
            String out = shellSync("mkdir -p /sdcard/Movies/ColorKeys"
                    + " && (screenrecord --time-limit 180 '" + path
                    + "' >/dev/null 2>&1 & echo $! > " + pidFile + "; cat "
                    + pidFile + ")");
            diagLog("screen_record started pid=" + out + " path=" + path);
            if (out != null && out.trim().matches("[0-9]+")) {
                toggleFeedback(I18n.t("画面録画を開始した（最大3分）"), true);
            } else {
                toastAsync(I18n.t("画面録画の開始に失敗した"));
            }
        }).start();
    }

    private void toggleWifi() {
        if (service == null) {
            Toast.makeText(this, I18n.t("Shizukuに接続していない"), Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            String status = shellSync("cmd wifi status");
            boolean on = status != null && status.toLowerCase(
                    java.util.Locale.US).contains("wifi is enabled");
            if (status == null || status.isEmpty()
                    || status.toLowerCase(java.util.Locale.US).contains("error")) {
                String g = shellSync("settings get global wifi_on");
                on = "1".equals(g);
            }
            String out = shellSync("cmd wifi set-wifi-enabled "
                    + (on ? "disabled" : "enabled"));
            if (out == null || out.toLowerCase(java.util.Locale.US)
                    .contains("error") || out.contains("Exception")) {
                out = shellSync("svc wifi " + (on ? "disable" : "enable"));
            }
            diagLog("wifi_toggle " + (on ? "on->off" : "off->on") + " out=" + out);
            boolean ok = out != null && !out.toLowerCase(java.util.Locale.US)
                    .contains("error") && !out.contains("Exception");
            if (ok) toggleFeedback("Wi-Fi " + (on ? "OFF" : "ON"), !on);
            else toastAsync(I18n.t("Wi-Fi の切替に失敗"));
        }).start();
    }

    private void toggleBluetooth() {
        if (service == null) {
            Toast.makeText(this, I18n.t("Shizukuに接続していない"), Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            boolean on = "1".equals(shellSync("settings get global bluetooth_on"));
            String out = shellSync("cmd bluetooth_manager "
                    + (on ? "disable" : "enable"));
            if (out == null || out.toLowerCase(java.util.Locale.US)
                    .contains("error") || out.contains("Exception")
                    || out.toLowerCase(java.util.Locale.US).contains("unknown")) {
                out = shellSync("svc bluetooth " + (on ? "disable" : "enable"));
            }
            diagLog("bluetooth_toggle " + (on ? "on->off" : "off->on")
                    + " out=" + out);
            boolean ok = out != null && !out.toLowerCase(java.util.Locale.US)
                    .contains("error") && !out.contains("Exception")
                    && !out.toLowerCase(java.util.Locale.US).contains("unknown");
            if (ok) toggleFeedback("Bluetooth " + (on ? "OFF" : "ON"), !on);
            else toastAsync(I18n.t("Bluetooth の切替に失敗"));
        }).start();
    }

    private void runShellCmd(String triggerId) {
        String cmd = Config.triggerString(this, "shell", triggerId).trim();
        if (cmd.isEmpty()) {
            Toast.makeText(this, I18n.t("シェルコマンドが未設定だよ"), Toast.LENGTH_SHORT).show();
            return;
        }
        if (service == null) {
            Toast.makeText(this, I18n.t("Shizukuに接続していない"), Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            String out = shellSync(cmd);
            // TM-005: diagnostics get pasted into public issues, so
            // never log the user command or its output (may carry
            // tokens); trigger and success/failure only.
            diagLog("shell_cmd " + triggerId
                    + (out == null ? " failed" : " ok"));
        }).start();
    }

    private void openIntentUri(String triggerId) {
        String uri = Config.triggerString(this, "intent", triggerId).trim();
        if (uri.isEmpty()) {
            Toast.makeText(this, I18n.t("Intent URIが未設定だよ"), Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent i = Intent.parseUri(uri, Intent.URI_INTENT_SCHEME);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, I18n.t("Intentを開けなかった: ") + e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void openShortcut(String triggerId) {
        String spec = Config.triggerString(this, "shortcut", triggerId).trim();
        int slash = spec.indexOf('/');
        if (slash <= 0 || slash == spec.length() - 1) {
            Toast.makeText(this,
                    I18n.t("ショートカット形式が違うよ（パッケージ名/ショートカットID）"),
                    Toast.LENGTH_LONG).show();
            return;
        }
        String pkg = spec.substring(0, slash);
        String id = spec.substring(slash + 1);
        LauncherApps la = getSystemService(LauncherApps.class);
        if (la == null) return;
        try {
            if (!la.hasShortcutHostPermission()) {
                Toast.makeText(this,
                        I18n.t("ショートカット起動にはホームアプリ権限が必要だよ"),
                        Toast.LENGTH_LONG).show();
                // TM-005: package only, not the full spec.
                diagLog("shortcut: no host permission for " + pkg);
                return;
            }
            java.util.List<ShortcutInfo> list = la.getShortcuts(
                    new LauncherApps.ShortcutQuery()
                            .setPackage(pkg)
                            .setShortcutIds(java.util.Collections.singletonList(id))
                            .setQueryFlags(LauncherApps.ShortcutQuery
                                    .FLAG_MATCH_DYNAMIC
                                    | LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST
                                    | LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED),
                    android.os.Process.myUserHandle());
            if (list == null || list.isEmpty()) {
                Toast.makeText(this, I18n.t("ショートカットが見つからない: ") + spec,
                        Toast.LENGTH_LONG).show();
                return;
            }
            la.startShortcut(list.get(0), null, null);
        } catch (Exception e) {
            Toast.makeText(this, I18n.t("ショートカットを開けなかった: ") + e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    /** MAIN/LAUNCHER component of the default camera app, cached.
     *  The camera package comes from resolving STILL_IMAGE_CAMERA;
     *  with several cameras and no default (chooser) the stock
     *  OPLUS camera is used, mirroring the shell-side resolution. */
    private ComponentName cameraLauncherComponent() {
        ComponentName cached = cameraLauncherComponent;
        if (cached != null || cameraLauncherTried) return cached;
        cameraLauncherTried = true;
        try {
            PackageManager pm = getPackageManager();
            Intent still = new Intent(
                    MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                    .addCategory(Intent.CATEGORY_DEFAULT);
            android.content.pm.ResolveInfo ri =
                    pm.resolveActivity(still, 0);
            String pkg = null;
            if (ri != null && ri.activityInfo != null
                    && !"android".equals(ri.activityInfo.packageName)
                    && !ri.activityInfo.name.contains("Resolver")
                    && !ri.activityInfo.name.contains("Chooser")) {
                pkg = ri.activityInfo.packageName;
            }
            if (pkg == null) {
                for (String cand : new String[]{
                        "com.oplus.camera", "com.oppo.camera"}) {
                    if (pm.getLaunchIntentForPackage(cand) != null) {
                        pkg = cand;
                        break;
                    }
                }
            }
            if (pkg != null) {
                Intent launch = pm.getLaunchIntentForPackage(pkg);
                if (launch != null) cached = launch.getComponent();
            }
        } catch (Exception ignored) {}
        cameraLauncherComponent = cached;
        diagLog("camera launcher activity: " + (cached != null
                ? cached.flattenToShortString()
                : "unresolved (still-image fallback)"));
        return cached;
    }

    private void launchCamera() {
        boolean secure = keyguardLocked();
        String camAction = secure
                ? MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE
                : MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA;
        // Unlocked: launch the camera app's launcher component, the
        // same shape as a specified-app launch (measured faster than
        // the still-image activity). Locked: secure intent only --
        // a launcher start would open behind the keyguard.
        ComponentName launcher = secure ? null : cameraLauncherComponent();
        String route = secure ? "secure"
                : launcher != null ? "launcher" : "still-image";
        diagLog("camera launch route=" + route
                + (launcher != null
                        ? " component=" + launcher.flattenToShortString() : ""));
        if (service != null) {
            StringBuilder cmd = new StringBuilder();
            if (launcher != null
                    && launcher.flattenToString().matches("[A-Za-z0-9._$/]+")) {
                cmd.append("am start -n '").append(launcher.flattenToString())
                   .append("' -a android.intent.action.MAIN")
                   .append(" -c android.intent.category.LAUNCHER -f 0x10200000")
                   .append(" || ");
            }
            cmd.append("am start -a ").append(camAction);
            if (secure) {
                cmd.append(" || am start -a ")
                   .append(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
            }
            cmd.append(" || input keyevent 27");
            shell(cmd.toString());
        } else {
            Intent i;
            if (launcher != null) {
                i = new Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_LAUNCHER)
                        .setComponent(launcher)
                        .addFlags(0x10200000);
            } else {
                i = new Intent(camAction);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            try { startActivity(i); } catch (Exception e) {
                if (launcher == null) {
                    Toast.makeText(this, I18n.t("カメラを開けなかった"),
                            Toast.LENGTH_LONG).show();
                } else {
                    // Launcher component went stale: forget it and
                    // fall back to the still-image intent once.
                    cameraLauncherComponent = null;
                    cameraLauncherTried = false;
                    Intent fb = new Intent(camAction);
                    fb.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { startActivity(fb); } catch (Exception e2) {
                        Toast.makeText(this, I18n.t("カメラを開けなかった"),
                                Toast.LENGTH_LONG).show();
                    }
                }
            }
        }
    }

    private void guardWalletForeground() {
        IKeyService s = service;
        if (s == null) return;
        new Thread(() -> {
            try {
                String out = s.shell("dumpsys activity activities"
                        + " | grep -E 'topResumedActivity=|mResumedActivity='"
                        + " | head -n 1");
                String pkg = parseForegroundPackage(out);
                String lower = pkg.toLowerCase(java.util.Locale.US);
                if (lower.contains("wallet")
                        || "com.google.android.apps.nbu.paisa.user".equals(lower)) {
                    if (pkg.matches("[A-Za-z0-9._]+")) {
                        s.shell("am force-stop " + pkg);
                    }
                    // Same route as a normal camera launch (launcher
                    // component unlocked, secure intent locked)
                    launchCamera();
                }
            } catch (RemoteException ignored) {}
        }).start();
    }

    private static String parseForegroundPackage(String out) {
        if (out == null) return "";
        int start = out.indexOf('{');
        int slash = out.indexOf('/', start + 1);
        if (start >= 0 && slash > start) {
            String inner = out.substring(start + 1, slash).trim();
            int sp = inner.lastIndexOf(' ');
            return sp >= 0 ? inner.substring(sp + 1) : inner;
        }
        return "";
    }

    private void cycleSoundMode() {
        AudioManager am = getSystemService(AudioManager.class);
        if (am == null) return;
        int cur = am.getRingerMode();
        int next;
        String label;
        String shellMode;
        if (cur == AudioManager.RINGER_MODE_NORMAL) {
            next = AudioManager.RINGER_MODE_VIBRATE;
            label = I18n.t("バイブモード");
            shellMode = "VIBRATE";
        } else if (cur == AudioManager.RINGER_MODE_VIBRATE) {
            next = AudioManager.RINGER_MODE_SILENT;
            label = I18n.t("サイレントモード");
            shellMode = "SILENT";
        } else {
            next = AudioManager.RINGER_MODE_NORMAL;
            label = I18n.t("通常モード（着信音ON）");
            shellMode = "NORMAL";
        }
        try {
            am.setRingerMode(next);
            if (am.getRingerMode() == next) {
                toggleFeedback(label,
                        next == AudioManager.RINGER_MODE_NORMAL);
                return;
            }
            throw new SecurityException("ringer mode unchanged");
        } catch (SecurityException se) {
            if (shell("cmd audio set-ringer-mode " + shellMode)) {
                toggleFeedback(label,
                        next == AudioManager.RINGER_MODE_NORMAL);
            } else {
                Toast.makeText(this, I18n.t("Shizukuに接続していない"), Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void toggleDnd() {
        int zen = Settings.Global.getInt(getContentResolver(), "zen_mode", 0);
        boolean enable = (zen == 0);
        if (shell("cmd notification set_dnd " + (enable ? "on" : "off"))) {
            toggleFeedback(enable ? I18n.t("おやすみモード ON")
                    : I18n.t("おやすみモード OFF"), enable);
        } else {
            Toast.makeText(this, I18n.t("Shizukuに接続していない"), Toast.LENGTH_SHORT).show();
        }
    }

    private void showVolumePanel() {
        AudioManager am = getSystemService(AudioManager.class);
        if (am == null) return;
        try {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI);
        } catch (Exception ignored) {}
    }

    private void toggleAutoRotate() {
        int cur = Settings.System.getInt(getContentResolver(),
                Settings.System.ACCELEROMETER_ROTATION, 1);
        int next = (cur == 0) ? 1 : 0;
        if (shell("settings put system accelerometer_rotation " + next)) {
            toggleFeedback(next == 1 ? I18n.t("画面の自動回転 ON")
                    : I18n.t("画面回転ロック ON"), next == 1);
        } else {
            Toast.makeText(this, I18n.t("Shizukuに接続していない"), Toast.LENGTH_SHORT).show();
        }
    }

    private void switchToLastApp() {
        IKeyService s = service;
        if (s == null) {
            Toast.makeText(this, I18n.t("Shizukuに接続していない"), Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            try {
                s.shell("input keyevent 187");
                Thread.sleep(160);
                s.shell("input keyevent 187");
            } catch (Exception ignored) {}
        }).start();
    }

    private boolean shell(String cmd) {
        IKeyService s = service;
        if (s == null) return false;
        binderRun(() -> {
            try { s.shell(cmd); } catch (RemoteException ignored) {}
        });
        return true;
    }

    private void mediaKey(int keyCode) {
        String target = Config.prefs(this).getString("mediaTargetPkg", "");
        IKeyService s = service;
        if (target != null && !target.isEmpty() && s != null
                && target.matches("[A-Za-z0-9._]+")) {
            // Targeted delivery happens shell-side (KeyService.mediaKey):
            // `cmd media_session dispatch` takes only a key name and
            // cannot address a package, so the shell service talks to
            // IMediaSessionManager / the session binder directly.
            new Thread(() -> {
                String result;
                try {
                    result = s.mediaKey(target, keyCode);
                } catch (RemoteException e) {
                    result = "error: " + e;
                }
                boolean ok = result != null && result.startsWith("ok:");
                diagLog("media key " + keyCode + " target=" + target
                        + " result=" + result
                        + (ok ? "" : " fallback dispatchMediaKeyEvent"));
                if (!ok) handler.post(() -> dispatchMediaKey(keyCode));
            }).start();
            return;
        }
        dispatchMediaKey(keyCode);
    }

    private void dispatchMediaKey(int keyCode) {
        AudioManager am = getSystemService(AudioManager.class);
        if (am == null) return;
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
    }

    private void toggleTorch() {
        CameraManager cm = getSystemService(CameraManager.class);
        if (cm == null) return;
        try {
            String fallbackId = null;
            for (String id : cm.getCameraIdList()) {
                CameraCharacteristics cc = cm.getCameraCharacteristics(id);
                Boolean flash = cc.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (Boolean.TRUE.equals(flash)) {
                    Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                    if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                        boolean on = Boolean.TRUE.equals(torchState.get(id));
                        cm.setTorchMode(id, !on);
                        torchState.put(id, !on);
                        toggleFeedback(I18n.t(!on ? "ライト ON" : "ライト OFF"), !on);
                        return;
                    }
                    if (fallbackId == null) fallbackId = id;
                }
            }
            if (fallbackId != null) {
                boolean on = Boolean.TRUE.equals(torchState.get(fallbackId));
                cm.setTorchMode(fallbackId, !on);
                torchState.put(fallbackId, !on);
                toggleFeedback(I18n.t(!on ? "ライト ON" : "ライト OFF"), !on);
            }
        } catch (CameraAccessException | RuntimeException e) {
            Toast.makeText(this, I18n.t("ライトを切り替えられない（カメラ使用中など）"),
                    Toast.LENGTH_SHORT).show();
        }
    }
}
