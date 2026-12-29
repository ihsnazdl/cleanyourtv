package com.gathin.tvremote;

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
 * Dual-protocol Android TV Remote client (v1 JSON/Binary + v2 Protobuf) running on the phone.
 * Connects directly from the phone's IP to the STB's com.google.android.tv.remote.service:
 * - <host>:6467 (PIN pairing: 4-char hex for v1 / 6-char hex for v2)
 * - <host>:6466 (full hardware-equivalent key & IME injection across ALL apps)
 */
final class AtvRemoteClient {
    private static final String TAG = "TvRemoteAtv";
    private static volatile AtvRemoteClient activeInstance;
    static AtvRemoteClient active() { return activeInstance; }
    private static final int PAIRING_PORT = 6467;
    private static final int REMOTE_PORT = 6466;
    private static final String PREFS = "tvremote_atv";
    private static final String KEY_HOST = "host";
    private static final String KEY_PAIRED = "paired";
    private static final String KEY_PROTO = "proto_ver";
    private static final String KEY_SERVER_NAME = "server_name";
    private static final String CERT_FILE = "phone_atv_cert.der";
    private static final String PRIV_FILE = "phone_atv_key.pk8";
    private static final int DESIRED_FEATURES = 1 | 2 | 4 | 16 | 32 | 64 | 512;

    private static final byte[] V1_CONFIG = {
            1, 0, 0, 21, 0, 0, 0, 1, 0, 0, 0, 1, 32, 3, 0, 0, 0, 0, 0, 0, 4, 't', 'e', 's', 't'
    };

    interface Listener {
        void onStateChanged();
    }

    private final Context appCtx;
    private volatile Listener listener;
    private SSLContext sslCtx;
    private X509Certificate clientCert;

    private volatile String host = "192.168.18.8";
    private volatile boolean paired;
    private volatile int protoVer = 1;
    private volatile boolean connected;
    private volatile boolean pairing;
    private volatile int pairProtoVer = 1;
    private volatile String lastError = "";
    private volatile String serverName = "";

    private SSLSocket pairSock;
    private X509Certificate pairServerCert;
    private final Object pairLock = new Object();

    private SSLSocket remoteSock;
    private OutputStream remoteOut;
    private volatile boolean v1Configured;
    private int v1Counter;
    private volatile int activeFeatures = DESIRED_FEATURES;
    private volatile int imeCounter;
    private volatile int imeFieldCounter;
    private volatile boolean hasImeCounter;
    private volatile boolean hasImeFieldCounter;
    private volatile boolean shuttingDown;
    private Thread remoteLoopThread;
    private final java.util.concurrent.atomic.AtomicInteger connGen = new java.util.concurrent.atomic.AtomicInteger(0);
    private final Object writeLock = new Object();
    private final ExecutorService pairExec = Executors.newSingleThreadExecutor();
    private final ExecutorService sendExec = Executors.newSingleThreadExecutor();

    AtvRemoteClient(Context ctx, Listener listener) {
        this.appCtx = ctx.getApplicationContext();
        this.listener = listener;
        activeInstance = this;
        SharedPreferences sp = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        host = sp.getString(KEY_HOST, "192.168.18.8");
        paired = sp.getBoolean(KEY_PAIRED, false);
        protoVer = sp.getInt(KEY_PROTO, 1);
        serverName = sp.getString(KEY_SERVER_NAME, "");
        if (paired) {
            ensureIdentityAndConnectAsync(0L);
        }
    }

