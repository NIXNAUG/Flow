package io.github.nixnaug.flow.adb;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import javax.crypto.Cipher;
import javax.net.ssl.*;

/**
 * 在电脑上假扮手机的配对端，让真正的 adb 来配对，核对 SPAKE2 和加密是否与官方一致；再用自己的发起方配一次。
 * 需要 JDK 25 以上（要用 TLS 导出密钥的接口）。用法见 dev/README.md。
 */
public class PairTest {
    static byte[] export(SSLSocket s, String label, int length) throws IOException {
        return ((ExtendedSSLSession) s.getSession()).exportKeyingMaterialData(label, null, length);
    }

    public static void main(String[] a) throws Exception {
        points("M", Spake2.M);
        points("N", Spake2.N);
        Path dir = Files.createTempDirectory("pairtest");
        AdbKey phone = AdbKey.load(dir.resolve("phone").toFile()), app = AdbKey.load(dir.resolve("app").toFile());
        AdbKey again = AdbKey.load(dir.resolve("app").toFile());
        System.out.println("key reload same: " + Arrays.equals(app.line("x"), again.line("x")));

        int port = serve(phone, "123456");
        Process p = new ProcessBuilder(a[0], "pair", "127.0.0.1:" + port, "123456").redirectErrorStream(true).start();
        System.out.println("real adb, right code: " + new String(p.getInputStream().readAllBytes()).trim());
        Thread.sleep(300);

        port = serve(phone, "123456");
        AdbPairing.pair(port, "123456", app, "Flow", PairTest::export);
        System.out.println("own client, right code: ok");
        Thread.sleep(300);

        port = serve(phone, "123456");
        try {
            AdbPairing.pair(port, "654321", app, "Flow", PairTest::export);
            System.out.println("own client, wrong code: ACCEPTED (bad)");
        } catch (AdbPairing.WrongCode e) {
            System.out.println("own client, wrong code: refused");
        }
        Thread.sleep(300);
    }

    /** BoringSSL 里这两个点是由固定文字反复哈希得到的，重算一遍核对没有抄错。 */
    static void points(String which, byte[] want) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        byte[] v = sha.digest(("edwards25519 point generation seed (" + which + ")").getBytes("UTF-8"));
        for (int i = 0; i < 100; i++) {
            Spake2.Point q = Spake2.Point.decode(v);
            if (q != null) {
                System.out.println("point " + which + " matches: " + Arrays.equals(q.encode(), want) + " (round " + (i + 1) + ")");
                return;
            }
            v = sha.digest(v);
        }
    }

    static int serve(AdbKey key, String code) throws Exception {
        ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            try (Socket plain = server.accept(); server) {
                SSLSocket s = (SSLSocket) key.tls().getSocketFactory().createSocket(plain, null, true);
                s.setUseClientMode(false);
                s.setWantClientAuth(true);
                s.setEnabledProtocols(new String[] {"TLSv1.3"});
                s.startHandshake();
                DataInputStream in = new DataInputStream(s.getInputStream());
                DataOutputStream out = new DataOutputStream(s.getOutputStream());
                Spake2 spake = new Spake2(false, AdbPairing.SERVER, AdbPairing.CLIENT,
                        AdbPairing.join(AdbPairing.text(code), export(s, AdbPairing.LABEL, 64)));
                AdbPairing.send(out, 0, spake.message());
                byte[] secret = AdbPairing.cipherKey(spake.finish(AdbPairing.receive(in, 0)));
                byte[] info = AdbPairing.crypt(Cipher.DECRYPT_MODE, secret, AdbPairing.receive(in, 1));
                int end = 1;
                while (info[end] != 0) end++;
                String line = new String(info, 1, end - 1, "UTF-8");
                byte[] blob = Base64.getDecoder().decode(line.split(" ")[0]);
                System.out.println("  phone side: type=" + info[0] + " size=" + info.length + " key bytes=" + blob.length
                        + " words=" + blob[0] + " name given=" + (line.indexOf(' ') > 0));
                byte[] mine = new byte[AdbPairing.INFO];
                mine[0] = 1;
                byte[] guid = "adb-TEST-guid".getBytes();
                System.arraycopy(guid, 0, mine, 1, guid.length);
                AdbPairing.send(out, 1, AdbPairing.crypt(Cipher.ENCRYPT_MODE, secret, mine));
                Thread.sleep(200);
            } catch (Exception e) {
                System.out.println("  phone side: " + e);
            }
        });
        t.start();
        return server.getLocalPort();
    }
}