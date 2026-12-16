package com.kabukabu.colorkeys;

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
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.Display;
import android.view.KeyEvent;
import android.view.Surface;
import android.widget.Toast;
import rikka.shizuku.Shizuku;

/** Foreground service: binds the Shizuku shell service and runs actions. */
public class WatchService extends Service {
    static final String ACTION_START = "start";
    static final String ACTION_STOP = "stop";
    static final String ACTION_PUSH = "push";
    static final String ACTION_TEST_CTS = "test_cts";
    static final String ACTION_LEARN = "learn";
    static final String ACTION_TEST_TRIGGER = "test_trigger";
    static final String EXTRA_TARGET = "target";
    static final String EXTRA_TRIGGER = "trigger";

    static volatile IKeyService service;
    static volatile boolean running = false;
    static volatile boolean waiting = false;
    static volatile String message = "停止中";
    static volatile String lastTrigger = "";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final java.util.Map<String, Boolean> torchState = new java.util.HashMap<>();
    private CameraManager.TorchCallback torchCallback;
    private boolean bindPending = false;
    private boolean waitingForShizuku = false;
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
            message = "Shizukuが起動していない";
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
        message = "接続がタイムアウトした（再接続中）";
        unbindConn();
        if (running) scheduleRebind();
    };

    private final Shizuku.OnBinderReceivedListener binderReceived = () -> {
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
        service = null;
        bindPending = false;
        handler.removeCallbacks(rebind);
        handler.removeCallbacks(bindTimeout);
        if (running) {
            message = "Shizukuが停止した（再起動を待っている）";
            notifyTile();
        }
    };

    static Shizuku.UserServiceArgs args(String pkg) {
        return new Shizuku.UserServiceArgs(
                new ComponentName(pkg, KeyService.class.getName()))
                .daemon(false).processNameSuffix("keys").debuggable(false).version(3);
    }

    static boolean shizukuReady() {
        try {
            return Shizuku.pingBinder()
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    static void send(Context c, String action) {
        Intent i = new Intent(c, WatchService.class).setAction(action);
        try {
            if (running) c.startService(i);
            else c.startForegroundService(i);
        } catch (Throwable t) {
            try { c.startService(i); } catch (Throwable ignored) {}
        }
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

    private void configureDirect() {
        IKeyService s = service;
        if (s == null) return;
        binderExec.execute(() -> {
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

    private final IActionCallback callback = new IActionCallback.Stub() {
        @Override public void onTrigger(String triggerId, boolean handledInShell) {
            handler.post(() -> {
                if (!Config.enabled(WatchService.this, triggerId)) return;
                // Pocket mistouch prevention for hardware keys
                if (!triggerId.startsWith("nav_")
                        && Config.prefs(WatchService.this).getBoolean("pocketGuard", true)
                        && proximityNear) {
                    return;
                }
                lastTrigger = triggerId;
                if (Config.prefs(WatchService.this).getBoolean("vibrate", true)) vibrate();
                if (!handledInShell) execute(triggerId);
            });
        }

        @Override public void onLearned(String target, int code) {
            handler.post(() -> {
                int other = "snap".equals(target)
                        ? Config.codeCamera(WatchService.this)
                        : Config.prefs(WatchService.this).getInt("codeSnap", 735);
                if (code == 114 || code == 115 || code == 116 || code == other) {
                    Toast.makeText(WatchService.this,
                            "そのコードは使えない（電源/音量/重複）: " + code,
                            Toast.LENGTH_LONG).show();
                    return;
                }
                if ("snap".equals(target)) {
                    Config.prefs(WatchService.this).edit().putInt("codeSnap", code).apply();
                } else if ("camera".equals(target)) {
                    Config.prefs(WatchService.this).edit().putInt("codeCamera", code).apply();
                }
                Toast.makeText(WatchService.this,
                        "記録した: " + target + " code=" + code, Toast.LENGTH_LONG).show();
                push(WatchService.this);
            });
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            bindPending = false;
            handler.removeCallbacks(bindTimeout);
            if (!running) {
                try { Shizuku.unbindUserService(args(getPackageName()), conn, true); }
                catch (Throwable ignored) {}
                return;
            }
            if (binder == null || !binder.pingBinder()) {
                message = "接続に失敗（サービスが応答しない）";
                try { Shizuku.unbindUserService(args(getPackageName()), conn, true); }
                catch (Throwable ignored) {}
                if (running) scheduleRebind();
                return;
            }
            IKeyService s = IKeyService.Stub.asInterface(binder);
            service = s;
            rebindAttempts = 0;
            message = "稼働中";
            notifyTile();
            binderExec.execute(() -> {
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
                message = "切断された（再接続中）";
                notifyTile();
                scheduleRebind();
            }
        }
    };

    private void unbindConn() {
        try { Shizuku.unbindUserService(args(getPackageName()), conn, true); }
        catch (Throwable ignored) {}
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
        binderExec.execute(() -> {
            try { s.setDisplayState(fRot, fOn, near); } catch (RemoteException ignored) {}
        });
    }

    @Override public void onCreate() {
        super.onCreate();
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
                pushDisplayState();
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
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
                }
                @Override public void onTorchModeUnavailable(String cameraId) {
                    torchState.put(cameraId, false);
                }
            };
            try { cm.registerTorchCallback(torchCallback, handler); } catch (Throwable ignored) {}
        }
    }

    @Override public void onDestroy() {
        handler.removeCallbacks(giveUpWaiting);
        handler.removeCallbacks(rebind);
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
        try {
            Shizuku.removeBinderReceivedListener(binderReceived);
            Shizuku.removeBinderDeadListener(binderDead);
        } catch (Throwable ignored) {}
        CameraManager cm = getSystemService(CameraManager.class);
        if (cm != null && torchCallback != null) {
            try { cm.unregisterTorchCallback(torchCallback); } catch (Throwable ignored) {}
        }
        if (running) {
            try { Shizuku.unbindUserService(args(getPackageName()), conn, false); }
            catch (Throwable ignored) {}
            running = false;
            service = null;
            message = "停止中";
        }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        startForeground(1, notification());
        if (ACTION_STOP.equals(action)) {
            stopAll();
            return START_NOT_STICKY;
        }
        if (ACTION_TEST_CTS.equals(action)) {
            IKeyService s = service;
            if (s == null) {
                Toast.makeText(this, "Shizukuに接続していない", Toast.LENGTH_SHORT).show();
            } else new Thread(() -> {
                try {
                    boolean ok = s.triggerCts();
                    handler.post(() -> Toast.makeText(this,
                            ok ? "かこって検索を呼んだ" : "かこって検索が開かなかった（診断タブ確認）",
                            Toast.LENGTH_LONG).show());
                } catch (RemoteException ignored) {}
            }).start();
            return stopIfIdle(startId);
        }
        if (ACTION_LEARN.equals(action)) {
            IKeyService s = service;
            String target = intent.getStringExtra(EXTRA_TARGET);
            if (s == null) {
                Toast.makeText(this, "Shizukuに接続していない", Toast.LENGTH_SHORT).show();
            } else if (target != null) new Thread(() -> {
                try { s.learn(target); } catch (RemoteException ignored) {}
            }).start();
            return stopIfIdle(startId);
        }
        if (ACTION_TEST_TRIGGER.equals(action)) {
            String trigger = intent.getStringExtra(EXTRA_TRIGGER);
            if (trigger != null) {
                lastTrigger = trigger + "（テスト）";
                execute(trigger);
            }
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
                message = "Shizukuが停止した（再起動を待っている）";
                return;
            }
            if (!waitingForShizuku) {
                waitingForShizuku = true;
                waiting = true;
                message = "Shizukuの起動を待っている…";
                notifyTile();
                handler.postDelayed(giveUpWaiting, SHIZUKU_WAIT_MS);
            }
            return;
        }
        if (!granted) {
            message = "Shizukuの許可が必要";
            running = false;
            waiting = false;
            Config.prefs(this).edit().putBoolean("desiredRunning", false).apply();
            notifyTile();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        try {
            bindPending = true;
            Shizuku.bindUserService(args(getPackageName()), conn);
            handler.removeCallbacks(bindTimeout);
            handler.postDelayed(bindTimeout, 10000);
        } catch (Throwable t) {
            bindPending = false;
            message = "接続に失敗: " + t.getMessage();
            running = false;
            waiting = false;
            Config.prefs(this).edit().putBoolean("desiredRunning", false).apply();
            notifyTile();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        running = true;
        generation++;
        notifyTile();
        syncProximitySensor();
        Config.prefs(this).edit()
                .putBoolean("desiredRunning", true).putBoolean("manualStop", false).apply();
        message = "接続中…";
    }

    private void stopAll() {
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
                .putBoolean("desiredRunning", false).putBoolean("manualStop", true).apply();
        message = "停止中";
        new Thread(() -> {
            try { if (s != null) s.destroy(); } catch (Exception ignored) {}
            handler.post(() -> {
                if (gen != generation || running) return;
                try { Shizuku.unbindUserService(args(getPackageName()), conn, true); }
                catch (Throwable ignored) {}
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
                .setContentTitle("ColorKeys 稼働中")
                .setContentText("ボタンとナビバーを見張っている")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "停止", stop).build())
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

    // ---------- actions (app side) ----------

    private void execute(String triggerId) {
        String action = Config.action(this, triggerId);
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
            case "lock": shell("input keyevent 223"); break;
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
                        Toast.makeText(this, "指定アプリが開けない", Toast.LENGTH_LONG).show();
                    }
                } else {
                    Toast.makeText(this, "指定アプリが開けない（未選択か削除済み）",
                            Toast.LENGTH_LONG).show();
                }
                break;
            }
            case "url": {
                String url = Config.triggerUrl(this, triggerId).trim();
                if (url.isEmpty()) {
                    Toast.makeText(this, "URLが未設定だよ", Toast.LENGTH_SHORT).show();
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
                        Toast.makeText(this, "URLを開けなかった", Toast.LENGTH_SHORT).show();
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

    private void launchCamera() {
        if (service != null) {
            shell("am start -a " + MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
                    + " || input keyevent 27");
        } else {
            Intent i = new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { startActivity(i); } catch (Exception e) {
                Toast.makeText(this, "カメラを開けなかった", Toast.LENGTH_LONG).show();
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
                    s.shell("am start -a "
                            + MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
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
            label = "バイブモード";
            shellMode = "VIBRATE";
        } else if (cur == AudioManager.RINGER_MODE_VIBRATE) {
            next = AudioManager.RINGER_MODE_SILENT;
            label = "サイレントモード";
            shellMode = "SILENT";
        } else {
            next = AudioManager.RINGER_MODE_NORMAL;
            label = "通常モード（着信音ON）";
            shellMode = "NORMAL";
        }
        try {
            am.setRingerMode(next);
            if (am.getRingerMode() == next) {
                Toast.makeText(this, label, Toast.LENGTH_SHORT).show();
                return;
            }
            throw new SecurityException("ringer mode unchanged");
        } catch (SecurityException se) {
            if (shell("cmd audio set-ringer-mode " + shellMode)) {
                Toast.makeText(this, label, Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "Shizukuに接続していない", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void toggleDnd() {
        int zen = Settings.Global.getInt(getContentResolver(), "zen_mode", 0);
        boolean enable = (zen == 0);
        if (shell("cmd notification set_dnd " + (enable ? "on" : "off"))) {
            Toast.makeText(this, enable ? "おやすみモード ON" : "おやすみモード OFF",
                    Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, "Shizukuに接続していない", Toast.LENGTH_SHORT).show();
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
            Toast.makeText(this, next == 1 ? "画面の自動回転 ON" : "画面回転ロック ON",
                    Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, "Shizukuに接続していない", Toast.LENGTH_SHORT).show();
        }
    }

    private void switchToLastApp() {
        IKeyService s = service;
        if (s == null) {
            Toast.makeText(this, "Shizukuに接続していない", Toast.LENGTH_SHORT).show();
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
        binderExec.execute(() -> {
            try { s.shell(cmd); } catch (RemoteException ignored) {}
        });
        return true;
    }

    private void mediaKey(int keyCode) {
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
                        return;
                    }
                    if (fallbackId == null) fallbackId = id;
                }
            }
            if (fallbackId != null) {
                boolean on = Boolean.TRUE.equals(torchState.get(fallbackId));
                cm.setTorchMode(fallbackId, !on);
                torchState.put(fallbackId, !on);
            }
        } catch (CameraAccessException | RuntimeException e) {
            Toast.makeText(this, "ライトを切り替えられない（カメラ使用中など）",
                    Toast.LENGTH_SHORT).show();
        }
    }
}
