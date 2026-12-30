package io.github.nixnaug.flow.adb;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * 无线调试配对用的 SPAKE2（edwards25519），与 BoringSSL 的 spake25519.c 逐字节一致：
 * 双方各凭配对码算出同一把密钥，码不对就算不出来。
 */
public final class Spake2 {
    private static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    private static final BigInteger ORDER = BigInteger.ONE.shiftLeft(252)
            .add(new BigInteger("27742317777372353535851937790883648493"));
    private static final BigInteger D = BigInteger.valueOf(-121665).multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P);
    private static final BigInteger ROOT = BigInteger.valueOf(2).modPow(P.subtract(BigInteger.ONE).shiftRight(2), P);
    private static final BigInteger EIGHT = BigInteger.valueOf(8);
    private static final Point BASE = Point.decode(hex("5866666666666666666666666666666666666666666666666666666666666666"));
    static final byte[] M = hex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e");
    static final byte[] N = hex("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778");

    private final boolean client;
    private final byte[] mine, theirs, passwordHash, message;
    private final BigInteger secret, password;

    /** client：配对时手机是 server，发起的一方是 client。 */
    public Spake2(boolean client, byte[] mine, byte[] theirs, byte[] code) throws GeneralSecurityException {
        this.client = client;
        this.mine = mine;
        this.theirs = theirs;
        byte[] random = new byte[64];
        new SecureRandom().nextBytes(random);
        secret = little(random).mod(ORDER).multiply(EIGHT);
        passwordHash = MessageDigest.getInstance("SHA-512").digest(code);
        BigInteger w = little(passwordHash).mod(ORDER);
        // BoringSSL 为了兼容旧版，把它凑成 8 的倍数。
        for (int bit = 0; bit < 3; bit++) if (w.testBit(bit)) w = w.add(ORDER.shiftLeft(bit));
        password = w;
        message = BASE.times(secret).plus(Point.decode(client ? M : N).times(password)).encode();
    }

    public byte[] message() {
        return message.clone();
    }

    public byte[] finish(byte[] peer) throws GeneralSecurityException {
        Point q = peer.length == 32 ? Point.decode(peer) : null;
        if (q == null) throw new GeneralSecurityException("bad SPAKE2 message");
        byte[] shared = q.plus(Point.decode(client ? N : M).times(password).negate()).times(secret).encode();
        MessageDigest sha = MessageDigest.getInstance("SHA-512");
        add(sha, client ? mine : theirs);
        add(sha, client ? theirs : mine);
        add(sha, client ? message : peer);
        add(sha, client ? peer : message);
        add(sha, shared);
        add(sha, passwordHash);
        return sha.digest();
    }

    private static void add(MessageDigest sha, byte[] data) {
        for (int i = 0; i < 8; i++) sha.update((byte) (i < 4 ? data.length >>> (8 * i) : 0));
        sha.update(data);
    }

    private static BigInteger little(byte[] b) {
        byte[] r = new byte[b.length];
        for (int i = 0; i < b.length; i++) r[i] = b[b.length - 1 - i];
        return new BigInteger(1, r);
    }

    static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    /** 扩展坐标：x = X/Z，y = Y/Z，T = XY/Z。 */
    static final class Point {
        private final BigInteger x, y, z, t;

        private Point(BigInteger x, BigInteger y, BigInteger z, BigInteger t) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.t = t;
        }

        /** 不在曲线上时返回 null。 */
        static Point decode(byte[] b) {
            byte[] c = b.clone();
            boolean odd = (c[31] & 0x80) != 0;
            c[31] &= 0x7f;
            BigInteger y = little(c);
            if (y.compareTo(P) >= 0) return null;
            BigInteger yy = y.multiply(y).mod(P);
            BigInteger xx = yy.subtract(BigInteger.ONE).multiply(D.multiply(yy).add(BigInteger.ONE).modInverse(P)).mod(P);
            BigInteger x = xx.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P);
            if (!x.multiply(x).mod(P).equals(xx)) x = x.multiply(ROOT).mod(P);
            if (!x.multiply(x).mod(P).equals(xx)) return null;
            if (x.testBit(0) != odd) x = P.subtract(x).mod(P);
            return new Point(x, y, BigInteger.ONE, x.multiply(y).mod(P));
        }

        byte[] encode() {
            BigInteger inverse = z.modInverse(P), ax = x.multiply(inverse).mod(P), ay = y.multiply(inverse).mod(P);
            byte[] out = new byte[32];
            for (int i = 0; i < 32; i++) out[i] = ay.shiftRight(8 * i).byteValue();
            if (ax.testBit(0)) out[31] |= (byte) 0x80;
            return out;
        }

        Point negate() {
            return new Point(P.subtract(x).mod(P), y, z, P.subtract(t).mod(P));
        }

        Point plus(Point o) {
            BigInteger a = y.subtract(x).multiply(o.y.subtract(o.x)).mod(P);
            BigInteger b = y.add(x).multiply(o.y.add(o.x)).mod(P);
            BigInteger c = t.multiply(o.t).mod(P).multiply(D).shiftLeft(1).mod(P);
            BigInteger d = z.multiply(o.z).shiftLeft(1).mod(P);
            BigInteger e = b.subtract(a), f = d.subtract(c), g = d.add(c), h = b.add(a);
            return new Point(e.multiply(f).mod(P), g.multiply(h).mod(P), f.multiply(g).mod(P), e.multiply(h).mod(P));
        }

        Point times(BigInteger k) {
            Point r = new Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO);
            for (int i = k.bitLength() - 1; i >= 0; i--) {
                r = r.plus(r);
                if (k.testBit(i)) r = r.plus(this);
            }
            return r;
        }
    }
}