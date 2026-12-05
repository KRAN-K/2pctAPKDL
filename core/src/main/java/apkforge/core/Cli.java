package apkforge.core;

import java.io.File;

/** Desktop/command-line entry point for the same engine the Android app uses. */
public final class Cli {
    public static void main(String[] a) throws Exception {
        ApkProject.Log log = System.out::println;
        if (a.length >= 3 && a[0].equals("decompile")) {
            ApkProject.decompile(new File(a[1]), new File(a[2]), log);
        } else if (a.length >= 5 && a[0].equals("build")) {        // build DIR OUT.apk KEYSTORE PASS
            File out = new File(a[2]);
            File unsigned = new File(out.getPath() + ".unsigned");
            ApkProject.open(new File(a[1])).build(unsigned, log);
            Signing.Key k = Signing.load(new File(a[3]), a[4].toCharArray(), null, null);
            Signing.sign(unsigned, out, k);
            unsigned.delete();
            System.out.println("Signed " + out + "  SHA-256 " + Signing.signerSha256(out)
                    + "  verified=" + Signing.verify(out));
        } else if (a.length >= 3 && a[0].equals("keygen")) {       // keygen FILE PASS
            System.out.println(Signing.createKeystore(new File(a[1]), a[2].toCharArray(), "apkforge", "apkforge").sha256());
        } else if (a.length >= 2 && a[0].equals("keystore")) {   // keystore FILE [PASS]
            System.out.print(KeystoreInfo.describe(KeystoreInfo.open(new File(a[1]),
                    a.length > 2 ? a[2].toCharArray() : new char[0])));
        } else if (a.length >= 2 && a[0].equals("certs")) {      // certs APK
            File apk = new File(a[1]);
            System.out.println("Schemes: " + KeystoreInfo.apkSchemes(apk));
            for (java.security.cert.X509Certificate c : KeystoreInfo.apkCertificates(apk))
                System.out.print(KeystoreInfo.describe(c));
        } else if (a.length >= 2 && a[0].equals("info")) {
            System.out.println(Signing.signerSha256(new File(a[1])) + "  verified=" + Signing.verify(new File(a[1])));
        } else {
            System.out.println("usage: decompile APK DIR | build DIR OUT.apk KEYSTORE PASS | keygen FILE PASS | info APK | keystore FILE [PASS] | certs APK");
        }
    }
}