    String getHost() { return host; }
    boolean hasSavedHost() {
        return !appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_HOST, "").trim().isEmpty();
    }
    boolean isPaired() { return paired; }
    boolean isConnected() { return connected && remoteOut != null; }
    boolean isPairing() { return pairing; }
    int getProtoVer() { return pairing ? pairProtoVer : protoVer; }
    int getPinLength() { return getProtoVer() == 1 ? 4 : 6; }
    String getLastError() { return lastError; }
    String getServerName() { return serverName; }

    void setHost(String newHost) {
        String clean = newHost == null ? "" : newHost.trim()
                .replace("http://", "").replace("https://", "");
        int slash = clean.indexOf('/');
        if (slash > 0) clean = clean.substring(0, slash);
        int colon = clean.indexOf(':');
        if (colon > 0) clean = clean.substring(0, colon);
        if (clean.isEmpty()) return;
        boolean changed = !clean.equals(host);
        host = clean;
        appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_HOST, clean).apply();
        if (changed) {
            closePairSock();
            closeRemoteSock();
            lastError = "";
            if (paired) {
                ensureIdentityAndConnectAsync(0L);
            }
            notifyState();
        }
    }

    void reconnectIfNeeded() {
        if (paired && !isConnected()) {
            ensureIdentityAndConnectAsync(0L);
        }
    }

    void cancelPairing() {
        pairing = false;
        closePairSock();
        notifyState();
    }

    private void notifyState() {
        Listener l = listener;
        if (l != null) l.onStateChanged();
    }

    private synchronized void ensureIdentity() throws Exception {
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
                cert = null;
                priv = null;
            }
        }
        if (cert == null || priv == null) {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
            kpg.initialize(2048, new SecureRandom());
            KeyPair kp = kpg.generateKeyPair();
            byte[] derCert = buildSelfSignedX509Der(kp, "CleanYourTV Phone Remote");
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
                    @Override public String[] getClientAliases(String keyType, java.security.Principal[] issuers) { return new String[]{"atv"}; }
                    @Override public String chooseClientAlias(String[] keyType, java.security.Principal[] issuers, java.net.Socket socket) { return "atv"; }
                    @Override public String[] getServerAliases(String keyType, java.security.Principal[] issuers) { return baseKm.getServerAliases(keyType, issuers); }
                    @Override public String chooseServerAlias(String keyType, java.security.Principal[] issuers, java.net.Socket socket) { return baseKm.chooseServerAlias(keyType, issuers, socket); }
                    @Override public X509Certificate[] getCertificateChain(String alias) { return baseKm.getCertificateChain(alias); }
                    @Override public PrivateKey getPrivateKey(String alias) { return baseKm.getPrivateKey(alias); }
                }
        };
        TrustManager[] tm = new TrustManager[]{new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }};
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kms, tm, new SecureRandom());
        clientCert = cert;
        sslCtx = ctx;
    }

    private void ensureIdentityAndConnectAsync(long initialDelayMs) {
        new Thread(() -> {
            try {
                ensureIdentity();
                startRemoteLoop(initialDelayMs);
            } catch (Throwable t) {
                lastError = "Cert: " + t.getMessage();
                notifyState();
            }
        }, "atv-init").start();
    }

    interface Callback {
        void onResult(boolean ok, String msg);
    }

    void startPairing(Callback cb) {
        pairExec.execute(() -> {
            try {
                closePairSock();
                ensureIdentity();
                lastError = "";
                pairing = false;
                if (tryStartPairingV1()) {
                    pairProtoVer = 1;
                    pairing = true;
                    notifyState();
                    cb.onResult(true, "Masukkan kode 4 karakter yang tampil di layar TV (v1).");
                    return;
                }
                tryStartPairingV2();
                pairProtoVer = 2;
                pairing = true;
                notifyState();
                cb.onResult(true, "Masukkan kode 6 karakter yang tampil di layar TV (v2).");
            } catch (Throwable t) {
                closePairSock();
                pairing = false;
                lastError = t.getMessage() == null ? "Gagal menghubungi TV di " + host : t.getMessage();
                notifyState();
                cb.onResult(false, "Gagal memulai pairing: " + lastError);
            }
        });
    }

    void finishPairing(String rawPin, Callback cb) {
        int expectedLen = pairProtoVer == 1 ? 4 : 6;
        String pin = rawPin == null ? "" : rawPin.trim().replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if (!pin.matches("[0-9A-F]{" + expectedLen + "}")) {
            cb.onResult(false, "PIN harus tepat " + expectedLen + " karakter heksadesimal (0-9, A-F).");
            return;
        }
        pairExec.execute(() -> {
            try {
                SSLSocket s;
                X509Certificate srvCert;
                synchronized (pairLock) {
                    s = pairSock;
                    srvCert = pairServerCert;
                }
                if (s == null || srvCert == null || s.isClosed()) {
                    throw new IOException("Sesi pairing kedaluwarsa. Tekan Tampilkan PIN lagi.");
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
                    throw new IOException("PIN tidak cocok. Cek kembali " + expectedLen + " karakter di TV.");
                }

                if (pairProtoVer == 1) {
                    JSONObject sec = new JSONObject()
                            .put("protocol_version", 1)
                            .put("status", 200)
                            .put("type", 40)
                            .put("payload", new JSONObject().put("secret", Base64.encodeToString(hash, Base64.NO_WRAP)));
                    writeV1Json(s.getOutputStream(), sec);
                    JSONObject ack = readV1Json(s.getInputStream());
                    if (ack.optInt("status", -1) != 200 || ack.optInt("type", -1) != 41) {
                        throw new IOException("PIN ditolak TV (" + ack.optInt("status", -1) + ").");
                    }
                } else {
                    Proto secret = new Proto().varint(1, 2).varint(2, 200)
                            .msg(40, new Proto().bytes(1, hash));
                    writeVarintFrame(s.getOutputStream(), secret.toByteArray());
                    byte[] ack = readVarintFrame(s.getInputStream());
                    int st = readStatus(ack);
                    if (st != 200) throw new IOException("PIN ditolak TV (" + st + ").");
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
                // Allow AtvRemoteService v4.6 ~350ms to persist the newly paired client certificate before opening port 6466
                startRemoteLoop(350L);
                notifyState();
                cb.onResult(true, "Terhubung ke TV (Remote v" + protoVer + ")! D-pad & angka aktif di semua aplikasi.");
            } catch (Throwable t) {
                lastError = t.getMessage() == null ? "PIN salah" : t.getMessage();
                notifyState();
                cb.onResult(false, lastError);
            }
        });
    }

    void unpair() {
        connGen.incrementAndGet();
        paired = false;
        pairing = false;
        connected = false;
        v1Configured = false;
        lastError = "";
        closePairSock();
        closeRemoteSock();
        Thread t = remoteLoopThread;
        if (t != null) t.interrupt();
        appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_PAIRED, false).apply();
        notifyState();
    }

    boolean sendKey(int keyCode) {
        return sendKeyAction(keyCode, 2);
    }

    /** action: 0 = DOWN, 1 = UP, 2 = TAP (short press+release). */
    boolean sendKeyAction(int keyCode, int action) {
        if (!paired || !connected || remoteOut == null) return false;
        if (protoVer == 1) {
            if (keyCode < 0) return false;
            final int kc = keyCode;
            sendExec.execute(() -> {
                try {
                    if (action == 0 || action == 2) {
                        long tsDown = System.currentTimeMillis();
                        byte[] downPkt = buildV1KeyPacket(tsDown, 0, kc);
                        synchronized (writeLock) {
                            if (remoteOut == null) return;
                            remoteOut.write(downPkt);
                            remoteOut.flush();
                        }
                    }
                    if (action == 2) Thread.sleep(35L);
                    if (action == 1 || action == 2) {
                        long tsUp = System.currentTimeMillis();
                        byte[] upPkt = buildV1KeyPacket(tsUp, 1, kc);
                        synchronized (writeLock) {
                            if (remoteOut == null) return;
                            remoteOut.write(upPkt);
                            remoteOut.flush();
                        }
                    }
                } catch (Throwable t) {
                    closeRemoteSock();
                    notifyState();
                }
            });
            return true;
        }
        try {
            int dir = (action == 0) ? 1 : ((action == 1) ? 2 : 3);
            byte[] payload = new Proto()
                    .msg(10, new Proto().varint(1, keyCode).varint(2, dir))
                    .toByteArray();
            sendExec.execute(() -> {
                try {
                    synchronized (writeLock) {
                        if (remoteOut != null) writeVarintFrame(remoteOut, payload);
                    }
                } catch (Throwable t) {
                    closeRemoteSock();
                    notifyState();
                }
            });
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    boolean sendText(String text) {
        if (!paired || !connected || remoteOut == null || protoVer != 2 || text == null || text.isEmpty()) return false;
        try {
            Proto editObj = new Proto().varint(1, 0).varint(2, 0).str(3, text);
            Proto editInfo = new Proto().varint(1, 1).msg(2, editObj);
            Proto batch = new Proto()
                    .varint(1, hasImeCounter ? imeCounter : 1)
                    .varint(2, hasImeFieldCounter ? imeFieldCounter : 1)
                    .msg(3, editInfo);
            byte[] payload = new Proto().msg(21, batch).toByteArray();
            sendExec.execute(() -> {
                try {
                    synchronized (writeLock) {
                        if (remoteOut != null) writeVarintFrame(remoteOut, payload);
                    }
                } catch (Throwable t) {
                    closeRemoteSock();
                    notifyState();
                }
            });
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private SSLSocket openPairSocket() throws Exception {
        SSLSocket s = (SSLSocket) sslCtx.getSocketFactory().createSocket();
        s.setSoTimeout(8_000);
        s.connect(new InetSocketAddress(host, PAIRING_PORT), 4500);
        s.startHandshake();
        Certificate[] peerCerts = s.getSession().getPeerCertificates();
        if (peerCerts.length == 0 || !(peerCerts[0] instanceof X509Certificate)) {
            s.close();
            throw new IOException("Sertifikat TV tidak ditemukan");
        }
        synchronized (pairLock) {
            pairSock = s;
            pairServerCert = (X509Certificate) peerCerts[0];
        }
        return s;
    }

    private boolean tryStartPairingV1() {
        try {
            SSLSocket s = openPairSocket();
            OutputStream out = s.getOutputStream();
            InputStream in = s.getInputStream();

            writeV1Json(out, new JSONObject().put("protocol_version", 1).put("status", 200).put("type", 10)
                    .put("payload", new JSONObject().put("service_name", "androidtvremote").put("client_name", "CleanYourTV HP")));
            JSONObject r1 = readV1Json(in);
            if (r1.optInt("status", -1) != 200 || r1.optInt("type", -1) != 11) {
                closePairSock(); return false;
            }
            JSONObject enc = new JSONObject().put("symbol_length", 4).put("type", 3);
            writeV1Json(out, new JSONObject().put("protocol_version", 1).put("status", 200).put("type", 20)
                    .put("payload", new JSONObject().put("output_encodings", new JSONArray().put(enc))
                            .put("input_encodings", new JSONArray().put(enc)).put("preferred_role", 1)));
            JSONObject r2 = readV1Json(in);
            if (r2.optInt("status", -1) != 200 || r2.optInt("type", -1) != 20) {
                closePairSock(); return false;
            }
            writeV1Json(out, new JSONObject().put("protocol_version", 1).put("status", 200).put("type", 30)
                    .put("payload", new JSONObject().put("encoding", enc).put("client_role", 1)));
            JSONObject r3 = readV1Json(in);
            if (r3.optInt("status", -1) != 200 || r3.optInt("type", -1) != 31) {
                closePairSock(); return false;
            }
            s.setSoTimeout(90_000);
            return true;
        } catch (Throwable t) {
            Log.i(TAG, "v1 probe skipped: " + t.getMessage());
            closePairSock();
            return false;
        }
    }

    private void tryStartPairingV2() throws Exception {
        SSLSocket s = openPairSocket();
        OutputStream out = s.getOutputStream();
        InputStream in = s.getInputStream();

        writeVarintFrame(out, new Proto().varint(1, 2).varint(2, 200)
                .msg(10, new Proto().str(1, "atvremote").str(2, "CleanYourTV HP")).toByteArray());
        byte[] f1 = readVarintFrame(in);
        if (readStatus(f1) != 200) throw new IOException("PairingRequest v2 ditolak (" + readStatus(f1) + ")");
        String srv = readNestedString(f1, 11, 1);
        if (srv != null && !srv.isEmpty()) serverName = srv;

        writeVarintFrame(out, new Proto().varint(1, 2).varint(2, 200)
                .msg(20, new Proto().msg(1, new Proto().varint(1, 3).varint(2, 6)).varint(3, 1)).toByteArray());
        if (readStatus(readVarintFrame(in)) != 200) throw new IOException("Options v2 ditolak");

        writeVarintFrame(out, new Proto().varint(1, 2).varint(2, 200)
                .msg(30, new Proto().msg(1, new Proto().varint(1, 3).varint(2, 6)).varint(2, 1)).toByteArray());
        if (readStatus(readVarintFrame(in)) != 200) throw new IOException("Configuration v2 ditolak");
        s.setSoTimeout(90_000);
    }

    private static byte[] buildV1KeyPacket(long tsMs, int action, int keyCode) {
        return new byte[]{
                1, 2, 0, 16,
                (byte) ((tsMs >>> 56) & 0xFF), (byte) ((tsMs >>> 48) & 0xFF),
                (byte) ((tsMs >>> 40) & 0xFF), (byte) ((tsMs >>> 32) & 0xFF),
                (byte) ((tsMs >>> 24) & 0xFF), (byte) ((tsMs >>> 16) & 0xFF),
                (byte) ((tsMs >>> 8) & 0xFF), (byte) (tsMs & 0xFF),
                0, 0, 0, (byte) (action & 0xFF),
                (byte) ((keyCode >>> 24) & 0xFF), (byte) ((keyCode >>> 16) & 0xFF),
                (byte) ((keyCode >>> 8) & 0xFF), (byte) (keyCode & 0xFF)
        };
    }

    private synchronized void startRemoteLoop(long initialDelayMs) {
        final int myGen = connGen.incrementAndGet();
        closeRemoteSock();
        if (remoteLoopThread != null) {
            remoteLoopThread.interrupt();
        }
        shuttingDown = false;
        remoteLoopThread = new Thread(() -> {
            if (initialDelayMs > 0L) {
                try { Thread.sleep(initialDelayMs); } catch (InterruptedException ignored) { return; }
            }
            long backoffMs = 500L;
            while (paired && !shuttingDown && connGen.get() == myGen) {
                try {
                    ensureIdentity();
                    SSLSocket s = (SSLSocket) sslCtx.getSocketFactory().createSocket();
                    s.setTcpNoDelay(true);
                    s.setSoTimeout(35_000);
                    s.connect(new InetSocketAddress(host, REMOTE_PORT), 4500);
                    s.startHandshake();
                    if (connGen.get() != myGen || !paired || shuttingDown) {
                        try { s.close(); } catch (Throwable ignored) {}
                        break;
                    }
                    synchronized (writeLock) {
                        remoteSock = s;
                        remoteOut = s.getOutputStream();
                        v1Configured = false;
                        v1Counter = 0;
                    }
                    InputStream in = s.getInputStream();
                    backoffMs = 800L;

                    if (protoVer == 1) {
                        synchronized (writeLock) {
                            remoteOut.write(V1_CONFIG);
                            remoteOut.flush();
                        }
                        // Exact 4-byte V1 framing [version(1), type(1), len(2-byte BE)] + payload(len)
                        // so coalesced or split TCP packets NEVER miss PING (type 20) -> PONG (type 21)!
                        DataInputStream dis = new DataInputStream(in);
                        while (paired && !shuttingDown && connGen.get() == myGen && !s.isClosed()) {
                            int ver = dis.readUnsignedByte();
                            int type = dis.readUnsignedByte();
                            int len = dis.readUnsignedShort();
                            if (len > 65535) throw new IOException("Bad v1 frame len: " + len);
                            byte[] payload = len > 0 ? new byte[len] : null;
                            if (payload != null) dis.readFully(payload);

                            if (ver == 1 && !v1Configured && (type == 7 || type == 10 || type == 20
                                    || type == 27 || type == 36 || type == 38 || type == 40)) {
                                v1Configured = true;
                                connected = true;
                                lastError = "";
                                Log.i(TAG, "Remote v1 connected to " + host + ":" + REMOTE_PORT);
                                notifyState();
                            }
                            if (ver == 1 && type == 20) {
                                synchronized (writeLock) {
                                    if (remoteOut != null) {
                                        remoteOut.write(new byte[]{1, 21, 0, 0});
                                        remoteOut.flush();
                                    }
                                }
                            }
                        }
                    } else {
                        while (paired && !shuttingDown && connGen.get() == myGen && !s.isClosed()) {
                            handleRemoteV2Message(readVarintFrame(in));
                        }
                    }
                } catch (Throwable t) {
                    if (paired && connGen.get() == myGen) {
                        lastError = t.getMessage() == null ? "Terputus" : t.getMessage();
                        notifyState();
                    }
                } finally {
                    if (connGen.get() == myGen) {
                        closeRemoteSock();
                        notifyState();
                    }
                }
                if (!paired || shuttingDown || connGen.get() != myGen) break;
                try { Thread.sleep(backoffMs); } catch (InterruptedException ignored) { break; }
                backoffMs = Math.min(6000L, backoffMs * 2L);
            }
        }, "atv-remote-conn-" + myGen);
        remoteLoopThread.setDaemon(true);
        remoteLoopThread.start();
    }

    private void handleRemoteV2Message(byte[] frame) throws IOException {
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
                    sendRawV2(new Proto().msg(1, new Proto()
                            .varint(1, activeFeatures)
                            .msg(2, new Proto().varint(3, 1).str(4, "1").str(5, "atvremote").str(6, "1.0.0"))).toByteArray());
                } else if (field == 2) {
                    sendRawV2(new Proto().msg(2, new Proto().varint(1, activeFeatures)).toByteArray());
                    connected = true;
                    lastError = "";
                    notifyState();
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
                    notifyState();
                }
            } else if (wt == 0) {
                readVarintLong(frame, p);
            } else if (wt == 5) p[0] += 4;
            else if (wt == 1) p[0] += 8;
            else break;
        }
    }

    private void sendRawV2(byte[] data) throws IOException {
        synchronized (writeLock) {
            if (remoteOut != null) writeVarintFrame(remoteOut, data);
        }
    }

    private void closePairSock() {
        synchronized (pairLock) {
            if (pairSock != null) {
                try { pairSock.close(); } catch (Throwable ignored) {}
                pairSock = null;
            }
            pairServerCert = null;
        }
    }

    private void closeRemoteSock() {
        connected = false;
        v1Configured = false;
        synchronized (writeLock) {
            remoteOut = null;
            if (remoteSock != null) {
                try { remoteSock.close(); } catch (Throwable ignored) {}
                remoteSock = null;
            }
        }
    }

    void destroy() {
        connGen.incrementAndGet();
        shuttingDown = true;
        closePairSock();
        closeRemoteSock();
        if (remoteLoopThread != null) remoteLoopThread.interrupt();
        pairExec.shutdownNow();
        sendExec.shutdownNow();
    }

    // ---- v1 4-byte BE JSON framing ----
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

    // ---- v2 varint protobuf framing ----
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
            if (b < 0) throw new EOFException("EOF frame len");
            len |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
            if (shift > 35) throw new IOException("Varint overflow");
        }
        if (len < 0 || len > 256 * 1024) throw new IOException("Invalid len: " + len);
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) throw new EOFException("EOF payload");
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

    private static int readVarint(byte[] b, int[] posRef) { return (int) readVarintLong(b, posRef); }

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
            } else if (wt == 2) p[0] += readVarint(b, p);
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
            } else if (wt == 0) readVarintLong(b, p);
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
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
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
