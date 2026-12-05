package apkforge.core;

import com.android.apksig.ApkSigner;
import com.android.apksig.ApkVerifier;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.*;
import java.math.BigInteger;
import java.security.*;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.*;

/** Keystore handling and APK signing (v1 + v2 + v3 where supported) via apksig. */
public final class Signing {
    private Signing() {}

    public static final class Key {
        public final PrivateKey privateKey;
        public final List<X509Certificate> chain;
        public final String alias;
        Key(PrivateKey k, List<X509Certificate> c, String a) { privateKey = k; chain = c; alias = a; }
        public String sha256() { return fingerprint(chain.get(0)); }
        public String subject() { return chain.get(0).getSubjectX500Principal().getName(); }
    }

    /** Creates a new PKCS12 keystore holding one RSA key + self-signed cert valid ~100 years. */
    public static Key createKeystore(File file, char[] password, String alias, String commonName) throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(3072);
        KeyPair kp = g.generateKeyPair();
        X500Name name = new X500Name("CN=" + commonName.replace(",", " ") + ", O=apkforge");
        Date from = new Date(System.currentTimeMillis() - 86_400_000L);
        Calendar c = Calendar.getInstance();
        c.add(Calendar.YEAR, 100);
        X509v3CertificateBuilder b = new JcaX509v3CertificateBuilder(
                name, new BigInteger(64, new SecureRandom()), from, c.getTime(), name, kp.getPublic());
        ContentSigner cs = new JcaContentSignerBuilder("SHA256withRSA").build(kp.getPrivate());
        X509Certificate cert = new JcaX509CertificateConverter().getCertificate(b.build(cs));

        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setKeyEntry(alias, kp.getPrivate(), password, new Certificate[]{cert});
        file.getParentFile().mkdirs();
        try (OutputStream out = new FileOutputStream(file)) { ks.store(out, password); }
        return new Key(kp.getPrivate(), Collections.singletonList(cert), alias);
    }

    /**
     * Loads a key from a keystore (PKCS12 .p12/.pfx, BKS, or JKS where the platform supports it).
     * alias may be null when the keystore has exactly one key; keyPassword null = same as store password.
     */
    public static Key load(File file, char[] storePassword, String alias, char[] keyPassword) throws Exception {
        Exception last = null;
        for (String type : new String[]{"PKCS12", "JKS", "BKS"}) {
            try {
                KeyStore ks = KeyStore.getInstance(type);
                try (InputStream in = new FileInputStream(file)) { ks.load(in, storePassword); }
                String a = alias;
                if (a == null || a.isEmpty()) {
                    List<String> keys = new ArrayList<>();
                    for (String s : Collections.list(ks.aliases())) if (ks.isKeyEntry(s)) keys.add(s);
                    if (keys.size() != 1) throw new IllegalArgumentException("Keystore has " + keys.size()
                            + " keys " + keys + "; enter the alias");
                    a = keys.get(0);
                }
                PrivateKey pk = (PrivateKey) ks.getKey(a, keyPassword != null ? keyPassword : storePassword);
                if (pk == null) throw new IllegalArgumentException("No key named '" + a + "'");
                List<X509Certificate> chain = new ArrayList<>();
                for (Certificate cert : ks.getCertificateChain(a)) chain.add((X509Certificate) cert);
                return new Key(pk, chain, a);
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                last = e;
            }
        }
        throw new Exception("Could not open keystore (wrong password or unsupported type). "
                + "JKS files: convert with  keytool -importkeystore -srckeystore my.jks "
                + "-destkeystore my.p12 -deststoretype PKCS12", last);
    }

    /** Signs an unsigned (or signed - old signatures are replaced) APK. */
    public static void sign(File in, File out, Key key) throws Exception {
        ApkSigner.SignerConfig cfg = new ApkSigner.SignerConfig.Builder(
                "CERT", key.privateKey, key.chain).build();
        new ApkSigner.Builder(Collections.singletonList(cfg))
                .setInputApk(in)
                .setOutputApk(out)
                .setV1SigningEnabled(true)
                .setV2SigningEnabled(true)
                .build()
                .sign();
    }

    /** SHA-256 of the first signer certificate, or null if the APK has no valid signature. */
    public static String signerSha256(File apk) {
        // Second try ignores old Android versions, so v2/v3-only APKs still report their signer.
        for (int minApi : new int[]{0, 24}) {
            try {
                ApkVerifier.Builder b = new ApkVerifier.Builder(apk);
                if (minApi > 0) b.setMinCheckedPlatformVersion(minApi);
                List<X509Certificate> certs = b.build().verify().getSignerCertificates();
                if (certs != null && !certs.isEmpty()) return fingerprint(certs.get(0));
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    public static boolean verify(File apk) {
        try { return new ApkVerifier.Builder(apk).build().verify().isVerified(); }
        catch (Exception e) { return false; }
    }

    public static String fingerprint(X509Certificate c) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(c.getEncoded());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < d.length; i++) { if (i > 0) sb.append(':'); sb.append(String.format("%02X", d[i])); }
            return sb.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
