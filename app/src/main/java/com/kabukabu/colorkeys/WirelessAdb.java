package com.kabukabu.colorkeys;

import android.content.Context;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.RemoteException;
import android.util.Base64;
import io.github.muntashirakon.adb.AbsAdbConnectionManager;
import io.github.muntashirakon.adb.AdbStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Date;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.json.JSONObject;

/**
 * Wireless-debugging self-connection (v0.6.0): pair with this
 * device's own adbd (6-digit code, SPAKE2 via libadb-android,
 * Apache-2.0 grant of the dual licence), connect over TLS, launch
 * ShellMain as shell, then talk to it over an abstract socket.
 * No Shizuku and no PC needed after pairing; the pairing key is
 * kept in app-private prefs.
 */
final class WirelessAdb {
    private WirelessAdb() {}

    private static Manager manager;

    private static final class Manager extends AbsAdbConnectionManager {
        private final PrivateKey privateKey;
        private final Certificate certificate;

        Manager(PrivateKey k, Certificate c) {
            privateKey = k;
            certificate = c;
            setApi(android.os.Build.VERSION.SDK_INT);
        }

        @Override protected PrivateKey getPrivateKey() { return privateKey; }
        @Override protected Certificate getCertificate() { return certificate; }
        @Override protected String getDeviceName() { return "ColorKeys"; }
    }

