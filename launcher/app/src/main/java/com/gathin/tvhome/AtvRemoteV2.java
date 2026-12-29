package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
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
 * Pure-Java dual-protocol Android TV Remote client (v1 JSON/Binary + v2 Protobuf)
 * connecting to the STB's own com.google.android.tv.remote.service on:
 * - 127.0.0.1:6467 (PIN pairing: 4-char hex for v1 / 6-char hex for v2)
 * - 127.0.0.1:6466 (full hardware-equivalent key & IME injection across ALL apps)
 */
final class AtvRemoteV2 {
    private static final String TAG = "AtvRemoteV2";
    private static final String HOST = "127.0.0.1";
    private static final int PAIRING_PORT = 6467;
    private static final int REMOTE_PORT = 6466;
    private static final String PREFS = "atv_remote_v2";
    private static final String KEY_PAIRED = "paired";
    private static final String KEY_PROTO = "proto_ver"; // 1 or 2
    private static final String KEY_SERVER_NAME = "server_name";
    private static final String CERT_FILE = "atv_v2_cert.der";
    private static final String PRIV_FILE = "atv_v2_key.pk8";

    // v2 feature flags: PING|KEY|IME|UNKNOWN_1|POWER|VOLUME|APP_LINK
    private static final int DESIRED_FEATURES = 1 | 2 | 4 | 16 | 32 | 64 | 512;

    // v1 configuration packet (from androidtvremote v1 spec)
    private static final byte[] V1_CONFIG = {
            1, 0, 0, 21, 0, 0, 0, 1, 0, 0, 0, 1, 32, 3, 0, 0, 0, 0, 0, 0, 4, 't', 'e', 's', 't'
    };

    private static Context appCtx;
    private static SSLContext sslCtx;
    private static X509Certificate clientCert;
    private static volatile boolean paired;
    private static volatile int protoVer = 1;
    private static volatile boolean connected;
    private static volatile boolean pairing;
    private static volatile boolean selfBlocked;
    private static volatile int pairProtoVer = 1;
    private static volatile String lastError = "";
    private static volatile String serverName = "";

    // Pairing session state (port 6467)
    private static SSLSocket pairSock;
    private static X509Certificate pairServerCert;
    private static final Object PAIR_LOCK = new Object();

