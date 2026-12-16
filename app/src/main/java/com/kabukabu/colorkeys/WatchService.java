package com.kabukabu.colorkeys;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.view.KeyEvent;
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
    static volatile String message = "停止中";
    static volatile String lastTrigger = "";

    private final Handler handler = new Handler(Looper.getMainLooper());
    // Real torch state per camera id, kept in sync by the system callback
    // (the QS tile or another app may change it behind our back).
    private final java.util.Map<String, Boolean> torchState = new java.util.HashMap<>();
    private CameraManager.TorchCallback torchCallback;
    private boolean bindPending = false;
    private boolean waitingForShizuku = false;

    private static final long SHIZUKU_WAIT_MS = 60000;
    private static final long REBIND_DELAY_MS = 2000;

    private final Runnable giveUpWaiting = () -> {
        if (!waitingForShizuku) return;
        waitingForShizuku = false;
        if (!shizukuUpQuiet()) {
            message = "Shizukuが起動していない";
            running = false;
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    };

    private final Runnable rebind = () -> {
        if (running && service == null && !bindPending) start();
    };

    // Shizuku came (back) up: finish a start that was waiting for it, or
    // reconnect a session that was running when Shizuku died.
    private final Shizuku.OnBinderReceivedListener binderReceived = () -> {
        if (waitingForShizuku) {
            waitingForShizuku = false;
            handler.removeCallbacks(giveUpWaiting);
            start();
        } else if (running && service == null) {
            handler.removeCallbacks(rebind);
            handler.postDelayed(rebind, REBIND_DELAY_MS);
        }
    };

    private final Shizuku.OnBinderDeadListener binderDead = () -> {
        service = null;
        bindPending = false;
        handler.removeCallbacks(rebind);
        if (running) message = "Shizukuが停止した（再起動を待っている）";
    };

    static Shizuku.UserServiceArgs args(String pkg) {
        return new Shizuku.UserServiceArgs(
                new ComponentName(pkg, KeyService.class.getName()))
                .daemon(false).processNameSuffix("keys").debuggable(false).version(1);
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
        IKeyService s = service;
        if (s != null) {
            new Thread(() -> {
                try { s.configure(Config.toJson(c)); } catch (RemoteException ignored) {}
            }).start();
        } else if (running) {
            // Not connected: ask the service to reconnect (the new session
            // gets the config in onServiceConnected).
            send(c, ACTION_PUSH);
        }
    }

    private static boolean shizukuUpQuiet() {
        try { return Shizuku.pingBinder(); } catch (Throwable t) { return false; }
    }

    private final IActionCallback callback = new IActionCallback.Stub() {
        @Override public void onTrigger(String triggerId, boolean handledInShell) {
            handler.post(() -> {
                if (!Config.enabled(WatchService.this, triggerId)) return;
                lastTrigger = triggerId;
                if (Config.prefs(WatchService.this).getBoolean("vibrate", true)) vibrate();
                if (!handledInShell) execute(triggerId);
            });
        }

        @Override public void onLearned(String target, int code) {
            handler.post(() -> {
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
            if (binder == null || !binder.pingBinder()) {
                message = "接続に失敗（サービスが応答しない）";
                if (running) handler.postDelayed(rebind, REBIND_DELAY_MS);
                return;
            }
            IKeyService s = IKeyService.Stub.asInterface(binder);
            service = s;
            message = "稼働中";
            new Thread(() -> {
                try {
                    s.setCallback(callback);
                    s.configure(Config.toJson(WatchService.this));
                } catch (RemoteException ignored) {}
            }).start();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            service = null;
            bindPending = false;
            if (running) {
                message = "切断された（再接続中）";
                // The shell process died but Shizuku may still be up:
                // reconnect instead of staying "running" with no service.
                handler.removeCallbacks(rebind);
                handler.postDelayed(rebind, REBIND_DELAY_MS);
            }
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceived);
            Shizuku.addBinderDeadListener(binderDead);
        } catch (Throwable ignored) {}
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
        try {
            Shizuku.removeBinderReceivedListener(binderReceived);
            Shizuku.removeBinderDeadListener(binderDead);
        } catch (Throwable ignored) {}
        CameraManager cm = getSystemService(CameraManager.class);
        if (cm != null && torchCallback != null) {
            try { cm.unregisterTorchCallback(torchCallback); } catch (Throwable ignored) {}
        }
        if (running) {
            // Destroyed without our stop path: drop the connection so the
            // static state does not claim a live session.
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
            if (s != null) new Thread(() -> {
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
            if (s != null && target != null) new Thread(() -> {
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
            // push() re-sends ACTION_PUSH while disconnected, so this must
            // not call push() again (that looped forever); reconnect instead.
            if (service != null) push(this);
            else if (running && !bindPending) start();
            return stopIfIdle(startId);
        }
        start();
        return START_STICKY;
    }

    /** A test/learn/push intent may have started the service just for that
     *  one job (startForegroundService); do not leave it in the foreground
     *  with a "running" notification while nothing is running. */
    private int stopIfIdle(int startId) {
        if (!running && !waitingForShizuku) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    private void start() {
        if (running && service != null) { push(this); return; }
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
                // Shizuku died while we were running: keep the session and
                // reconnect when its binder comes back (binderReceived).
                message = "Shizukuが停止した（再起動を待っている）";
                return;
            }
            // Right after boot / process start the Shizuku binder arrives
            // asynchronously; wait for it instead of giving up at once.
            if (!waitingForShizuku) {
                waitingForShizuku = true;
                message = "Shizukuの起動を待っている…";
                handler.postDelayed(giveUpWaiting, SHIZUKU_WAIT_MS);
            }
            return;
        }
        if (!granted) {
            message = "Shizukuの許可が必要";
            running = false;
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        try {
            bindPending = true;
            Shizuku.bindUserService(args(getPackageName()), conn);
        } catch (Throwable t) {
            bindPending = false;
            message = "接続に失敗: " + t.getMessage();
            running = false;
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        running = true;
        Config.prefs(this).edit()
                .putBoolean("desiredRunning", true).putBoolean("manualStop", false).apply();
        message = "接続中…";
    }

    private void stopAll() {
        IKeyService s = service;
        service = null;
        running = false;
        bindPending = false;
        waitingForShizuku = false;
        handler.removeCallbacks(giveUpWaiting);
        handler.removeCallbacks(rebind);
        Config.prefs(this).edit()
                .putBoolean("desiredRunning", false).putBoolean("manualStop", true).apply();
        message = "停止中";
        new Thread(() -> {
            try { if (s != null) s.destroy(); } catch (Exception ignored) {}
            handler.post(() -> {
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
        int ms = Config.prefs(this).getInt("vibrateMs", 30);
        if (ms <= 0) return;
        if (Build.VERSION.SDK_INT >= 26) {
            v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE));
        } else {
            v.vibrate(ms);
        }
    }

    // ---------- actions (app side) ----------

    private void execute(String triggerId) {
        String action = Config.action(this, triggerId);
        switch (action) {
            case "none": break;
            case "camera": {
                // STILL_IMAGE_CAMERA opens the camera app normally;
                // IMAGE_CAPTURE was a "take one photo for the caller" request
                // whose result nobody received. Launched from the shell when
                // connected, because Android blocks activity starts from a
                // background app service.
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
                break;
            }
            case "flashlight": toggleTorch(); break;
            case "screenshot": shell("input keyevent 120"); break; // KEYCODE_SYSRQ
            case "home": shell("input keyevent 3"); break;
            case "recents": shell("input keyevent 187"); break;
            case "notifications": shell("cmd statusbar expand-notifications"); break;
            case "qs": shell("cmd statusbar expand-settings"); break;
            case "media": mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); break;
            case "next": mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT); break;
            case "prev": mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS); break;
            case "media_stop": mediaKey(KeyEvent.KEYCODE_MEDIA_STOP); break;
            // KEYCODE_SLEEP only turns the screen off; POWER (26) toggled it
            // and woke the screen when fired while it was off.
            case "lock": shell("input keyevent 223"); break;
            case "app": {
                String pkg = Config.appPkg(this, triggerId);
                Intent i = pkg.isEmpty() ? null
                        : getPackageManager().getLaunchIntentForPackage(pkg);
                ComponentName cn = i != null ? i.getComponent() : null;
                if (cn != null && service != null
                        && cn.flattenToString().matches("[A-Za-z0-9._$/]+")) {
                    // Background activity starts from this service are
                    // blocked on Android 10+; the shell is allowed to.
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
            default:
                // cts / gemini are handled in the shell process; if we get
                // here they failed there, so retry once via the binder.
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

    private void shell(String cmd) {
        IKeyService s = service;
        if (s == null) return;
        new Thread(() -> {
            try { s.shell(cmd); } catch (RemoteException ignored) {}
        }).start();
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
            for (String id : cm.getCameraIdList()) {
                Boolean flash = cm.getCameraCharacteristics(id)
                        .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (Boolean.TRUE.equals(flash)) {
                    boolean on = Boolean.TRUE.equals(torchState.get(id));
                    cm.setTorchMode(id, !on);
                    torchState.put(id, !on);
                    return;
                }
            }
        } catch (CameraAccessException | RuntimeException e) {
            Toast.makeText(this, "ライトを切り替えられない（カメラ使用中など）",
                    Toast.LENGTH_SHORT).show();
        }
    }
}