    private static synchronized Manager manager(Context c) throws Exception {
        if (manager != null) return manager;
        android.content.SharedPreferences p = Config.prefs(c);
        String keyB64 = p.getString("adbPrivateKey", "");
        String certB64 = p.getString("adbCertificate", "");
        PrivateKey key;
        Certificate cert;
        if (keyB64 == null || keyB64.isEmpty()
                || certB64 == null || certB64.isEmpty()) {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            KeyPair pair = gen.generateKeyPair();
            key = pair.getPrivate();
            Date from = new Date(System.currentTimeMillis() - 86400000L);
            Date to = new Date(System.currentTimeMillis()
                    + 10L * 365 * 86400000L);
            X509v3CertificateBuilder builder = new X509v3CertificateBuilder(
                    new X500Name("CN=ColorKeys"),
                    BigInteger.valueOf(System.currentTimeMillis()),
                    from, to, new X500Name("CN=ColorKeys"),
                    SubjectPublicKeyInfo.getInstance(pair.getPublic().getEncoded()));
            ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA")
                    .build(key);
            X509CertificateHolder holder = builder.build(signer);
            cert = CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(holder.getEncoded()));
            p.edit()
                    .putString("adbPrivateKey", Base64.encodeToString(
                            key.getEncoded(), Base64.NO_WRAP))
                    .putString("adbCertificate", Base64.encodeToString(
                            cert.getEncoded(), Base64.NO_WRAP))
                    .apply();
        } else {
            key = KeyFactory.getInstance("RSA").generatePrivate(
                    new PKCS8EncodedKeySpec(Base64.decode(keyB64, Base64.NO_WRAP)));
            cert = CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(
                            Base64.decode(certB64, Base64.NO_WRAP)));
        }
        manager = new Manager(key, cert);
        return manager;
    }

    /** Pairing with the 6-digit code shown in wireless debugging. */
    static boolean pair(Context c, int port, String code) throws Exception {
        return manager(c).pair(port, code);
    }

    static boolean isPaired(Context c) {
        return Config.prefs(c).getBoolean("adbPaired", false);
    }

    static void markPaired(Context c) {
        Config.prefs(c).edit().putBoolean("adbPaired", true).apply();
    }

    /**
     * Connects to adbd (mDNS auto-discovery), launches ShellMain if
     * its socket is not answering, and returns a proxy IKeyService.
     * Blocking; call off the main thread.
     */
    static IKeyService connectAndLaunch(Context c) throws Exception {
        return connectAndLaunch(c, null);
    }

    static IKeyService connectAndLaunch(Context c, Runnable onClose) throws Exception {
        Manager m = manager(c);
        if (!m.isConnected()) {
            boolean ok = m.autoConnect(c, 15000);
            if (!ok) throw new IllegalStateException("adb autoConnect failed");
        }
        // Kill a pre-fix daemon still listening on the legacy
        // unauthenticated socket, if any (TM-001). Best effort: if
        // something else squats that name, "destroy" is harmless.
        killLegacyDaemon();
        // Launch the daemon unless it is already up.
        try {
            return new Proxy(c, onClose);
        } catch (Throwable notUp) {
            String apk = c.getApplicationInfo().sourceDir;
            // argv[0] = our uid; the daemon only accepts peer
            // connections from this uid (TM-001).
            String cmd = "CLASSPATH=" + apk
                    + " nohup app_process /system/bin "
                    + "com.kabukabu.colorkeys.ShellMain "
                    + android.os.Process.myUid()
                    + " </dev/null >/dev/null 2>&1 &";
            AdbStream stream = m.openStream("shell:" + cmd);
            try { stream.close(); } catch (Throwable ignored) {}
            long deadline = System.currentTimeMillis() + 10000;
            Throwable last = notUp;
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(400);
                try {
                    return new Proxy(c, onClose);
                } catch (Throwable t) {
                    last = t;
                }
            }
            throw new IllegalStateException("ShellMain did not start: " + last);
        }
    }

    private static void killLegacyDaemon() {
        LocalSocket s = null;
        try {
            s = new LocalSocket();
            s.connect(new LocalSocketAddress(ShellMain.LEGACY_SOCKET_NAME,
                    LocalSocketAddress.Namespace.ABSTRACT));
            // Only the real legacy daemon runs as shell uid; do not
            // talk to a squatter.
            if (s.getPeerCredentials().getUid() == 2000) {
                Writer w = new OutputStreamWriter(s.getOutputStream(),
                        StandardCharsets.UTF_8);
                w.write("{\"m\":\"destroy\"}\n");
                w.flush();
            }
        } catch (Throwable ignored) {
        } finally {
            if (s != null) try { s.close(); } catch (Throwable ignored) {}
        }
    }

    /** IKeyService over the abstract socket to ShellMain. */
    static final class Proxy extends IKeyService.Stub {
        private final LocalSocket socket;
        private final Writer out;
        private final Object writeLock = new Object();
        private final AtomicLong nextId = new AtomicLong(1);
        private final ConcurrentHashMap<Long, CompletableFuture<JSONObject>> replies =
                new ConcurrentHashMap<>();
        private final Runnable onClose;
        private volatile IActionCallback callback;
        private volatile boolean closed = false;

        Proxy(Context c, Runnable onClose) throws Exception {
            this.onClose = onClose;
            socket = new LocalSocket();
            socket.connect(new LocalSocketAddress(ShellMain.SOCKET_NAME,
                    LocalSocketAddress.Namespace.ABSTRACT));
            // The daemon runs as shell uid via adb. If the peer is
            // anything else, another app is squatting the socket
            // name: refuse to send it our config (TM-001).
            int peerUid = socket.getPeerCredentials().getUid();
            if (peerUid != 2000) {
                try { socket.close(); } catch (Throwable ignored) {}
                throw new IllegalStateException(
                        "wireless daemon peer uid " + peerUid + " != shell");
            }
            out = new OutputStreamWriter(socket.getOutputStream(),
                    StandardCharsets.UTF_8);
            BufferedReader in = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.UTF_8));
            Thread reader = new Thread(() -> {
                try {
                    String line;
                    while ((line = in.readLine()) != null) {
                        JSONObject o;
                        try {
                            o = new JSONObject(line);
                        } catch (Throwable ignored) {
                            continue;
                        }
                        if (o.has("cb")) {
                            dispatch(o);
                        } else if (o.has("id")) {
                            CompletableFuture<JSONObject> f =
                                    replies.remove(o.optLong("id"));
                            if (f != null) f.complete(o);
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    markClosed();
                }
            }, "ck-wireless-reader");
            reader.setDaemon(true);
            reader.start();
        }

        private void markClosed() {
            if (closed) return;
            closed = true;
            RemoteException closedEx = new RemoteException("wireless daemon closed");
            for (Long key : replies.keySet()) {
                CompletableFuture<JSONObject> f = replies.remove(key);
                if (f != null) f.completeExceptionally(closedEx);
            }
            if (onClose != null) {
                try { onClose.run(); } catch (Throwable ignored) {}
            }
        }

        private void dispatch(JSONObject o) {
            IActionCallback cb = callback;
            if (cb == null) return;
            try {
                switch (o.optString("cb", "")) {
                    case "onTrigger":
                        cb.onTrigger(o.optString("triggerId", ""),
                                o.optString("actionId", ""),
                                o.optBoolean("handledInShell", false));
                        break;
                    case "onLearned":
                        cb.onLearned(o.optString("target", ""),
                                o.optInt("code", 0));
                        break;
                    case "onKeyEvent":
                        cb.onKeyEvent(o.optString("line", ""));
                        break;
                    case "onHoldRamp":
                        cb.onHoldRamp(o.optString("triggerId", ""),
                                o.optBoolean("start", false),
                                o.optInt("durationMs", 0));
                        break;
                    default:
                        break;
                }
            } catch (RemoteException ignored) {}
        }

        private JSONObject call(JSONObject req, boolean waitReply)
                throws RemoteException {
            if (closed) throw new RemoteException("wireless daemon closed");
            long id = -1;
            CompletableFuture<JSONObject> future = null;
            try {
                if (waitReply) {
                    id = nextId.getAndIncrement();
                    req.put("id", id);
                    future = new CompletableFuture<>();
                    replies.put(id, future);
                    if (closed) {
                        replies.remove(id);
                        throw new RemoteException("wireless daemon closed");
                    }
                }
                synchronized (writeLock) {
                    out.write(req.toString());
                    out.write('\n');
                    out.flush();
                }
            } catch (RemoteException e) {
                if (waitReply) replies.remove(id);
                throw e;
            } catch (Exception e) {
                if (waitReply) replies.remove(id);
                throw new RemoteException(String.valueOf(e));
            }
            if (!waitReply) return null;
            try {
                return future.get(15, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                throw new RemoteException("wireless daemon timeout");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RemoteException("interrupted");
            } catch (Exception e) {
                Throwable cause = e.getCause();
                if (cause instanceof RemoteException) throw (RemoteException) cause;
                throw new RemoteException(String.valueOf(cause != null ? cause : e));
            } finally {
                replies.remove(id);
            }
        }

        private JSONObject req(String m) {
            try { return new JSONObject().put("m", m); }
            catch (Exception e) { return new JSONObject(); }
        }

        @Override public void configure(String json) throws RemoteException {
            try { call(req("configure").put("json", json), false); }
            catch (Exception e) { throw new RemoteException(String.valueOf(e)); }
        }

        @Override public String status() throws RemoteException {
            return call(req("status"), true).optString("result", "");
        }

        @Override public void setCallback(IActionCallback cb) {
            callback = cb;
        }

        @Override public void learn(String target) throws RemoteException {
            try { call(req("learn").put("target", target), false); }
            catch (Exception e) { throw new RemoteException(String.valueOf(e)); }
        }

        @Override public boolean triggerCts() throws RemoteException {
            return call(req("triggerCts"), true).optBoolean("result", false);
        }

        @Override public boolean triggerGemini() throws RemoteException {
            return call(req("triggerGemini"), true).optBoolean("result", false);
        }

        @Override public String shell(String cmd) throws RemoteException {
            try {
                return call(req("shell").put("cmd", cmd), true)
                        .optString("result", "");
            } catch (Exception e) {
                throw new RemoteException(String.valueOf(e));
            }
        }

        @Override public void setDisplayState(int rotation, boolean screenOn,
                boolean pocketNear, boolean charging, boolean keyguardLocked,
                boolean bluetoothConnected, boolean wifiConnected)
                throws RemoteException {
            try {
                call(req("setDisplayState")
                        .put("rotation", rotation)
                        .put("screenOn", screenOn)
                        .put("pocketNear", pocketNear)
                        .put("charging", charging)
                        .put("keyguardLocked", keyguardLocked)
                        .put("bluetoothConnected", bluetoothConnected)
                        .put("wifiConnected", wifiConnected), false);
            } catch (Exception e) {
                throw new RemoteException(String.valueOf(e));
            }
        }

        @Override public void log(String msg) throws RemoteException {
            try { call(req("log").put("msg", msg), false); }
            catch (Exception e) { throw new RemoteException(String.valueOf(e)); }
        }

        @Override public String mediaKey(String pkg, int keyCode)
                throws RemoteException {
            try {
                return call(req("mediaKey").put("pkg", pkg)
                        .put("keyCode", keyCode), true).optString("result", "");
            } catch (Exception e) {
                throw new RemoteException(String.valueOf(e));
            }
        }

        @Override public void destroy() {
            try { call(req("destroy"), false); } catch (Throwable ignored) {}
            markClosed();
            try { socket.close(); } catch (Throwable ignored) {}
        }
    }
}
