package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Pure-Java Android TV Remote Protocol v2 client connecting to the STB's own
 * com.google.android.tv.remote.service on 127.0.0.1:6467 (PIN pairing) and
 * 127.0.0.1:6466 (full hardware-equivalent key & IME injection across ALL apps).
 *
 * Uses zero external libraries: hand-coded minimal protobuf wire framing and a
 * self-signed X.509 v3 RSA-2048 client certificate stored in private filesDir.
 */
final class AtvRemoteV2 {
    private static final String TAG = "AtvRemoteV2";
    private static final String HOST = "127.0.0.1";
    private static final int PAIRING_PORT = 6467;
    private static final int REMOTE_PORT = 6466;
    private static final String PREFS = "atv_remote_v2";
    private static final String KEY_PAIRED = "paired";
    private static final String KEY_SERVER_NAME = "server_name";
    private static final String CERT_FILE = "atv_v2_cert.der";
    private static final String PRIV_FILE = "atv_v2_key.pk8";

    // Feature flags from androidtvremote2: PING|KEY|IME|UNKNOWN_1|POWER|VOLUME|APP_LINK
    private static final int DESIRED_FEATURES = 1 | 2 | 4 | 16 | 32 | 64 | 512;

    private static Context appCtx;
    private static SSLContext sslCtx;
    private static X509Certificate clientCert;
    private static volatile boolean paired;
    private static volatile boolean connected;
    private static volatile boolean pairing;
    private static volatile String lastError = "";
    private static volatile String serverName = "";

    // Pairing session state (port 6467)
    private static SSLSocket pairSock;
    private static X509Certificate pairServerCert;
    private static final Object PAIR_LOCK = new Object();

    // Remote control session state (port 6466)
    private static SSLSocket remoteSock;
    private static OutputStream remoteOut;
    private static volatile int activeFeatures = DESIRED_FEATURES;
    private static volatile int imeCounter;
    private static volatile int imeFieldCounter;
    private static volatile boolean hasImeCounter;
    private static volatile boolean hasImeFieldCounter;
    private static volatile boolean shuttingDown;
    private static Thread remoteLoopThread;
    private static final Object WRITE_LOCK = new Object();
    private static final ExecutorService PAIR_EXEC = Executors.newSingleThreadExecutor();
    private static final ExecutorService SEND_EXEC = Executors.newSingleThreadExecutor();

    private AtvRemoteV2() {}

    static synchronized void init(Context ctx) {
        if (appCtx != null) return;
        appCtx = ctx.getApplicationContext();
        SharedPreferences sp = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        paired = sp.getBoolean(KEY_PAIRED, false);
        serverName = sp.getString(KEY_SERVER_NAME, "");
        if (paired) {
            ensureIdentityAndConnectAsync();
        }
    }

    static boolean isPaired() {
        return paired;
    }

    static boolean isConnected() {
        return connected && remoteOut != null;
    }

    static boolean isPairing() {
        return pairing;
    }

