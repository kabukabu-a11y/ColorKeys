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
 *
 * Security (TM-001): the abstract socket name is fixed and guessable,
 * and the "shell" method runs arbitrary commands as shell uid, so
 * every accepted connection is authenticated by peer credentials:
 * only the ColorKeys app uid (passed as argv[0] by the app when it
 * launches this daemon over adb) may connect. Without a valid uid
 * argument the daemon refuses to start (fail closed). The socket
 * name was bumped to v2 so a pre-fix daemon left running on the old
 * unauthenticated v1 socket is never reused; the app best-effort
 * sends it "destroy" on connect (see WirelessAdb).
 */
public final class ShellMain {
    static final String SOCKET_NAME = "colorkeys_shell_v2";
    static final String LEGACY_SOCKET_NAME = "colorkeys_shell_v1";

    private ShellMain() {}

    public static void main(String[] args) {
        int appUid = -1;
        try {
            if (args.length > 0) appUid = Integer.parseInt(args[0]);
        } catch (Throwable ignored) {}
        if (appUid <= 0) {
            System.err.println("ShellMain: app uid argument required");
            return;
        }
        try {
            KeyService service = new KeyService();
            LocalServerSocket server = new LocalServerSocket(SOCKET_NAME);
            // One app connection at a time; accept loop so the app can
            // reconnect after a restart without relaunching the daemon.
            boolean destroyed = false;
            try {
                while (!destroyed) {
                    LocalSocket socket = server.accept();
                    try {
                        int peerUid = socket.getPeerCredentials().getUid();
                        if (peerUid != appUid) {
                            System.err.println("ShellMain: rejected peer uid "
                                    + peerUid);
                            continue;
                        }
                        destroyed = serve(service, socket);
                    } catch (Throwable ignored) {
                    } finally {
                        try { socket.close(); } catch (Throwable ignored) {}
                    }
                }
            } finally {
                try { server.close(); } catch (Throwable ignored) {}
            }
            if (destroyed) System.exit(0);
        } catch (Throwable t) {
            System.err.println("ShellMain failed: " + t);
        }
    }

    /** Returns true if the client requested "destroy" (daemon should exit). */
    private static boolean serve(KeyService service, LocalSocket socket)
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
        try {
            while ((line = in.readLine()) != null) {
                JSONObject req;
                try {
                    req = new JSONObject(line);
                } catch (Throwable ignored) {
                    continue;
                }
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
                        return true;
                    default:
                        break;
                }
                if (id >= 0) {
                    JSONObject reply = new JSONObject().put("id", id);
                    if (hasResult) reply.put("result", result);
                    send.accept(reply);
                }
            }
        } finally {
            service.setCallback(null);
        }
        return false;
    }
}