    // Remote control session state (port 6466)
    private static SSLSocket remoteSock;
    private static OutputStream remoteOut;
    private static volatile boolean v1Configured;
    private static int v1Counter;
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
        protoVer = sp.getInt(KEY_PROTO, 1);
        serverName = sp.getString(KEY_SERVER_NAME, "");
        if (paired) {
            ensureIdentityAndConnectAsync();
        }
    }

    static boolean isPaired() { return paired; }
    static boolean isConnected() { return connected && remoteOut != null; }
    static boolean isPairing() { return pairing; }
    static int getPinLength() { return (pairing ? pairProtoVer : protoVer) == 1 ? 4 : 6; }

    static JSONObject statusJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("paired", paired);
            o.put("connected", isConnected());
            o.put("pairing", pairing);
            o.put("selfBlocked", selfBlocked);
            o.put("proto", protoVer);
            o.put("pinLen", getPinLength());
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
        PrivateKey priv = null;
        X509Certificate cert = null;
        if (certF.exists() && keyF.exists()) {
            try {
                CertificateFactory cf = CertificateFactory.getInstance("X.509");
                cert = (X509Certificate) cf.generateCertificate(new java.io.ByteArrayInputStream(readAll(certF)));
                priv = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(readAll(keyF)));
            } catch (Throwable t) {
                Log.w(TAG, "Regenerating client cert: " + t.getMessage());
                cert = null; priv = null;
            }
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
        final javax.net.ssl.X509KeyManager baseKm = (javax.net.ssl.X509KeyManager) kmf.getKeyManagers()[0];
        javax.net.ssl.KeyManager[] kms = new javax.net.ssl.KeyManager[]{
                new javax.net.ssl.X509KeyManager() {
                    @Override public String[] getClientAliases(String keyType, java.security.Principal[] issuers) {
                        return new String[]{"atv"};
                    }
                    @Override public String chooseClientAlias(String[] keyType, java.security.Principal[] issuers, java.net.Socket socket) {
                        Log.i(TAG, "chooseClientAlias types=" + Arrays.toString(keyType) + " -> atv");
                        return "atv";
                    }
                    @Override public String[] getServerAliases(String keyType, java.security.Principal[] issuers) {
                        return baseKm.getServerAliases(keyType, issuers);
                    }
                    @Override public String chooseServerAlias(String keyType, java.security.Principal[] issuers, java.net.Socket socket) {
                        return baseKm.chooseServerAlias(keyType, issuers, socket);
                    }
                    @Override public X509Certificate[] getCertificateChain(String alias) {
                        return baseKm.getCertificateChain(alias);
                    }
                    @Override public PrivateKey getPrivateKey(String alias) {
                        return baseKm.getPrivateKey(alias);
                    }
                }
        };
        TrustManager[] tm = new TrustManager[]{new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }};
        SSLContext ctx = SSLContext.getInstance("TLSv1.3");
        ctx.init(kms, tm, new SecureRandom());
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
        }, "atv-remote-init").start();
    }

    /**
     * Starts PIN pairing on 127.0.0.1:6467.
     * Auto-detects Remote Service v1 (JSON Polo, 4-char hex PIN) vs v2 (Protobuf, 6-char hex PIN).
     */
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

                    // Try v1 JSON Polo first (Android TV Remote Service 4.x)
                    if (tryStartPairingV1()) {
                        pairProtoVer = 1;
                        pairing = true;
                        res[0].put("ok", true).put("pairing", true).put("proto", 1).put("pinLen", 4)
                                .put("msg", "Lihat kode 4 karakter di layar TV, lalu masukkan di sini.");
                        return;
                    }

                    // Fallback to v2 Protobuf (Android TV Remote Service 5.x+)
                    tryStartPairingV2();
                    pairProtoVer = 2;
                    pairing = true;
                    res[0].put("ok", true).put("pairing", true).put("proto", 2).put("pinLen", 6)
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

    private static SSLSocket openPairSocket() throws Exception {
        SSLSocket s = (SSLSocket) sslCtx.getSocketFactory().createSocket();
        s.setSoTimeout(8_000);
        s.connect(new InetSocketAddress(HOST, PAIRING_PORT), 4000);
        s.startHandshake();
        Certificate[] peerCerts = s.getSession().getPeerCertificates();
        if (peerCerts.length == 0 || !(peerCerts[0] instanceof X509Certificate)) {
            s.close();
            throw new IOException("Sertifikat TV tidak ditemukan");
        }
        synchronized (PAIR_LOCK) {
            pairSock = s;
            pairServerCert = (X509Certificate) peerCerts[0];
        }
        return s;
    }

    private static boolean tryStartPairingV1() {
        try {
            SSLSocket s = openPairSocket();
            OutputStream out = s.getOutputStream();
            InputStream in = s.getInputStream();

            JSONObject req = new JSONObject()
                    .put("protocol_version", 1)
                    .put("status", 200)
                    .put("type", 10)
                    .put("payload", new JSONObject()
                            .put("service_name", "androidtvremote")
                            .put("client_name", "CleanYourTV Remote"));
            writeV1Json(out, req);
            JSONObject r1 = readV1Json(in);
            if (r1.optInt("status", -1) != 200 || r1.optInt("type", -1) != 11) {
                closePairSock();
                return false;
            }

            JSONObject enc = new JSONObject().put("symbol_length", 4).put("type", 3);
            JSONObject opts = new JSONObject()
                    .put("protocol_version", 1)
                    .put("status", 200)
                    .put("type", 20)
                    .put("payload", new JSONObject()
                            .put("output_encodings", new JSONArray().put(enc))
                            .put("input_encodings", new JSONArray().put(enc))
                            .put("preferred_role", 1));
            writeV1Json(out, opts);
            JSONObject r2 = readV1Json(in);
            if (r2.optInt("status", -1) != 200 || r2.optInt("type", -1) != 20) {
                closePairSock();
                return false;
            }

            JSONObject cfg = new JSONObject()
                    .put("protocol_version", 1)
                    .put("status", 200)
                    .put("type", 30)
                    .put("payload", new JSONObject()
                            .put("encoding", new JSONObject().put("symbol_length", 4).put("type", 3))
                            .put("client_role", 1));
            writeV1Json(out, cfg);
            JSONObject r3 = readV1Json(in);
            if (r3.optInt("status", -1) != 200 || r3.optInt("type", -1) != 31) {
                closePairSock();
                return false;
            }

            s.setSoTimeout(90_000);
            Log.i(TAG, "Pairing v1 ready — 4-char hex PIN shown on TV");
            return true;
        } catch (Throwable t) {
            Log.i(TAG, "v1 pairing probe skipped: " + t.getMessage());
            closePairSock();
            return false;
        }
    }

    private static void tryStartPairingV2() throws Exception {
        SSLSocket s = openPairSocket();
        OutputStream out = s.getOutputStream();
        InputStream in = s.getInputStream();

        Proto req = new Proto().varint(1, 2).varint(2, 200)
                .msg(10, new Proto().str(1, "atvremote").str(2, "CleanYourTV Remote"));
        writeVarintFrame(out, req.toByteArray());
        byte[] f1 = readVarintFrame(in);
        if (readStatus(f1) != 200) throw new IOException("PairingRequest v2 ditolak (" + readStatus(f1) + ")");
        String srv = readNestedString(f1, 11, 1);
        if (srv != null && !srv.isEmpty()) serverName = srv;

        Proto opts = new Proto().varint(1, 2).varint(2, 200)
                .msg(20, new Proto().msg(1, new Proto().varint(1, 3).varint(2, 6)).varint(3, 1));
        writeVarintFrame(out, opts.toByteArray());
        byte[] f2 = readVarintFrame(in);
        if (readStatus(f2) != 200) throw new IOException("Options v2 ditolak (" + readStatus(f2) + ")");

        Proto cfg = new Proto().varint(1, 2).varint(2, 200)
                .msg(30, new Proto().msg(1, new Proto().varint(1, 3).varint(2, 6)).varint(2, 1));
        writeVarintFrame(out, cfg.toByteArray());
        byte[] f3 = readVarintFrame(in);
        if (readStatus(f3) != 200) throw new IOException("Configuration v2 ditolak (" + readStatus(f3) + ")");

        s.setSoTimeout(90_000);
        Log.i(TAG, "Pairing v2 ready — 6-char hex PIN shown on TV");
    }

    /** Completes pairing using the 4-char (v1) or 6-char (v2) hex PIN shown on the TV screen. */
    static JSONObject finishPairing(String rawPin) {
        final JSONObject[] res = {new JSONObject()};
        final int expectedLen = pairProtoVer == 1 ? 4 : 6;
        final String pin = rawPin == null ? "" : rawPin.trim().replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if (!pin.matches("[0-9A-F]{" + expectedLen + "}")) {
            try {
                return res[0].put("ok", false)
                        .put("msg", "PIN harus tepat " + expectedLen + " karakter heksadesimal (0-9, A-F).");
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
                        throw new IOException("Sesi pairing belum aktif atau kedaluwarsa. Tekan Tampilkan PIN lagi.");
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
                        throw new IOException("PIN tidak cocok. Periksa kembali " + expectedLen + " karakter di layar TV.");
                    }

                    if (pairProtoVer == 1) {
                        JSONObject sec = new JSONObject()
                                .put("protocol_version", 1)
                                .put("status", 200)
                                .put("type", 40)
                                .put("payload", new JSONObject()
                                        .put("secret", Base64.encodeToString(hash, Base64.NO_WRAP)));
                        writeV1Json(s.getOutputStream(), sec);
                        JSONObject ack = readV1Json(s.getInputStream());
                        if (ack.optInt("status", -1) != 200 || ack.optInt("type", -1) != 41) {
                            throw new IOException("PIN ditolak TV (status " + ack.optInt("status", -1) + ").");
                        }
                    } else {
                        Proto secret = new Proto().varint(1, 2).varint(2, 200)
                                .msg(40, new Proto().bytes(1, hash));
                        writeVarintFrame(s.getOutputStream(), secret.toByteArray());
                        byte[] ack = readVarintFrame(s.getInputStream());
                        int st = readStatus(ack);
                        if (st != 200) {
                            throw new IOException("PIN ditolak TV (" + st + ").");
                        }
                    }

                    closePairSock();
                    pairing = false;
                    paired = true;
                    protoVer = pairProtoVer;
                    lastError = "";
                    appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                            .putBoolean(KEY_PAIRED, true)
                            .putInt(KEY_PROTO, protoVer)
                            .putString(KEY_SERVER_NAME, serverName == null ? "" : serverName)
                            .apply();
                    startRemoteLoop();
                    res[0].put("ok", true).put("paired", true).put("proto", protoVer)
                            .put("msg", "Pairing berhasil (TV Remote v" + protoVer + ")! Remote penuh kini aktif di semua aplikasi.");
                } catch (Throwable t) {
                    lastError = t.getMessage() == null ? "PIN salah" : t.getMessage();
                    Log.w(TAG, "finishPairing err: " + t);
                    try { res[0].put("ok", false).put("msg", lastError); } catch (Throwable ignored) {}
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
        selfBlocked = false;
        v1Configured = false;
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
        return sendKeyAction(keyCode, 2);
    }

    /** action: 0 = DOWN (press), 1 = UP (release), 2 = TAP (short press+release). */
    static boolean sendKeyAction(int keyCode, int action) {
        if (!paired || !connected || remoteOut == null) return false;
        if (protoVer == 1) {
            if (keyCode < 0 || keyCode > 255) return false;
            final byte code = (byte) keyCode;
            SEND_EXEC.execute(() -> {
                try {
                    if (action == 0 || action == 2) {
                        synchronized (WRITE_LOCK) {
                            if (remoteOut == null) return;
                            int c = v1Counter++;
                            byte[] press = {1, 2, 0, 16, 0, 0, 0, 0,
                                    (byte) ((c >> 24) & 0xFF), (byte) ((c >> 16) & 0xFF), (byte) ((c >> 8) & 0xFF), (byte) (c & 0xFF),
                                    0, 0, 0, 0, 0, 0, 0, code};
                            remoteOut.write(press);
                            remoteOut.flush();
                        }
                    }
                    if (action == 2) Thread.sleep(45L);
                    if (action == 1 || action == 2) {
                        synchronized (WRITE_LOCK) {
                            if (remoteOut == null) return;
                            int c = v1Counter++;
                            byte[] release = {1, 2, 0, 16, 0, 0, 0, 0,
                                    (byte) ((c >> 24) & 0xFF), (byte) ((c >> 16) & 0xFF), (byte) ((c >> 8) & 0xFF), (byte) (c & 0xFF),
                                    0, 0, 0, 1, 0, 0, 0, code};
                            remoteOut.write(release);
                            remoteOut.flush();
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "v1 sendKey failed: " + t.getMessage());
                    closeRemoteSock();
                }
            });
            return true;
        }
        try {
            int dir = (action == 0) ? 1 : ((action == 1) ? 2 : 3);
            byte[] payload = new Proto()
                    .msg(10, new Proto().varint(1, keyCode).varint(2, dir))
                    .toByteArray();
            SEND_EXEC.execute(() -> {
                try {
                    synchronized (WRITE_LOCK) {
                        if (remoteOut != null) writeVarintFrame(remoteOut, payload);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "v2 sendKey failed: " + t.getMessage());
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
        if (protoVer != 2) return false; // v1 text uses Accessibility fallback
        try {
            Proto editObj = new Proto().varint(1, 0).varint(2, 0).str(3, text);
            Proto editInfo = new Proto().varint(1, 1).msg(2, editObj);
            Proto batch = new Proto()
                    .varint(1, hasImeCounter ? imeCounter : 1)
                    .varint(2, hasImeFieldCounter ? imeFieldCounter : 1)
                    .msg(3, editInfo);
            byte[] payload = new Proto().msg(21, batch).toByteArray();
            SEND_EXEC.execute(() -> {
                try {
                    synchronized (WRITE_LOCK) {
                        if (remoteOut != null) writeVarintFrame(remoteOut, payload);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "v2 sendText failed: " + t.getMessage());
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
            long backoffMs = 1000L;
            boolean useLanIp = false;
            int handshakeFails = 0;
            while (paired && !shuttingDown) {
                String stage = "connect";
                String targetHost = HOST;
                if (useLanIp) {
                    String ip = TvWebRemoteServer.detectIpPublic(appCtx);
                    if (ip != null && !ip.isEmpty()) targetHost = ip;
                }
                try {
                    ensureIdentity();
                    SSLSocket s = (SSLSocket) sslCtx.getSocketFactory().createSocket();
                    s.setTcpNoDelay(true);
                    s.setSoTimeout(protoVer == 1 ? 0 : 30_000);
                    s.connect(new InetSocketAddress(targetHost, REMOTE_PORT), 4000);
                    stage = "handshake";
                    Log.i(TAG, "Connecting " + targetHost + ":" + REMOTE_PORT + " (v" + protoVer + ")");
                    s.startHandshake();
                    handshakeFails = 0;
                    selfBlocked = false;
                    Log.i(TAG, "TLS handshake OK (" + s.getSession().getProtocol() + ", " + targetHost + ", v" + protoVer + ")");
                    synchronized (WRITE_LOCK) {
                        remoteSock = s;
                        remoteOut = s.getOutputStream();
                        v1Configured = false;
                        v1Counter = 0;
                    }
                    InputStream in = s.getInputStream();
                    backoffMs = 1000L;

                    if (protoVer == 1) {
                        stage = "v1-config";
                        synchronized (WRITE_LOCK) {
                            remoteOut.write(V1_CONFIG);
                            remoteOut.flush();
                        }
                        byte[] buf = new byte[1024];
                        while (paired && !shuttingDown && !s.isClosed()) {
                            stage = "v1-read";
                            int n = in.read(buf);
                            if (n < 0) {
                                Log.w(TAG, "v1 read EOF after cfg=" + v1Configured);
                                break;
                            }
                            if (n >= 4 && buf[0] == 1 && buf[1] == 20 && buf[2] == 0 && buf[3] == 0) {
                                synchronized (WRITE_LOCK) {
                                    if (remoteOut != null) {
                                        remoteOut.write(new byte[]{1, 21, 0, 0});
                                        remoteOut.flush();
                                    }
                                }
                                continue;
                            }
                            if (!v1Configured) {
                                StringBuilder hx = new StringBuilder();
                                for (int i = 0; i < Math.min(n, 32); i++) hx.append(String.format(Locale.US, "%02x", buf[i]));
                                Log.i(TAG, "v1 recv (" + n + "): " + hx);
                                if (n >= 3 && buf[0] == 1 && (buf[1] == 7 || buf[1] == 27 || buf[1] == 36 || buf[1] == 38)) {
                                    v1Configured = true;
                                    connected = true;
                                    lastError = "";
                                    Log.i(TAG, "Remote v1 ACTIVE on port " + REMOTE_PORT);
                                }
                            }
                        }
                    } else {
                        while (paired && !shuttingDown && !s.isClosed()) {
                            stage = "v2-read";
                            byte[] frame = readVarintFrame(in);
                            handleRemoteV2Message(frame);
                        }
                    }
                } catch (Throwable t) {
                    String m = t.getMessage();
                    if (paired) {
                        lastError = stage + ": " + (m == null ? t.getClass().getSimpleName() : m);
                        Log.w(TAG, "Remote loop disconnected [" + stage + "]: " + lastError);
                        if ("handshake".equals(stage) || "connect".equals(stage)) {
                            useLanIp = !useLanIp;
                            handshakeFails++;
                            if (protoVer == 1 && handshakeFails >= 2) {
                                selfBlocked = true;
                                lastError = "AtvRemoteService v4.6 menolak koneksi dari IP STB sendiri di port 6466";
                                Log.w(TAG, "Stopping v1 reconnect loop: " + lastError);
                                break;
                            }
                        }
                    }
                } finally {
                    closeRemoteSock();
                }
                if (!paired || shuttingDown) break;
                try { Thread.sleep(backoffMs); } catch (InterruptedException ignored) { break; }
                backoffMs = Math.min(8000L, backoffMs * 2L);
            }
        }, "atv-remote-conn");
        remoteLoopThread.setDaemon(true);
        remoteLoopThread.start();
    }

    private static void handleRemoteV2Message(byte[] frame) throws IOException {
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
                if (field == 1) {
                    int sup = (int) readNestedVarint(sub, 1, DESIRED_FEATURES);
                    activeFeatures = (sup & DESIRED_FEATURES);
                    if (activeFeatures == 0) activeFeatures = DESIRED_FEATURES;
                    Proto reply = new Proto().msg(1, new Proto()
                            .varint(1, activeFeatures)
                            .msg(2, new Proto().varint(3, 1).str(4, "1").str(5, "atvremote").str(6, "1.0.0")));
                    sendRawV2(reply.toByteArray());
                } else if (field == 2) {
                    sendRawV2(new Proto().msg(2, new Proto().varint(1, activeFeatures)).toByteArray());
                    connected = true;
                    lastError = "";
                    Log.i(TAG, "Remote v2 ACTIVE features=" + activeFeatures);
                } else if (field == 8) {
                    int val1 = (int) readNestedVarint(sub, 1, 0);
                    sendRawV2(new Proto().msg(9, new Proto().varint(1, val1)).toByteArray());
                } else if (field == 20) {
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
                } else if (field == 22) {
                    byte[] tfs = readNestedBytes(sub, 2);
                    if (tfs != null) {
                        imeFieldCounter = (int) readNestedVarint(tfs, 1, 0);
                        hasImeFieldCounter = imeFieldCounter > 0;
                    }
                } else if (field == 40) {
                    connected = true;
                    lastError = "";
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

    private static void sendRawV2(byte[] data) throws IOException {
        synchronized (WRITE_LOCK) {
            if (remoteOut != null) writeVarintFrame(remoteOut, data);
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
        v1Configured = false;
        synchronized (WRITE_LOCK) {
            remoteOut = null;
            if (remoteSock != null) {
                try { remoteSock.close(); } catch (Throwable ignored) {}
                remoteSock = null;
            }
        }
    }

    // ---- v1 4-byte Big-Endian JSON framing ----
    private static void writeV1Json(OutputStream out, JSONObject obj) throws IOException {
        byte[] b = obj.toString().getBytes(StandardCharsets.UTF_8);
        DataOutputStream dos = new DataOutputStream(out);
        dos.writeInt(b.length);
        dos.write(b);
        dos.flush();
    }

    private static JSONObject readV1Json(InputStream in) throws Exception {
        DataInputStream dis = new DataInputStream(in);
        int len = dis.readInt();
        if (len <= 0 || len > 65536) throw new IOException("Invalid v1 frame len: " + len);
        byte[] b = new byte[len];
        dis.readFully(b);
        return new JSONObject(new String(b, StandardCharsets.UTF_8));
    }

    // ---- v2 varint-prefixed protobuf framing ----
    private static void writeVarintFrame(OutputStream out, byte[] payload) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(payload.length + 5);
        writeVarint(bos, payload.length);
        bos.write(payload);
        out.write(bos.toByteArray());
        out.flush();
    }

    private static byte[] readVarintFrame(InputStream in) throws IOException {
        int len = 0, shift = 0;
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
        return (int) readVarintLong(b, posRef);
    }

    private static long readVarintLong(byte[] b, int[] posRef) {
        long res = 0; int shift = 0; int pos = posRef[0];
        while (pos < b.length) {
            int v = b[pos++] & 0xFF;
            res |= (long) (v & 0x7F) << shift;
            if ((v & 0x80) == 0) break;
            shift += 7;
        }
        posRef[0] = pos;
        return res;
    }

    private static int readStatus(byte[] frame) { return (int) readNestedVarint(frame, 2, -1); }

    private static long readNestedVarint(byte[] b, int wantField, long def) {
        int[] p = {0};
        while (p[0] < b.length) {
            long tag = readVarintLong(b, p);
            int f = (int) (tag >>> 3), wt = (int) (tag & 7);
            if (wt == 0) {
                long v = readVarintLong(b, p);
                if (f == wantField) return v;
            } else if (wt == 2) { p[0] += readVarint(b, p); }
            else if (wt == 5) p[0] += 4;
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
            } else if (wt == 0) { readVarintLong(b, p); }
            else if (wt == 5) p[0] += 4;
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
        Proto varint(int field, long val) { writeVarint(out, ((long) field << 3)); writeVarint(out, val); return this; }
        Proto bytes(int field, byte[] data) { writeVarint(out, ((long) field << 3) | 2); writeVarint(out, data.length); out.write(data, 0, data.length); return this; }
        Proto str(int field, String s) { return bytes(field, s.getBytes(StandardCharsets.UTF_8)); }
        Proto msg(int field, Proto child) { return bytes(field, child.toByteArray()); }
        byte[] toByteArray() { return out.toByteArray(); }
    }

    // ---- Pure-Java ASN.1 DER self-signed X.509 v3 certificate generator ----
    private static byte[] buildSelfSignedX509Der(KeyPair kp, String cn) throws Exception {
        byte[] sigAlg = derSeq(derOid(1, 2, 840, 113549, 1, 1, 11), derNull());
        byte[] name = derSeq(derSet(derSeq(derOid(2, 5, 4, 3), derUtf8(cn))));
        SimpleDateFormat sdf = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        long now = System.currentTimeMillis();
        byte[] validity = derSeq(
                derUtcTime(sdf.format(new Date(now - 86_400_000L))),
                derUtcTime(sdf.format(new Date(now + 10L * 365L * 86_400_000L))));
        byte[] spki = kp.getPublic().getEncoded();
        byte[] serial = derInt(new BigInteger(63, new SecureRandom()).add(BigInteger.ONE));
        byte[] version = derCtx(0, derInt(BigInteger.valueOf(2)));
        byte[] tbs = derSeq(version, serial, sigAlg, name, validity, name, spki);
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(kp.getPrivate());
        sig.update(tbs);
        return derSeq(tbs, sigAlg, derBitStr(sig.sign()));
    }

    private static byte[] derTlv(int tag, byte[]... parts) {
        int len = 0; for (byte[] p : parts) len += p.length;
        ByteArrayOutputStream o = new ByteArrayOutputStream(len + 6);
        o.write(tag);
        if (len < 128) o.write(len);
        else if (len < 256) { o.write(0x81); o.write(len); }
        else if (len < 65536) { o.write(0x82); o.write((len >> 8) & 0xFF); o.write(len & 0xFF); }
        else { o.write(0x83); o.write((len >> 16) & 0xFF); o.write((len >> 8) & 0xFF); o.write(len & 0xFF); }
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
            if (v < 128) o.write(v);
            else {
                byte[] tmp = new byte[5]; int k = 0;
                tmp[k++] = (byte) (v & 0x7F); v >>>= 7;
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
        try (FileOutputStream fos = new FileOutputStream(f)) { fos.write(data); }
    }
}
