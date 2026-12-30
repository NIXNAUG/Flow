package io.github.nixnaug.flow.adb;

import io.github.nixnaug.flow.Lang;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509TrustManager;

/** 这台手机上 Flow 自己的调试密钥。配对以后系统记住它，下次就不用再输配对码。 */
public final class AdbKey {
    private final PrivateKey secret;
    private final RSAPublicKey open;
    private final X509Certificate certificate;

    private AdbKey(PrivateKey secret) throws GeneralSecurityException, IOException {
        this.secret = secret;
        RSAPrivateCrtKey crt = (RSAPrivateCrtKey) secret;
        open = (RSAPublicKey) KeyFactory.getInstance("RSA")
                .generatePublic(new RSAPublicKeySpec(crt.getModulus(), crt.getPublicExponent()));
        certificate = certify();
    }

    /** 没有就新建一把，存在 App 的私有目录里。 */
    public static synchronized AdbKey load(File file) throws GeneralSecurityException, IOException {
        if (file.length() > 0) {
            byte[] data = new byte[(int) file.length()];
            FileInputStream in = new FileInputStream(file);
            try {
                for (int n = 0, r; n < data.length; n += r) if ((r = in.read(data, n, data.length - n)) < 0) break;
            } finally {
                in.close();
            }
            return new AdbKey(KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(data)));
        }
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        AdbKey key = new AdbKey(generator.generateKeyPair().getPrivate());
        File fresh = new File(file.getPath() + ".new");
        FileOutputStream out = new FileOutputStream(fresh);
        try {
            out.write(key.secret.getEncoded());
        } finally {
            out.close();
        }
        if (!fresh.renameTo(file)) throw new IOException(Lang.t("存不下调试密钥", "Cannot save debugging key"));
        return key;
    }

    /** adb 自己的公钥格式，见 AOSP 的 android_pubkey.c。 */
    byte[] line(String name) throws IOException {
        BigInteger n = open.getModulus(), word = BigInteger.ONE.shiftLeft(32);
        ByteBuffer b = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(64).putInt(word.subtract(n.modInverse(word)).intValue());
        little(b, n);
        little(b, BigInteger.ONE.shiftLeft(4096).mod(n));
        b.putInt(open.getPublicExponent().intValue());
        return (Base64.getEncoder().encodeToString(b.array()) + " " + name).getBytes("UTF-8");
    }

    private static void little(ByteBuffer b, BigInteger v) {
        for (int i = 0; i < 256; i++) b.put(v.shiftRight(8 * i).byteValue());
    }

    SSLContext tls() throws GeneralSecurityException {
        SSLContext context = SSLContext.getInstance("TLSv1.3");
        context.init(new KeyManager[] {new Own()}, new TrustManager[] {new Any()}, new SecureRandom());
        return context;
    }

    /** 只连本机 127.0.0.1 上的调试服务，对方没有可供核对的证书；配对码那一步由 SPAKE2 保证。 */
    SSLSocket wrap(Socket plain) throws GeneralSecurityException, IOException {
        SSLSocket s = (SSLSocket) tls().getSocketFactory().createSocket(plain, "localhost", plain.getPort(), true);
        s.setUseClientMode(true);
        s.setEnabledProtocols(new String[] {"TLSv1.3"});
        s.startHandshake();
        return s;
    }

    private final class Own extends X509ExtendedKeyManager {
        @Override public String chooseClientAlias(String[] type, Principal[] issuers, Socket socket) { return "adb"; }
        @Override public String chooseEngineClientAlias(String[] type, Principal[] issuers, SSLEngine engine) { return "adb"; }
        @Override public String[] getClientAliases(String type, Principal[] issuers) { return new String[] {"adb"}; }
        @Override public String chooseServerAlias(String type, Principal[] issuers, Socket socket) { return "adb"; }
        @Override public String[] getServerAliases(String type, Principal[] issuers) { return new String[] {"adb"}; }
        @Override public X509Certificate[] getCertificateChain(String alias) { return new X509Certificate[] {certificate}; }
        @Override public PrivateKey getPrivateKey(String alias) { return secret; }
    }

    private static final class Any implements X509TrustManager {
        @Override public void checkClientTrusted(X509Certificate[] chain, String type) { }
        @Override public void checkServerTrusted(X509Certificate[] chain, String type) { }
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }

    // ---------- 自签证书（安卓没有现成的公开接口，直接按 DER 拼） ----------

    private X509Certificate certify() throws GeneralSecurityException, IOException {
        byte[] algorithm = der(0x30, der(0x06, Spake2.hex("2a864886f70d01010b")), der(0x05));
        byte[] name = der(0x30, der(0x31, der(0x30, der(0x06, Spake2.hex("550403")), der(0x0c, "Flow".getBytes("UTF-8")))));
        byte[] body = der(0x30, der(0xa0, der(0x02, new byte[] {2})), der(0x02, new byte[] {1}), algorithm, name,
                der(0x30, der(0x17, "200101000000Z".getBytes("UTF-8")), der(0x17, "491231235959Z".getBytes("UTF-8"))),
                name, open.getEncoded());
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(secret);
        signer.update(body);
        byte[] all = der(0x30, body, algorithm, der(0x03, new byte[] {0}, signer.sign()));
        return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(all));
    }

    private static byte[] der(int tag, byte[]... parts) throws IOException {
        int size = 0;
        for (byte[] p : parts) size += p.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        if (size < 128) {
            out.write(size);
        } else if (size < 256) {
            out.write(0x81);
            out.write(size);
        } else {
            out.write(0x82);
            out.write(size >> 8);
            out.write(size);
        }
        for (byte[] p : parts) out.write(p);
        return out.toByteArray();
    }
}