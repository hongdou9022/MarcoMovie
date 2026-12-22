package com.cloud.movie.tv;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedKeyManager;

/**
 * Pure-JVM zero-dependency RFC 5280 X.509 v3 self-signed EC P-256 certificate generator and
 * TLS 1.2/1.3 server {@link SSLContext} builder for MarcoRemote Protocol v1.0.
 */
final class MarcoRemoteCert {
    private static final String KEY_ALIAS = "marco_remote_v1";

    private MarcoRemoteCert() {}

    static final class Identity {
        final PrivateKey privateKey;
        final X509Certificate certificate;
        final String fingerprintSha256;

        Identity(PrivateKey privateKey, X509Certificate certificate) throws Exception {
            this.privateKey = privateKey;
            this.certificate = certificate;
            this.fingerprintSha256 = sha256Fingerprint(certificate);
        }
    }

    static String sha256Fingerprint(X509Certificate cert) throws Exception {
        return MarcoRemoteCodec.sha256Hex(cert.getEncoded());
    }

    static Identity createEphemeral(String commonName) throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"), new SecureRandom());
        KeyPair kp = kpg.generateKeyPair();
        X509Certificate cert =
                generateSelfSignedEcCert(kp.getPublic(), kp.getPrivate(), commonName);
        return new Identity(kp.getPrivate(), cert);
    }

    static Identity loadOrCreateFileIdentity(File keystoreFile, char[] password, String commonName)
            throws Exception {
        if (keystoreFile.isFile() && keystoreFile.length() > 0) {
            try {
                KeyStore ks = KeyStore.getInstance("PKCS12");
                FileInputStream fis = new FileInputStream(keystoreFile);
                try {
                    ks.load(fis, password);
                } finally {
                    fis.close();
                }
                if (ks.containsAlias(KEY_ALIAS)) {
                    PrivateKey key = (PrivateKey) ks.getKey(KEY_ALIAS, password);
                    Certificate cert = ks.getCertificate(KEY_ALIAS);
                    if (key != null && cert instanceof X509Certificate) {
                        X509Certificate x509 = (X509Certificate) cert;
                        if (x509.getNotAfter() != null
                                && x509.getNotAfter().getTime()
                                        > System.currentTimeMillis() + 7L * 86400_000L) {
                            return new Identity(key, x509);
                        }
                    }
                }
            } catch (Exception ignored) {
                // Corrupt or unreadable fallback keystore; regenerate cleanly below.
            }
        }
        Identity fresh = createEphemeral(commonName);
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, password);
        ks.setKeyEntry(
                KEY_ALIAS, fresh.privateKey, password, new Certificate[] {fresh.certificate});
        File parent = keystoreFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File tmp = new File(keystoreFile.getPath() + ".tmp");
        FileOutputStream fos = new FileOutputStream(tmp);
        try {
            ks.store(fos, password);
            fos.flush();
        } finally {
            fos.close();
        }
        if (keystoreFile.exists()) {
            keystoreFile.delete();
        }
        if (!tmp.renameTo(keystoreFile)) {
            FileOutputStream direct = new FileOutputStream(keystoreFile);
            try {
                ks.store(direct, password);
                direct.flush();
            } finally {
                direct.close();
            }
            tmp.delete();
        }
        return fresh;
    }

    static SSLContext createServerSslContext(Identity identity) throws Exception {
        SSLContext ctx;
        try {
            ctx = SSLContext.getInstance("TLSv1.3");
        } catch (Exception ignored) {
            ctx = SSLContext.getInstance("TLSv1.2");
        }
        ctx.init(
                new KeyManager[] {
                    new SingleIdentityKeyManager(identity.privateKey, identity.certificate)
                },
                null,
                new SecureRandom());
        return ctx;
    }

    static String[] filterTls12Plus(String[] supported) {
        List<String> out = new ArrayList<String>();
        if (supported != null) {
            for (String p : supported) {
                if ("TLSv1.3".equals(p) || "TLSv1.2".equals(p)) {
                    out.add(p);
                }
            }
        }
        if (out.isEmpty()) {
            out.add("TLSv1.2");
        }
        return out.toArray(new String[out.size()]);
    }

    private static final class SingleIdentityKeyManager extends X509ExtendedKeyManager {
        private final PrivateKey key;
        private final X509Certificate[] chain;

        SingleIdentityKeyManager(PrivateKey key, X509Certificate cert) {
            this.key = key;
            this.chain = new X509Certificate[] {cert};
        }

        @Override
        public String[] getClientAliases(String keyType, Principal[] issuers) {
            return new String[0];
        }

        @Override
        public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
            return null;
        }

        @Override
        public String[] getServerAliases(String keyType, Principal[] issuers) {
            return isEcKeyType(keyType) ? new String[] {KEY_ALIAS} : new String[0];
        }

        @Override
        public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
            return isEcKeyType(keyType) ? KEY_ALIAS : null;
        }

        @Override
        public String chooseEngineServerAlias(
                String keyType, Principal[] issuers, SSLEngine engine) {
            return isEcKeyType(keyType) ? KEY_ALIAS : null;
        }

        @Override
        public X509Certificate[] getCertificateChain(String alias) {
            return KEY_ALIAS.equals(alias) ? chain.clone() : null;
        }

        @Override
        public PrivateKey getPrivateKey(String alias) {
            return KEY_ALIAS.equals(alias) ? key : null;
        }

        private static boolean isEcKeyType(String keyType) {
            return keyType != null && keyType.toUpperCase(Locale.US).startsWith("EC");
        }
    }

    // --- Minimal RFC 5280 X.509 v3 DER encoder for ECDSA-with-SHA256 ---

    static X509Certificate generateSelfSignedEcCert(
            PublicKey publicKey, PrivateKey privateKey, String commonName) throws Exception {
        String cn =
                (commonName == null || commonName.trim().isEmpty())
                        ? "MarcoMovie-Remote"
                        : commonName.trim();
        if (cn.length() > 64) {
            cn = cn.substring(0, 64);
        }

        long now = System.currentTimeMillis();
        Date notBefore = new Date(now - 24L * 3600_000L);
        Date notAfter = new Date(now + 3650L * 24L * 3600_000L); // 10 years (< 2050 UTCTime)

        byte[] serialBytes = new byte[15];
        new SecureRandom().nextBytes(serialBytes);
        BigInteger serial = new BigInteger(1, serialBytes).add(BigInteger.ONE);

        byte[] sigAlgId = derSequence(derOid(new int[] {1, 2, 840, 10045, 4, 3, 2}));
        byte[] name = derNameCn(cn);
        byte[] validity = derSequence(concat(derUtcTime(notBefore), derUtcTime(notAfter)));
        byte[] spki = publicKey.getEncoded();

        byte[] versionField = derExplicit(0, derInteger(BigInteger.valueOf(2))); // v3
        byte[] basicConstraints =
                derSequence(
                        concat(
                                derOid(new int[] {2, 5, 29, 19}),
                                derBoolean(true),
                                derOctetString(derSequence(new byte[0]))));
        byte[] keyUsage =
                derSequence(
                        concat(
                                derOid(new int[] {2, 5, 29, 15}),
                                derBoolean(true),
                                derOctetString(derBitString(new byte[] {(byte) 0x80}, 7))));
        byte[] extKeyUsage =
                derSequence(
                        concat(
                                derOid(new int[] {2, 5, 29, 37}),
                                derOctetString(
                                        derSequence(
                                                derOid(new int[] {1, 3, 6, 1, 5, 5, 7, 3, 1})))));
        byte[] extensionsField =
                derExplicit(3, derSequence(concat(basicConstraints, keyUsage, extKeyUsage)));

        byte[] tbs =
                derSequence(
                        concat(
                                versionField,
                                derInteger(serial),
                                sigAlgId,
                                name,
                                validity,
                                name,
                                spki,
                                extensionsField));

        Signature sig = Signature.getInstance("SHA256withECDSA");
        sig.initSign(privateKey);
        sig.update(tbs);
        byte[] signatureBytes = sig.sign();

        byte[] certDer = derSequence(concat(tbs, sigAlgId, derBitString(signatureBytes, 0)));
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        return (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(certDer));
    }

    private static byte[] derNameCn(String cn) {
        byte[] atv = derSequence(concat(derOid(new int[] {2, 5, 4, 3}), derUtf8String(cn)));
        byte[] rdn = derTag(0x31, atv);
        return derSequence(rdn);
    }

    private static byte[] derUtcTime(Date date) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
        fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        byte[] ascii = fmt.format(date).getBytes(StandardCharsets.US_ASCII);
        return derTag(0x17, ascii);
    }

    private static byte[] derInteger(BigInteger v) {
        return derTag(0x02, v.toByteArray());
    }

    private static byte[] derBoolean(boolean v) {
        return derTag(0x01, new byte[] {(byte) (v ? 0xff : 0x00)});
    }

    private static byte[] derOctetString(byte[] content) {
        return derTag(0x04, content);
    }

    private static byte[] derUtf8String(String s) {
        return derTag(0x0c, s.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] derBitString(byte[] content, int unusedBits) {
        byte[] out = new byte[content.length + 1];
        out[0] = (byte) (unusedBits & 0xff);
        System.arraycopy(content, 0, out, 1, content.length);
        return derTag(0x03, out);
    }

    private static byte[] derSequence(byte[] content) {
        return derTag(0x30, content);
    }

    private static byte[] derExplicit(int tagNum, byte[] content) {
        return derTag(0xa0 | (tagNum & 0x1f), content);
    }

    private static byte[] derOid(int[] arcs) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(arcs[0] * 40 + arcs[1]);
        for (int i = 2; i < arcs.length; i++) {
            int val = arcs[i];
            if (val == 0) {
                out.write(0);
            } else {
                byte[] buf = new byte[5];
                int n = 0;
                while (val > 0) {
                    buf[n++] = (byte) (val & 0x7f);
                    val >>>= 7;
                }
                for (int j = n - 1; j >= 0; j--) {
                    out.write(j > 0 ? (buf[j] | 0x80) : buf[j]);
                }
            }
        }
        return derTag(0x06, out.toByteArray());
    }

    private static byte[] derTag(int tag, byte[] content) {
        int len = content.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream(len + 6);
        out.write(tag);
        if (len < 128) {
            out.write(len);
        } else {
            byte[] lenBytes = new byte[4];
            int n = 0;
            int rem = len;
            while (rem > 0) {
                lenBytes[n++] = (byte) (rem & 0xff);
                rem >>>= 8;
            }
            out.write(0x80 | n);
            for (int i = n - 1; i >= 0; i--) {
                out.write(lenBytes[i]);
            }
        }
        out.write(content, 0, len);
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] p : parts) total += p.length;
        byte[] out = new byte[total];
        int pos = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }
}
