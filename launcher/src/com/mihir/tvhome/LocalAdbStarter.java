package com.mihir.tvhome;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.crypto.Cipher;

/**
 * Connects to local adbd (127.0.0.1:5555) on boot / launcher start to ensure
 * /data/local/tmp/vol_daemon.jar is running without needing a PC.
 */
public final class LocalAdbStarter {
    private static final String TAG = "LocalAdbStarter";
    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_WRTE = 0x45545257;

    private static final int ADB_AUTH_TOKEN = 1;
    private static final int ADB_AUTH_SIGNATURE = 2;
    private static final int ADB_AUTH_RSAPUBLICKEY = 3;

    private static final int ADB_VERSION = 0x01000000;
    private static final int MAX_PAYLOAD = 4096;

    // SHA-1 DigestInfo DER prefix for RSA PKCS#1 v1.5
    private static final byte[] SHA1_PREFIX = new byte[] {
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };

    private static final AtomicBoolean IN_FLIGHT = new AtomicBoolean(false);

    private LocalAdbStarter() {}

    public static void ensureVolumeDaemonAsync(Context ctx) {
        if (!IN_FLIGHT.compareAndSet(false, true)) return;
        final Context appCtx = ctx.getApplicationContext();
        Thread t = new Thread(() -> {
            try {
                // Retry briefly after boot in case adbd is still binding TCP 5555
                for (int attempt = 0; attempt < 3; attempt++) {
                    if (tryStartDaemon(appCtx)) break;
                    Thread.sleep(2000);
                }
            } catch (Throwable ignored) {
            } finally {
                IN_FLIGHT.set(false);
            }
        }, "LocalAdbStarter");
        t.setDaemon(true);
        t.start();
    }