    static JSONObject statusJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("paired", paired);
            o.put("connected", isConnected());
            o.put("pairing", pairing);
            o.put("serverName", serverName == null ? "" : serverName);
            o.put("error", lastError == null ? "" : lastError);
        } catch (Throwable ignored) {}
        return o;
    }

    private static synchronized void ensureIdentity() throws Exception {
        if (sslCtx != null && clientCert != null) return;
        File dir = appCtx.getFilesDir();
        File certF = new File(dir, CERT_FILE);
        File keyF = new File(dir, PRIV_FILE);
        PrivateKey priv;
        X509Certificate cert;
        if (certF.exists() && keyF.exists()) {
            try {
                byte[] cBytes = readAll(certF);
                byte[] kBytes = readAll(keyF);
                CertificateFactory cf = CertificateFactory.getInstance("X.509");
                cert = (X509Certificate) cf.generateCertificate(new java.io.ByteArrayInputStream(cBytes));
                priv = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(kBytes));
            } catch (Throwable t) {
                Log.w(TAG, "Regenerating client cert: " + t.getMessage());
                cert = null;
                priv = null;
            }
        } else {
            cert = null;
            priv = null;
        }
        if (cert == null || priv == null) {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
            kpg.initialize(2048, new SecureRandom());
            KeyPair kp = kpg.generateKeyPair();
            byte[] derCert = buildSelfSignedX509Der(kp, "CleanYourTV Web Remote");
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            cert = (X509Certificate) cf.generateCertificate(new java.io.ByteArrayInputStream(derCert));
            priv = kp.getPrivate();
            writeAll(certF, derCert);
            writeAll(keyF, priv.getEncoded());
        }
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        ks.setKeyEntry("atv", priv, new char[0], new Certificate[]{cert});
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, new char[0]);
        TrustManager[] tm = new TrustManager[]{new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }};
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), tm, new SecureRandom());
        clientCert = cert;
        sslCtx = ctx;
    }

    private static void ensureIdentityAndConnectAsync() {
        new Thread(() -> {
            try {
                ensureIdentity();
                startRemoteLoop();
            } catch (Throwable t) {
                lastError = "Cert error: " + t.getMessage();
                Log.w(TAG, "init failed: " + t);
            }
        }, "atv-v2-init").start();
    }

    /** Starts pairing on 127.0.0.1:6467 so the TV shows the official 6-character hex PIN. */
    static JSONObject startPairing() {
        final JSONObject[] res = {new JSONObject()};
        try {
            PAIR_EXEC.submit(() -> {
                try {
                    if (appCtx == null) throw new IllegalStateException("Service belum siap");
                    closePairSock();
                    ensureIdentity();
                    lastError = "";
                    pairing = false;

                    SSLSocket s = (SSLSocket) sslCtx.getSocketFactory().createSocket();
                    s.setSoTimeout(10_000);
                    s.connect(new InetSocketAddress(HOST, PAIRING_PORT), 4000);
                    s.startHandshake();
                    Certificate[] peerCerts = s.getSession().getPeerCertificates();
                    if (peerCerts.length == 0 || !(peerCerts[0] instanceof X509Certificate)) {
                        throw new IOException("Sertifikat TV tidak ditemukan");
                    }
                    synchronized (PAIR_LOCK) {
                        pairSock = s;
                        pairServerCert = (X509Certificate) peerCerts[0];
                    }

                    OutputStream out = s.getOutputStream();
                    InputStream in = s.getInputStream();

                    // 1. PairingRequest
                    Proto req = new Proto().varint(1, 2).varint(2, 200)
                            .msg(10, new Proto().str(1, "atvremote").str(2, "CleanYourTV Web Remote"));
                    writeFrame(out, req.toByteArray());

                    // 2. Expect PairingRequestAck (field 11)
                    byte[] f1 = readFrame(in);
                    int st1 = readStatus(f1);
                    if (st1 != 200) throw new IOException("PairingRequest ditolak (" + st1 + ")");
                    String srvName = readNestedString(f1, 11, 1);
                    if (srvName != null && !srvName.isEmpty()) serverName = srvName;

                    // 3. Options (input HEX len 6, preferred role INPUT=1)
                    Proto opts = new Proto().varint(1, 2).varint(2, 200)
                            .msg(20, new Proto()
                                    .msg(1, new Proto().varint(1, 3).varint(2, 6))
                                    .varint(3, 1));
                    writeFrame(out, opts.toByteArray());

                    // 4. Expect Options (field 20)
                    byte[] f2 = readFrame(in);
                    int st2 = readStatus(f2);
                    if (st2 != 200) throw new IOException("Options ditolak (" + st2 + ")");

                    // 5. Configuration (HEX len 6, client_role INPUT=1)
                    Proto cfg = new Proto().varint(1, 2).varint(2, 200)
                            .msg(30, new Proto()
                                    .msg(1, new Proto().varint(1, 3).varint(2, 6))
                                    .varint(2, 1));
                    writeFrame(out, cfg.toByteArray());

                    // 6. Expect ConfigurationAck (field 31) -> TV displays 6-char hex PIN!
                    byte[] f3 = readFrame(in);
                    int st3 = readStatus(f3);
                    if (st3 != 200) throw new IOException("Configuration ditolak (" + st3 + ")");

                    s.setSoTimeout(90_000);
                    pairing = true;
                    res[0].put("ok", true).put("pairing", true)
                            .put("msg", "Lihat kode 6 karakter di layar TV, lalu masukkan di sini.");
                } catch (Throwable t) {
                    closePairSock();
                    pairing = false;
                    lastError = t.getMessage() == null ? "Gagal memulai pairing" : t.getMessage();
                    Log.w(TAG, "startPairing err: " + t);
                    try {
                        res[0].put("ok", false).put("pairing", false)
                                .put("msg", "Gagal memulai pairing PIN: " + lastError);
                    } catch (Throwable ignored) {}
                }
            }).get();
        } catch (Throwable t) {
            try { res[0].put("ok", false).put("msg", "Gagal memulai pairing"); } catch (Throwable ignored) {}
        }
        return res[0];
    }

    /** Completes pairing using the 6-character hex PIN shown on the TV screen. */
    static JSONObject finishPairing(String rawPin) {
        final JSONObject[] res = {new JSONObject()};
        final String pin = rawPin == null ? "" : rawPin.trim().replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if (!pin.matches("[0-9A-F]{6}")) {
            try {
                return res[0].put("ok", false).put("msg", "PIN harus tepat 6 karakter heksadesimal (0-9, A-F).");
            } catch (Throwable ignored) { return res[0]; }
        }
        try {
            PAIR_EXEC.submit(() -> {
                try {
                    SSLSocket s;
                    X509Certificate srvCert;
                    synchronized (PAIR_LOCK) {
                        s = pairSock;
                        srvCert = pairServerCert;
                    }
                    if (s == null || srvCert == null || s.isClosed()) {
                        throw new IOException("Sesi pairing belum aktif atau kedaluwarsa. Tekan Mulai Pairing lagi.");
                    }

                    RSAPublicKey cliPub = (RSAPublicKey) clientCert.getPublicKey();
                    RSAPublicKey srvPub = (RSAPublicKey) srvCert.getPublicKey();
                    byte[] pinTail = hexToBytes(pin.substring(2));
                    int expectedFirst = Integer.parseInt(pin.substring(0, 2), 16);

                    MessageDigest md = MessageDigest.getInstance("SHA-256");
                    md.update(toUnsignedBE(cliPub.getModulus()));
                    md.update(toUnsignedBE(cliPub.getPublicExponent()));
                    md.update(toUnsignedBE(srvPub.getModulus()));
                    md.update(toUnsignedBE(srvPub.getPublicExponent()));
                    md.update(pinTail);
                    byte[] hash = md.digest();

                    if ((hash[0] & 0xFF) != expectedFirst) {
                        throw new IOException("PIN tidak cocok. Periksa kembali 6 karakter di layar TV.");
                    }

                    Proto secret = new Proto().varint(1, 2).varint(2, 200)
                            .msg(40, new Proto().bytes(1, hash));
                    writeFrame(s.getOutputStream(), secret.toByteArray());

                    byte[] ack = readFrame(s.getInputStream());
                    int st = readStatus(ack);
                    if (st != 200) {
                        throw new IOException("PIN ditolak TV (" + st + "). Ulangi pairing.");
                    }

                    closePairSock();
                    pairing = false;
                    paired = true;
                    lastError = "";
                    appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                            .putBoolean(KEY_PAIRED, true)
                            .putString(KEY_SERVER_NAME, serverName == null ? "" : serverName)
                            .apply();
                    startRemoteLoop();
                    res[0].put("ok", true).put("paired", true)
                            .put("msg", "Pairing berhasil! Remote penuh kini aktif di semua aplikasi.");
                } catch (Throwable t) {
                    lastError = t.getMessage() == null ? "PIN salah" : t.getMessage();
                    Log.w(TAG, "finishPairing err: " + t);
                    try {
                        res[0].put("ok", false).put("msg", lastError);
                    } catch (Throwable ignored) {}
                }
            }).get();
        } catch (Throwable t) {
            try { res[0].put("ok", false).put("msg", "Gagal mengirim PIN"); } catch (Throwable ignored) {}
        }
        return res[0];
    }

    static synchronized void unpair() {
        paired = false;
        pairing = false;
        connected = false;
        lastError = "";
        closePairSock();
        closeRemoteSock();
        if (appCtx != null) {
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_PAIRED, false)
                    .apply();
        }
    }

    static boolean sendKey(int keyCode) {
        if (!paired || !connected || remoteOut == null) return false;
        try {
            byte[] payload = new Proto()
                    .msg(10, new Proto().varint(1, keyCode).varint(2, 3)) // direction = SHORT(3)
                    .toByteArray();
            SEND_EXEC.execute(() -> {
                try {
                    synchronized (WRITE_LOCK) {
                        if (remoteOut != null) writeFrame(remoteOut, payload);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "sendKey failed: " + t.getMessage());
                    closeRemoteSock();
                }
            });
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean sendText(String text) {
        if (!paired || !connected || remoteOut == null || text == null || text.isEmpty()) return false;
        try {
            Proto editObj = new Proto()
                    .varint(1, 0) // start
                    .varint(2, 0) // end
                    .str(3, text);
            Proto editInfo = new Proto()
                    .varint(1, 1) // insert
                    .msg(2, editObj);
            Proto batch = new Proto()
                    .varint(1, hasImeCounter ? imeCounter : 1)
                    .varint(2, hasImeFieldCounter ? imeFieldCounter : 1)
                    .msg(3, editInfo);
            byte[] payload = new Proto().msg(21, batch).toByteArray();
            SEND_EXEC.execute(() -> {
                try {
                    synchronized (WRITE_LOCK) {
                        if (remoteOut != null) writeFrame(remoteOut, payload);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "sendText failed: " + t.getMessage());
                    closeRemoteSock();
                }
            });
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static synchronized void startRemoteLoop() {
        if (remoteLoopThread != null && remoteLoopThread.isAlive()) return;
        shuttingDown = false;
        remoteLoopThread = new Thread(() -> {
            long backoffMs = 800L;
            while (paired && !shuttingDown) {
                try {
                    ensureIdentity();
                    SSLSocket s = (SSLSocket) sslCtx.getSocketFactory().createSocket();
                    s.setTcpNoDelay(true);
                    s.setSoTimeout(30_000);
                    s.connect(new InetSocketAddress(HOST, REMOTE_PORT), 4000);
                    s.startHandshake();
                    synchronized (WRITE_LOCK) {
                        remoteSock = s;
                        remoteOut = s.getOutputStream();
                    }
                    InputStream in = s.getInputStream();
                    Log.i(TAG, "Connected to Android TV Remote v2 port " + REMOTE_PORT);
                    backoffMs = 1000L;

                    while (paired && !shuttingDown && !s.isClosed()) {
                        byte[] frame = readFrame(in);
                        handleRemoteMessage(frame);
                    }
                } catch (Throwable t) {
                    String m = t.getMessage();
                    if (paired) {
                        lastError = m == null ? "Terputus" : m;
                        Log.w(TAG, "Remote v2 loop disconnected: " + lastError);
                    }
                } finally {
                    closeRemoteSock();
                }
                if (!paired || shuttingDown) break;
                try { Thread.sleep(backoffMs); } catch (InterruptedException ignored) { break; }
                backoffMs = Math.min(8000L, backoffMs * 2L);
            }
        }, "atv-v2-remote");
        remoteLoopThread.setDaemon(true);
        remoteLoopThread.start();
    }

    private static void handleRemoteMessage(byte[] frame) throws IOException {
        int[] p = {0};
        while (p[0] < frame.length) {
            long tag = readVarintLong(frame, p);
            int field = (int) (tag >>> 3);
            int wt = (int) (tag & 7);
            if (wt == 2) {
                int len = readVarint(frame, p);
                if (p[0] + len > frame.length) break;
                byte[] sub = Arrays.copyOfRange(frame, p[0], p[0] + len);
                p[0] += len;
                if (field == 1) { // remote_configure
                    int sup = (int) readNestedVarint(sub, 1, DESIRED_FEATURES);
                    activeFeatures = (sup & DESIRED_FEATURES);
                    if (activeFeatures == 0) activeFeatures = DESIRED_FEATURES;
                    Proto reply = new Proto().msg(1, new Proto()
                            .varint(1, activeFeatures)
                            .msg(2, new Proto()
                                    .varint(3, 1)
                                    .str(4, "1")
                                    .str(5, "atvremote")
                                    .str(6, "1.0.0")));
                    sendRaw(reply.toByteArray());
                } else if (field == 2) { // remote_set_active
                    Proto reply = new Proto().msg(2, new Proto().varint(1, activeFeatures));
                    sendRaw(reply.toByteArray());
                    connected = true;
                    lastError = "";
                    Log.i(TAG, "Remote v2 ACTIVE features=" + activeFeatures);
                } else if (field == 8) { // remote_ping_request
                    int val1 = (int) readNestedVarint(sub, 1, 0);
                    Proto reply = new Proto().msg(9, new Proto().varint(1, val1));
                    sendRaw(reply.toByteArray());
                } else if (field == 20) { // remote_ime_key_inject
                    byte[] appInfo = readNestedBytes(sub, 1);
                    if (appInfo != null) {
                        imeCounter = (int) readNestedVarint(appInfo, 1, 0);
                        hasImeCounter = imeCounter > 0;
                    }
                    byte[] tfs = readNestedBytes(sub, 2);
                    if (tfs != null) {
                        imeFieldCounter = (int) readNestedVarint(tfs, 1, 0);
                        hasImeFieldCounter = imeFieldCounter > 0;
                    }
                } else if (field == 22) { // remote_ime_show_request
                    byte[] tfs = readNestedBytes(sub, 2);
                    if (tfs != null) {
                        imeFieldCounter = (int) readNestedVarint(tfs, 1, 0);
                        hasImeFieldCounter = imeFieldCounter > 0;
                    }
                } else if (field == 40) { // remote_start
                    connected = true;
                    lastError = "";
                } else if (field == 3) { // remote_error
                    Log.w(TAG, "Received remote_error from TV");
                }
            } else if (wt == 0) {
                readVarintLong(frame, p);
            } else if (wt == 5) {
                p[0] += 4;
            } else if (wt == 1) {
                p[0] += 8;
            } else {
                break;
            }
        }
    }

    private static void sendRaw(byte[] data) throws IOException {
        synchronized (WRITE_LOCK) {
            if (remoteOut != null) writeFrame(remoteOut, data);
        }
    }

    private static void closePairSock() {
        synchronized (PAIR_LOCK) {
            if (pairSock != null) {
                try { pairSock.close(); } catch (Throwable ignored) {}
                pairSock = null;
            }
            pairServerCert = null;
        }
    }

    private static void closeRemoteSock() {
        connected = false;
        synchronized (WRITE_LOCK) {
            remoteOut = null;
            if (remoteSock != null) {
                try { remoteSock.close(); } catch (Throwable ignored) {}
                remoteSock = null;
            }
        }
    }

    // ---- Varint-prefixed protobuf framing ----
    private static void writeFrame(OutputStream out, byte[] payload) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(payload.length + 5);
        writeVarint(bos, payload.length);
        bos.write(payload);
        out.write(bos.toByteArray());
        out.flush();
    }

    private static byte[] readFrame(InputStream in) throws IOException {
        int len = 0;
        int shift = 0;
        while (true) {
            int b = in.read();
            if (b < 0) throw new EOFException("EOF reading frame length");
            len |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
            if (shift > 35) throw new IOException("Varint too large");
        }
        if (len < 0 || len > 256 * 1024) throw new IOException("Invalid frame length: " + len);
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) throw new EOFException("EOF reading frame payload");
            off += n;
        }
        return buf;
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7FL) != 0) {
            out.write((int) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        out.write((int) v);
    }

    private static int readVarint(byte[] b, int[] posRef) {
        long res = 0;
        int shift = 0;
        int pos = posRef[0];
        while (pos < b.length) {
            int v = b[pos++] & 0xFF;
            res |= (long) (v & 0x7F) << shift;
            if ((v & 0x80) == 0) break;
            shift += 7;
        }
        posRef[0] = pos;
        return (int) res;
    }

    private static long readVarintLong(byte[] b, int[] posRef) {
        long res = 0;
        int shift = 0;
        int pos = posRef[0];
        while (pos < b.length) {
            int v = b[pos++] & 0xFF;
            res |= (long) (v & 0x7F) << shift;
            if ((v & 0x80) == 0) break;
            shift += 7;
        }
        posRef[0] = pos;
        return res;
    }

    private static int readStatus(byte[] frame) {
        return (int) readNestedVarint(frame, 2, -1);
    }

    private static long readNestedVarint(byte[] b, int wantField, long def) {
        int[] p = {0};
        while (p[0] < b.length) {
            long tag = readVarintLong(b, p);
            int f = (int) (tag >>> 3), wt = (int) (tag & 7);
            if (wt == 0) {
                long v = readVarintLong(b, p);
                if (f == wantField) return v;
            } else if (wt == 2) {
                int len = readVarint(b, p); p[0] += len;
            } else if (wt == 5) p[0] += 4;
            else if (wt == 1) p[0] += 8;
            else break;
        }
        return def;
    }

    private static byte[] readNestedBytes(byte[] b, int wantField) {
        int[] p = {0};
        while (p[0] < b.length) {
            long tag = readVarintLong(b, p);
            int f = (int) (tag >>> 3), wt = (int) (tag & 7);
            if (wt == 2) {
                int len = readVarint(b, p);
                if (p[0] + len > b.length) break;
                if (f == wantField) return Arrays.copyOfRange(b, p[0], p[0] + len);
                p[0] += len;
            } else if (wt == 0) {
                readVarintLong(b, p);
            } else if (wt == 5) p[0] += 4;
            else if (wt == 1) p[0] += 8;
            else break;
        }
        return null;
    }

    private static String readNestedString(byte[] b, int outerField, int innerField) {
        byte[] inner = readNestedBytes(b, outerField);
        if (inner == null) return null;
        byte[] s = readNestedBytes(inner, innerField);
        return s == null ? null : new String(s, StandardCharsets.UTF_8);
    }

    private static final class Proto {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        Proto varint(int field, long val) {
            writeVarint(out, ((long) field << 3));
            writeVarint(out, val);
            return this;
        }
        Proto bytes(int field, byte[] data) {
            writeVarint(out, ((long) field << 3) | 2);
            writeVarint(out, data.length);
            out.write(data, 0, data.length);
            return this;
        }
        Proto str(int field, String s) {
            return bytes(field, s.getBytes(StandardCharsets.UTF_8));
        }
        Proto msg(int field, Proto child) {
            return bytes(field, child.toByteArray());
        }
        byte[] toByteArray() { return out.toByteArray(); }
    }

    // ---- Pure-Java ASN.1 DER self-signed X.509 v3 certificate generator ----
    private static byte[] buildSelfSignedX509Der(KeyPair kp, String cn) throws Exception {
        byte[] sigAlg = derSeq(derOid(1, 2, 840, 113549, 1, 1, 11), derNull()); // sha256WithRSAEncryption
        byte[] name = derSeq(derSet(derSeq(derOid(2, 5, 4, 3), derUtf8(cn))));
        SimpleDateFormat sdf = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        long now = System.currentTimeMillis();
        byte[] validity = derSeq(
                derUtcTime(sdf.format(new Date(now - 86_400_000L))),
                derUtcTime(sdf.format(new Date(now + 10L * 365L * 86_400_000L)))
        );
        byte[] spki = kp.getPublic().getEncoded(); // already valid SubjectPublicKeyInfo DER
        byte[] serial = derInt(new BigInteger(63, new SecureRandom()).add(BigInteger.ONE));
        byte[] version = derCtx(0, derInt(BigInteger.valueOf(2))); // v3

        byte[] tbs = derSeq(version, serial, sigAlg, name, validity, name, spki);
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(kp.getPrivate());
        sig.update(tbs);
        byte[] sigBytes = sig.sign();
        return derSeq(tbs, sigAlg, derBitStr(sigBytes));
    }

    private static byte[] derTlv(int tag, byte[]... parts) {
        int len = 0;
        for (byte[] p : parts) len += p.length;
        ByteArrayOutputStream o = new ByteArrayOutputStream(len + 6);
        o.write(tag);
        if (len < 128) {
            o.write(len);
        } else if (len < 256) {
            o.write(0x81); o.write(len);
        } else if (len < 65536) {
            o.write(0x82); o.write((len >> 8) & 0xFF); o.write(len & 0xFF);
        } else {
            o.write(0x83); o.write((len >> 16) & 0xFF); o.write((len >> 8) & 0xFF); o.write(len & 0xFF);
        }
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }
    private static byte[] derSeq(byte[]... p) { return derTlv(0x30, p); }
    private static byte[] derSet(byte[]... p) { return derTlv(0x31, p); }
    private static byte[] derCtx(int n, byte[] inner) { return derTlv(0xA0 | n, inner); }
    private static byte[] derInt(BigInteger v) { return derTlv(0x02, v.toByteArray()); }
    private static byte[] derNull() { return new byte[]{0x05, 0x00}; }
    private static byte[] derUtf8(String s) { return derTlv(0x0C, s.getBytes(StandardCharsets.UTF_8)); }
    private static byte[] derUtcTime(String s) { return derTlv(0x17, s.getBytes(StandardCharsets.US_ASCII)); }
    private static byte[] derBitStr(byte[] bits) {
        byte[] b = new byte[bits.length + 1];
        System.arraycopy(bits, 0, b, 1, bits.length);
        return derTlv(0x03, b);
    }
    private static byte[] derOid(int... arcs) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(arcs[0] * 40 + arcs[1]);
        for (int i = 2; i < arcs.length; i++) {
            int v = arcs[i];
            if (v < 128) {
                o.write(v);
            } else {
                byte[] tmp = new byte[5];
                int k = 0;
                tmp[k++] = (byte) (v & 0x7F);
                v >>>= 7;
                while (v > 0) { tmp[k++] = (byte) ((v & 0x7F) | 0x80); v >>>= 7; }
                for (int j = k - 1; j >= 0; j--) o.write(tmp[j]);
            }
        }
        return derTlv(0x06, o.toByteArray());
    }

    private static byte[] toUnsignedBE(BigInteger v) {
        byte[] b = v.toByteArray();
        return (b.length > 1 && b[0] == 0) ? Arrays.copyOfRange(b, 1, b.length) : b;
    }

    private static byte[] hexToBytes(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static byte[] readAll(File f) throws IOException {
        try (FileInputStream fis = new FileInputStream(f); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096]; int n;
            while ((n = fis.read(buf)) >= 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    private static void writeAll(File f, byte[] data) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(data);
        }
    }
}
