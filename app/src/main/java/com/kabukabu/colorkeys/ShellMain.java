package com.kabukabu.colorkeys;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import org.json.JSONObject;

/**
 * Wireless-debugging mode daemon (v0.6.0). Launched as shell (uid
 * 2000) via adb: CLASSPATH=<apk> app_process /system/bin
 * com.kabukabu.colorkeys.ShellMain. Hosts the same KeyService as the
 * Shizuku/root modes and bridges it to the app over an abstract
 * local socket with JSON lines (binder cannot cross this path).
 *
 * Protocol: app -> daemon {"m":"configure","json":...} etc.;
 * daemon -> app {"cb":"onTrigger",...} callbacks and
 * {"id":n,"result":...} replies for value-returning calls.
 */
public final class ShellMain {
    static final String SOCKET_NAME = "colorkeys_shell_v1";

    private ShellMain() {}

    public static void main(String[] args) {
        try {
            KeyService service = new KeyService();
            LocalServerSocket server = new LocalServerSocket(SOCKET_NAME);
            // One app connection at a time; accept loop so the app can
            // reconnect after a restart without relaunching the daemon.
            while (true) {
                LocalSocket socket = server.accept();
                try {
                    serve(service, socket);
                } catch (Throwable ignored) {
                } finally {
                    try { socket.close(); } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable t) {
            System.err.println("ShellMain failed: " + t);
        }
    }

    private static void serve(KeyService service, LocalSocket socket)
            throws Exception {
        BufferedReader in = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), "UTF-8"));
        Writer out = new OutputStreamWriter(socket.getOutputStream(), "UTF-8");
        Object writeLock = new Object();
        java.util.function.Consumer<JSONObject> send = o -> {
            synchronized (writeLock) {
                try {
                    out.write(o.toString());
                    out.write('\n');
                    out.flush();
                } catch (Throwable ignored) {}
            }
        };
        service.setCallback(new IActionCallback.Stub() {
            @Override public void onTrigger(String triggerId, String actionId,
                                            boolean handledInShell) {
                try {
                    send.accept(new JSONObject().put("cb", "onTrigger")
                            .put("triggerId", triggerId)
                            .put("actionId", actionId)
                            .put("handledInShell", handledInShell));
                } catch (Throwable ignored) {}
            }
            @Override public void onLearned(String target, int code) {
                try {
                    send.accept(new JSONObject().put("cb", "onLearned")
                            .put("target", target).put("code", code));
                } catch (Throwable ignored) {}
            }
            @Override public void onKeyEvent(String line) {
                try {
                    send.accept(new JSONObject().put("cb", "onKeyEvent")
                            .put("line", line));
                } catch (Throwable ignored) {}
            }
            @Override public void onHoldRamp(String triggerId, boolean start,
                                             int durationMs) {
                try {
                    send.accept(new JSONObject().put("cb", "onHoldRamp")
                            .put("triggerId", triggerId).put("start", start)
                            .put("durationMs", durationMs));
                } catch (Throwable ignored) {}
            }
        });
        String line;
        while ((line = in.readLine()) != null) {
            JSONObject req = new JSONObject(line);
            String m = req.optString("m", "");
            long id = req.optLong("id", -1);
            Object result = null;
            boolean hasResult = false;
            switch (m) {
                case "configure":
                    service.configure(req.optString("json", "{}"));
                    break;
                case "status":
                    result = service.status(); hasResult = true;
                    break;
                case "learn":
                    service.learn(req.optString("target", ""));
                    break;
                case "triggerCts":
                    result = service.triggerCts(); hasResult = true;
                    break;
                case "triggerGemini":
                    result = service.triggerGemini(); hasResult = true;
                    break;
                case "shell":
                    result = service.shell(req.optString("cmd", ""));
                    hasResult = true;
                    break;
                case "setDisplayState":
                    service.setDisplayState(req.optInt("rotation", 0),
                            req.optBoolean("screenOn", true),
                            req.optBoolean("pocketNear", false),
                            req.optBoolean("charging", false),
                            req.optBoolean("keyguardLocked", false),
                            req.optBoolean("bluetoothConnected", false),
                            req.optBoolean("wifiConnected", false));
                    break;
                case "log":
                    service.log(req.optString("msg", ""));
                    break;
                case "mediaKey":
                    result = service.mediaKey(req.optString("pkg", ""),
                            req.optInt("keyCode", 0));
                    hasResult = true;
                    break;
                case "destroy":
                    service.destroy();
                    return;
                default:
                    break;
            }
            if (id >= 0) {
                JSONObject reply = new JSONObject().put("id", id);
                if (hasResult) reply.put("result", result);
                send.accept(reply);
            }
        }
    }
}
