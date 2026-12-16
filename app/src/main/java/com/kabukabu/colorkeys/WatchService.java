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
    private boolean torchOn = false;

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
            send(c, ACTION_PUSH);
        }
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
            service = IKeyService.Stub.asInterface(binder);
            message = "稼働中";
            new Thread(() -> {
                try {
                    service.setCallback(callback);
                    service.configure(Config.toJson(WatchService.this));
                } catch (RemoteException ignored) {}
            }).start();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            service = null;
            if (running) message = "切断された（Shizuku確認）";
        }
    };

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
            return START_STICKY;
        }
        if (ACTION_LEARN.equals(action)) {
            IKeyService s = service;
            String target = intent.getStringExtra(EXTRA_TARGET);
            if (s != null && target != null) new Thread(() -> {
                try { s.learn(target); } catch (RemoteException ignored) {}
            }).start();
            return START_STICKY;
        }
        if (ACTION_TEST_TRIGGER.equals(action)) {
            String trigger = intent.getStringExtra(EXTRA_TRIGGER);
            if (trigger != null) {
                lastTrigger = trigger + "（テスト）";
                execute(trigger);
            }
            return START_STICKY;
        }
        if (ACTION_PUSH.equals(action)) {
            push(this);
            return START_STICKY;
        }
        start();
        return START_STICKY;
    }

    private void start() {
        if (running && service != null) { push(this); return; }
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
            message = "Shizukuが起動していない";
            running = false;
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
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
            Shizuku.bindUserService(args(getPackageName()), conn);
        } catch (Throwable t) {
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
                Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { startActivity(i); } catch (Exception e) { shell("input keyevent 27"); }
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
            case "lock": shell("input keyevent 26"); break;
            case "app": {
                String pkg = Config.appPkg(this, triggerId);
                Intent i = pkg.isEmpty() ? null
                        : getPackageManager().getLaunchIntentForPackage(pkg);
                if (i != null) {
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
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
                    torchOn = !torchOn;
                    cm.setTorchMode(id, torchOn);
                    return;
                }
            }
        } catch (CameraAccessException ignored) {}
    }
}
