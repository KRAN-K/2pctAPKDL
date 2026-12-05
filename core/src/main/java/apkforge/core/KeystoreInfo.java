package apkforge.core;

import com.android.apksig.ApkVerifier;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.security.interfaces.DSAPublicKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Read-only inspection of keystores and APK signing certificates. */
public final class KeystoreInfo {
    private KeystoreInfo() {}

    public static final class Entry {
        public String alias;
        public String kind;            // "Private key + certificate", "Trusted certificate", "Secret key"
        public List<X509Certificate> chain = new ArrayList<>();
        public Date created;
    }

    public static final class Result {
        public String type;            // PKCS12, JKS, BKS
        public boolean integrityChecked;
        public List<Entry> entries = new ArrayList<>();
    }

    /**
     * Opens a keystore of any supported type. Password may be empty: JKS/BKS can still be
     * listed (without integrity check); PKCS12 usually needs it.
     */
    public static Result open(File file, char[] password) throws Exception {
        Exception last = null;
        boolean noPw = password == null || password.length == 0;
        String detected = detectFormat(file);
        String[] order = "JKS".equals(detected) ? new String[]{"JKS", "PKCS12"}
                : "JCEKS".equals(detected) ? new String[]{"JCEKS"}
                : "PKCS12".equals(detected) ? new String[]{"PKCS12"}
                : new String[]{"BKS", "PKCS12", "JKS"};
        for (String type : order) {
            try {
                KeyStore ks = KeyStore.getInstance(type);
                try (InputStream in = new FileInputStream(file)) { ks.load(in, noPw ? null : password); }
                Result r = new Result();
                r.type = detected != null ? detected : type;
                r.integrityChecked = !noPw;
                for (String a : Collections.list(ks.aliases())) {
                    Entry e = new Entry();
                    e.alias = a;
                    e.kind = ks.isKeyEntry(a)
                            ? (ks.getCertificateChain(a) != null ? "Private key + certificate" : "Secret key")
                            : "Trusted certificate";
                    try { e.created = ks.getCreationDate(a); } catch (Exception ignored) {}
                    Certificate[] chain = ks.isKeyEntry(a) ? ks.getCertificateChain(a)
                            : new Certificate[]{ks.getCertificate(a)};
                    if (chain != null) for (Certificate c : chain) if (c instanceof X509Certificate) e.chain.add((X509Certificate) c);
                    r.entries.add(e);
                }
                return r;
            } catch (Exception ex) {
                last = ex;
            }
        }
        throw new Exception("Cannot open keystore: wrong password, or an unsupported/corrupt file"
                + " (JKS files cannot be opened on Android: convert them to .p12 with keytool).", last);
    }

    /** Keystore format from the file's magic bytes, or null if unknown (e.g. BKS). */
    public static String detectFormat(File f) {
        byte[] h = new byte[4];
        try (InputStream in = new FileInputStream(f)) {
            if (in.read(h) != 4) return null;
        } catch (Exception e) {
            return null;
        }
        int m = ((h[0] & 0xFF) << 24) | ((h[1] & 0xFF) << 16) | ((h[2] & 0xFF) << 8) | (h[3] & 0xFF);
        if (m == 0xFEEDFEED) return "JKS";
        if (m == 0xCECECECE) return "JCEKS";
        if ((h[0] & 0xFF) == 0x30) return "PKCS12";
        return null;
    }

    /** All signer certificates of an APK (v1/v2/v3), even if the signature has problems. */
    public static List<X509Certificate> apkCertificates(File apk) {
        for (int minApi : new int[]{0, 24}) {
            try {
                ApkVerifier.Builder b = new ApkVerifier.Builder(apk);
                if (minApi > 0) b.setMinCheckedPlatformVersion(minApi);
                ApkVerifier.Result r = b.build().verify();
                if (r.getSignerCertificates() != null && !r.getSignerCertificates().isEmpty())
                    return r.getSignerCertificates();
            } catch (Exception ignored) {
            }
        }
        return Collections.emptyList();
    }

    /** Signature schemes an APK uses, e.g. "v1, v2, v3", or a reason it is not verified. */
    public static String apkSchemes(File apk) {
        try {
            ApkVerifier.Result r = new ApkVerifier.Builder(apk).build().verify();
            List<String> s = new ArrayList<>();
            if (r.isVerifiedUsingV1Scheme()) s.add("v1");
            if (r.isVerifiedUsingV2Scheme()) s.add("v2");
            try { if (r.isVerifiedUsingV3Scheme()) s.add("v3"); } catch (Throwable ignored) {}
            String out = s.isEmpty() ? "none verified" : String.join(", ", s);
            if (!r.isVerified()) out += " (NOT fully verified: " + r.getErrors() + ")";
            return out;
        } catch (Exception e) {
            return "unreadable: " + e.getMessage();
        }
    }

    /** SHA-256 fingerprint (AA:BB:..) of a certificate. */
    public static String sha256(X509Certificate c) { return digest("SHA-256", c); }

