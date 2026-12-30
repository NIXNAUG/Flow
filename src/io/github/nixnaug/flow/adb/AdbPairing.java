package io.github.nixnaug.flow.adb;

import io.github.nixnaug.flow.Lang;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/** 「使用配对码配对设备」的发起方，等同于电脑上的 adb pair。 */
public final class AdbPairing {
    static final byte[] CLIENT = text("adb pair client\0"), SERVER = text("adb pair server\0");
    static final String LABEL = "adb-label\0";
    static final int INFO = 8192;

    /** 从 TLS 连接导出密钥，安卓和电脑上的接口不同。 */
    public interface Exporter {
        byte[] export(SSLSocket socket, String label, int length) throws IOException;
    }

    public static final class WrongCode extends IOException {
        WrongCode(Throwable cause) {
            super(Lang.t("配对码不对，或者配对窗口已经关了", "Wrong pairing code, or the pairing dialog was closed"), cause);
        }
    }

    /** 这个端口不是配对窗口。 */
    public static final class NotPairing extends IOException {
        NotPairing(Throwable cause) {
            super(Lang.t("没找到配对码窗口。打开它，别关，再填一次", "Pairing dialog not found. Keep it open and try again"), cause);
        }
    }

    private AdbPairing() { }

    public static void pair(int port, String code, AdbKey key, String name, Exporter exporter)
            throws IOException, GeneralSecurityException {
        Socket plain = new Socket();
        try {
            plain.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            plain.setSoTimeout(2500);
            plain.setTcpNoDelay(true);
            SSLSocket tls;
            try {
                tls = key.wrap(plain);
            } catch (IOException e) {
                throw new NotPairing(e);
            }
            plain.setSoTimeout(10000);
            DataInputStream in = new DataInputStream(tls.getInputStream());
            DataOutputStream out = new DataOutputStream(tls.getOutputStream());

            Spake2 spake = new Spake2(true, CLIENT, SERVER, join(text(code), exporter.export(tls, LABEL, 64)));
            send(out, 0, spake.message());
            byte[] first;
            try {
                first = receive(in, 0);
            } catch (IOException e) {
                throw new NotPairing(e);
            }
            byte[] secret = cipherKey(spake.finish(first));

            byte[] info = new byte[INFO], line = key.line(name);
            System.arraycopy(line, 0, info, 1, line.length);
            try {
                // 码不对时，手机解不开这一段，会直接断开。
                send(out, 1, crypt(Cipher.ENCRYPT_MODE, secret, info));
                crypt(Cipher.DECRYPT_MODE, secret, receive(in, 1));
            } catch (EOFException | SocketException | SSLException | GeneralSecurityException e) {
                throw new WrongCode(e);
            }
        } finally {
            plain.close();
        }
    }

    static void send(DataOutputStream out, int type, byte[] data) throws IOException {
        byte[] all = new byte[6 + data.length];
        all[0] = 1;
        all[1] = (byte) type;
        for (int i = 0; i < 4; i++) all[2 + i] = (byte) (data.length >>> (24 - 8 * i));
        System.arraycopy(data, 0, all, 6, data.length);
        out.write(all);
        out.flush();
    }

    static byte[] receive(DataInputStream in, int type) throws IOException {
        int version = in.readUnsignedByte(), got = in.readUnsignedByte(), size = in.readInt();
        if (version != 1 || got != type || size <= 0 || size > 2 * INFO) throw new IOException(Lang.t("看不懂手机的配对回应", "Invalid pairing response from device"));
        byte[] data = new byte[size];
        in.readFully(data);
        return data;
    }

    /** HKDF-SHA256，取 16 字节。 */
    static byte[] cipherKey(byte[] material) throws GeneralSecurityException {
        byte[] prk = hmac(new byte[32], material);
        return Arrays.copyOf(hmac(prk, join(text("adb pairing_auth aes-128-gcm key"), new byte[] {1})), 16);
    }

    /** 每个方向只发一条，计数都从 0 开始。 */
    static byte[] crypt(int mode, byte[] key, byte[] data) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, new byte[12]));
        return cipher.doFinal(data);
    }

    private static byte[] hmac(byte[] key, byte[] data) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    static byte[] join(byte[] a, byte[] b) {
        byte[] all = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, all, a.length, b.length);
        return all;
    }

    static byte[] text(String s) {
        byte[] b = new byte[s.length()];
        for (int i = 0; i < b.length; i++) b[i] = (byte) s.charAt(i);
        return b;
    }
}