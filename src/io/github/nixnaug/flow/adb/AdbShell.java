package io.github.nixnaug.flow.adb;

import io.github.nixnaug.flow.Lang;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.GeneralSecurityException;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/** 连本机的无线调试，执行一条命令，等同于电脑上的 adb shell。 */
public final class AdbShell {
    private static final int CNXN = 0x4e584e43, STLS = 0x534c5453, AUTH = 0x48545541, OPEN = 0x4e45504f,
            OKAY = 0x59414b4f, CLSE = 0x45534c43, WRTE = 0x45545257;
    private static final int MAX = 1 << 20;

    /** 手机不认识这把密钥：没配对过，或者配对被用户删了。 */
    public static final class Unpaired extends IOException {
        Unpaired(Throwable cause) {
            super(Lang.t("手机不认这次的配对，要重新设置一次", "Pairing was revoked or not recognized. Please pair again"), cause);
        }
    }

    /** 只看这个端口是不是无线调试，不登录。 */
    public static boolean answers(int port) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", port), 1000);
            s.setSoTimeout(1200);
            write(s.getOutputStream(), CNXN, 0x01000001, MAX, AdbPairing.text("host::features=cmd,shell_v2\0"));
            return read(new DataInputStream(s.getInputStream())).type == STLS;
        } catch (IOException e) {
            return false;
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
                // 只是问一下。
            }
        }
    }

    private AdbShell() { }

    public static String run(int port, AdbKey key, String command) throws IOException, GeneralSecurityException {
        Socket plain = new Socket();
        try {
            plain.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            plain.setSoTimeout(15000);
            plain.setTcpNoDelay(true);
            byte[] banner = AdbPairing.text("host::features=cmd,shell_v2\0");
            DataInputStream in = new DataInputStream(plain.getInputStream());
            OutputStream out = plain.getOutputStream();
            write(out, CNXN, 0x01000001, MAX, banner);
            Message m = read(in);
            if (m.type != STLS) throw new IOException(Lang.t("这个端口不是无线调试", "This port is not Wireless debugging"));
            write(out, STLS, 0x01000000, 0, new byte[0]);
            try {
                SSLSocket tls = key.wrap(plain);
                in = new DataInputStream(tls.getInputStream());
                out = tls.getOutputStream();
                m = read(in);
            } catch (SSLException e) {
                throw new Unpaired(e);
            }
            if (m.type == AUTH) throw new Unpaired(null);
            if (m.type != CNXN) throw new IOException(Lang.t("无线调试没有接受连接", "Wireless debugging rejected the connection"));

            write(out, OPEN, 1, 0, AdbPairing.text("shell:" + command + "\0"));
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            while (true) {
                m = read(in);
                if (m.type == WRTE) {
                    result.write(m.data);
                    write(out, OKAY, 1, m.a, new byte[0]);
                } else if (m.type == CLSE) {
                    write(out, CLSE, 1, m.a, new byte[0]);
                    return result.toString("UTF-8");
                }
            }
        } finally {
            plain.close();
        }
    }

    private static final class Message {
        int type, a;
        byte[] data;
    }

    private static void write(OutputStream out, int type, int a, int b, byte[] data) throws IOException {
        int sum = 0;
        for (byte x : data) sum += x & 255;
        ByteBuffer m = ByteBuffer.allocate(24 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        m.putInt(type).putInt(a).putInt(b).putInt(data.length).putInt(sum).putInt(~type).put(data);
        out.write(m.array());
        out.flush();
    }

    private static Message read(DataInputStream in) throws IOException {
        byte[] head = new byte[24];
        in.readFully(head);
        ByteBuffer b = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
        Message m = new Message();
        m.type = b.getInt(0);
        m.a = b.getInt(4);
        int size = b.getInt(12);
        if (b.getInt(20) != ~m.type || size < 0 || size > MAX) throw new IOException(Lang.t("看不懂无线调试的回应", "Invalid response from Wireless debugging"));
        m.data = new byte[size];
        in.readFully(m.data);
        return m;
    }
}