    /** Fingerprints of every signer certificate of an APK. */
    public static java.util.Set<String> apkFingerprints(File apk) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (X509Certificate c : apkCertificates(apk)) out.add(sha256(c));
        return out;
    }

    public static String describe(X509Certificate c) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        StringBuilder sb = new StringBuilder();
        sb.append("Owner:      ").append(c.getSubjectX500Principal().getName()).append('\n');
        sb.append("Issuer:     ").append(c.getIssuerX500Principal().getName())
                .append(c.getSubjectX500Principal().equals(c.getIssuerX500Principal()) ? "  (self-signed)" : "").append('\n');
        sb.append("Serial:     ").append(c.getSerialNumber().toString(16)).append('\n');
        sb.append("Valid:      ").append(f.format(c.getNotBefore())).append("  ->  ").append(f.format(c.getNotAfter()));
        Date now = new Date();
        if (now.after(c.getNotAfter())) sb.append("  EXPIRED");
        else if (now.before(c.getNotBefore())) sb.append("  NOT YET VALID");
        sb.append('\n');
        sb.append("Key:        ").append(keyInfo(c.getPublicKey())).append('\n');
        sb.append(publicKeyDetail(c.getPublicKey()));
        sb.append("Signature:  ").append(c.getSigAlgName()).append('\n');
        sb.append("Version:    v").append(c.getVersion()).append('\n');
        sb.append("SHA-256:    ").append(digest("SHA-256", c)).append('\n');
        sb.append("SHA-1:      ").append(digest("SHA-1", c)).append('\n');
        sb.append("MD5:        ").append(digest("MD5", c)).append('\n');
        return sb.toString();
    }

    public static String describe(Result r) {
        StringBuilder sb = new StringBuilder();
        sb.append("Keystore type: ").append(r.type)
                .append(r.integrityChecked ? "" : "  (no password: integrity NOT checked)").append('\n');
        sb.append("Entries: ").append(r.entries.size()).append("\n");
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        for (Entry e : r.entries) {
            sb.append("\n== Alias: ").append(e.alias).append("\n");
            sb.append("Type:       ").append(e.kind).append('\n');
            if (e.created != null) sb.append("Created:    ").append(f.format(e.created)).append('\n');
            sb.append("Chain:      ").append(e.chain.size()).append(" certificate(s)\n");
            for (int i = 0; i < e.chain.size(); i++) {
                sb.append("-- Certificate ").append(i + 1).append(" --\n").append(describe(e.chain.get(i)));
            }
        }
        return sb.toString();
    }

    public static String toPem(X509Certificate c) throws Exception {
        String b64 = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(c.getEncoded());
        return "-----BEGIN CERTIFICATE-----\n" + b64 + "\n-----END CERTIFICATE-----\n";
    }

    /** Multi-line public-key detail: RSA modulus + exponent, or EC/DSA params. */
    public static String publicKeyDetail(PublicKey k) {
        StringBuilder sb = new StringBuilder();
        if (k instanceof RSAPublicKey) {
            RSAPublicKey r = (RSAPublicKey) k;
            sb.append("Exponent:   ").append(r.getPublicExponent()).append('\n');
            String mod = r.getModulus().toString(16).toUpperCase(Locale.ROOT);
            sb.append("Modulus:    ").append(wrap(mod, 56, "            ")).append('\n');
        } else if (k instanceof ECPublicKey) {
            ECPublicKey e = (ECPublicKey) k;
            sb.append("EC point X: ").append(e.getW().getAffineX().toString(16).toUpperCase(Locale.ROOT)).append('\n');
            sb.append("EC point Y: ").append(e.getW().getAffineY().toString(16).toUpperCase(Locale.ROOT)).append('\n');
        } else if (k instanceof DSAPublicKey) {
            sb.append("DSA Y:      ").append(((DSAPublicKey) k).getY().toString(16).toUpperCase(Locale.ROOT)).append('\n');
        }
        return sb.toString();
    }

    private static String wrap(String s, int width, String indent) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i += width) {
            if (i > 0) sb.append('\n').append(indent);
            sb.append(s, i, Math.min(s.length(), i + width));
        }
        return sb.toString();
    }

    static String keyInfo(PublicKey k) {
        if (k instanceof RSAPublicKey) return "RSA " + ((RSAPublicKey) k).getModulus().bitLength() + "-bit";
        if (k instanceof ECPublicKey) return "EC " + ((ECPublicKey) k).getParams().getCurve().getField().getFieldSize() + "-bit";
        if (k instanceof DSAPublicKey) return "DSA " + ((DSAPublicKey) k).getParams().getP().bitLength() + "-bit";
        return k.getAlgorithm();
    }

    static String digest(String alg, X509Certificate c) {
        try {
            byte[] d = MessageDigest.getInstance(alg).digest(c.getEncoded());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < d.length; i++) { if (i > 0) sb.append(':'); sb.append(String.format("%02X", d[i])); }
            return sb.toString();
        } catch (Exception e) {
            return "?";
        }
    }
}