    private static boolean tryStartDaemon(Context ctx) {
        Socket sock = null;
        try {
            KeyPair kp = getOrCreateKeyPair(ctx);
            sock = new Socket();
            sock.connect(new InetSocketAddress("127.0.0.1", 5555), 3000);
            sock.setSoTimeout(30000);
            DataInputStream in = new DataInputStream(sock.getInputStream());
            OutputStream out = sock.getOutputStream();

            sendPacket(out, A_CNXN, ADB_VERSION, MAX_PAYLOAD,
                    "host::nothing-tv\0".getBytes(StandardCharsets.UTF_8));

            boolean sentSig = false;
            while (true) {
                AdbPacket pkt = readPacket(in);
                if (pkt.cmd == A_AUTH && pkt.arg0 == ADB_AUTH_TOKEN) {
                    if (!sentSig) {
                        sentSig = true;
                        byte[] sig = signToken(kp.getPrivate(), pkt.payload);
                        sendPacket(out, A_AUTH, ADB_AUTH_SIGNATURE, 0, sig);
                    } else {
                        byte[] pub = encodeAdbPublicKey((RSAPublicKey) kp.getPublic());
                        sendPacket(out, A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, pub);
                    }
                } else if (pkt.cmd == A_CNXN) {
                    break;
                } else {
                    Log.w(TAG, "Unexpected ADB packet during handshake: 0x" + Integer.toHexString(pkt.cmd));
                    return false;
                }
            }

            String cmd = "shell:pgrep -x vol_daemon >/dev/null || "
                    + "setsid sh -c 'CLASSPATH=/data/local/tmp/vol_daemon.jar "
                    + "app_process /system/bin --nice-name=vol_daemon "
                    + "VolumeHoldDaemon /dev/input/event4 "
                    + ">/data/local/tmp/vol_daemon.log 2>&1' </dev/null >/dev/null 2>&1 &\0";
            int localId = 1;
            sendPacket(out, A_OPEN, localId, 0, cmd.getBytes(StandardCharsets.UTF_8));

            long deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline) {
                AdbPacket pkt = readPacket(in);
                if (pkt.cmd == A_WRTE) {
                    sendPacket(out, A_OKAY, localId, pkt.arg0, new byte[0]);
                } else if (pkt.cmd == A_CLSE) {
                    sendPacket(out, A_CLSE, localId, pkt.arg0, new byte[0]);
                    break;
                }
            }
            Log.i(TAG, "VolumeHoldDaemon ensured via local ADB");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "tryStartDaemon failed: " + t.getMessage());
            return false;
        } finally {
            if (sock != null) {
                try { sock.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private static KeyPair getOrCreateKeyPair(Context ctx) throws Exception {
        File privFile = new File(ctx.getFilesDir(), "adb_priv.der");
        File pubFile = new File(ctx.getFilesDir(), "adb_pub.der");
        if (privFile.exists() && pubFile.exists()) {
            byte[] privBytes = readAll(privFile);
            byte[] pubBytes = readAll(pubFile);
            KeyFactory kf = KeyFactory.getInstance("RSA");
            return new KeyPair(
                    kf.generatePublic(new X509EncodedKeySpec(pubBytes)),
                    kf.generatePrivate(new PKCS8EncodedKeySpec(privBytes)));
        }
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();
        writeAll(privFile, kp.getPrivate().getEncoded());
        writeAll(pubFile, kp.getPublic().getEncoded());
        return kp;
    }

    private static byte[] readAll(File f) throws Exception {
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int n = fis.read(b, off, b.length - off);
                if (n < 0) break;
                off += n;
            }
            return b;
        }
    }

    private static void writeAll(File f, byte[] data) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(data);
        }
    }

    private static byte[] signToken(PrivateKey priv, byte[] token) throws Exception {
        byte[] digestInfo = new byte[SHA1_PREFIX.length + token.length];
        System.arraycopy(SHA1_PREFIX, 0, digestInfo, 0, SHA1_PREFIX.length);
        System.arraycopy(token, 0, digestInfo, SHA1_PREFIX.length, token.length);
        Cipher c = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        c.init(Cipher.ENCRYPT_MODE, priv);
        return c.doFinal(digestInfo);
    }

    private static byte[] encodeAdbPublicKey(RSAPublicKey pub) {
        BigInteger n = pub.getModulus();
        int words = 64; // 2048 / 32
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = n.mod(r32).modInverse(r32).negate().mod(r32);
        BigInteger r = BigInteger.ONE.shiftLeft(2048);
        BigInteger rr = r.multiply(r).mod(n);

        ByteBuffer bb = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(words);
        bb.putInt(n0inv.intValue());
        writeWordsLE(bb, n, words);
        writeWordsLE(bb, rr, words);
        bb.putInt(pub.getPublicExponent().intValue());

        String b64 = Base64.encodeToString(bb.array(), Base64.NO_WRAP);
        return (b64 + " nothing-tv@localhost\0").getBytes(StandardCharsets.UTF_8);
    }

    private static void writeWordsLE(ByteBuffer bb, BigInteger val, int words) {
        BigInteger mask = BigInteger.ONE.shiftLeft(32).subtract(BigInteger.ONE);
        BigInteger cur = val;
        for (int i = 0; i < words; i++) {
            bb.putInt(cur.and(mask).intValue());
            cur = cur.shiftRight(32);
        }
    }

    private static void sendPacket(OutputStream out, int cmd, int arg0, int arg1, byte[] payload)
            throws Exception {
        int sum = 0;
        for (byte b : payload) sum += (b & 0xFF);
        ByteBuffer hdr = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putInt(cmd);
        hdr.putInt(arg0);
        hdr.putInt(arg1);
        hdr.putInt(payload.length);
        hdr.putInt(sum);
        hdr.putInt(cmd ^ 0xFFFFFFFF);
        out.write(hdr.array());
        if (payload.length > 0) out.write(payload);
        out.flush();
    }

    private static AdbPacket readPacket(DataInputStream in) throws Exception {
        byte[] hdrBytes = new byte[24];
        in.readFully(hdrBytes);
        ByteBuffer hdr = ByteBuffer.wrap(hdrBytes).order(ByteOrder.LITTLE_ENDIAN);
        int cmd = hdr.getInt();
        int arg0 = hdr.getInt();
        int arg1 = hdr.getInt();
        int len = hdr.getInt();
        hdr.getInt(); // checksum
        hdr.getInt(); // magic
        byte[] payload = new byte[len];
        if (len > 0) in.readFully(payload);
        return new AdbPacket(cmd, arg0, arg1, payload);
    }

    private static final class AdbPacket {
        final int cmd, arg0, arg1;
        final byte[] payload;
        AdbPacket(int cmd, int arg0, int arg1, byte[] payload) {
            this.cmd = cmd;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.payload = payload;
        }
    }
}
