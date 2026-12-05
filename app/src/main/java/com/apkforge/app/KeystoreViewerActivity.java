package com.apkforge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;

import apkforge.core.KeystoreInfo;
import apkforge.core.Signing;

/**
 * Keystore viewer: shows the entries of a .p12/.pfx/.bks keystore (aliases, owner, issuer,
 * validity, key size, SHA-256/SHA-1/MD5 fingerprints), the signing certificate of any APK,
 * and the key APK Forge signs with. Certificates can be copied or exported as .pem.
 *
 * Extras: "apk" = path of an APK to show right away.
 */
public class KeystoreViewerActivity extends Activity {
    private static final int REQ_KEYSTORE = 1, REQ_APK = 2, REQ_EXPORT_PEM = 3, REQ_FIND_APK = 4, REQ_FIND_KS = 5;

    private TextView out;
    private final List<String[]> certs = new ArrayList<>(); // {label, pem}
    private String pendingPem;

    @Override
    protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        setTitle("Keystore viewer");
        LinearLayout l = Ui.vertical(this);
        l.addView(Ui.buttonRow(this,
                "Open keystore…", (Runnable) () -> pick(REQ_KEYSTORE),
                "APK signature…", (Runnable) () -> pick(REQ_APK),
                "Installed app…", (Runnable) this::pickInstalled,
                "My signing key", (Runnable) this::showSigningKey,
                "Find signing key…", (Runnable) this::findKey,
                "Export cert…", (Runnable) this::exportCert,
                "Copy", (Runnable) this::copy,
                "Share", (Runnable) this::share));
        out = new TextView(this);
        out.setTypeface(Typeface.MONOSPACE);
        out.setTextSize(11);
        out.setTextIsSelectable(true);
        out.setText("Open a keystore (.p12 .pfx .bks .keystore) or an APK to see its certificates.\n\n"
                + "JKS files can't be read on Android; convert on a PC:\n"
                + "keytool -importkeystore -srckeystore my.jks -destkeystore my.p12 -deststoretype PKCS12");
        ScrollView sv = new ScrollView(this);
        sv.addView(out);
        l.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(l);

        String apk = getIntent().getStringExtra("apk");
        if (b == null && apk != null) showApk(new File(apk), new File(apk).getName());
    }

    private void pick(int req) {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), req);
    }

    private void show(String header, String body) {
        out.setText(header + "\n\n" + body);
    }

    private void remember(String label, X509Certificate c) {
        try { certs.add(new String[]{label, KeystoreInfo.toPem(c)}); } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------ sources
    private void openKeystore(Uri uri) {
        String name = Ui.displayName(this, uri);
        EditText pw = Ui.input(this, "Password (blank = list without checking)", true);
        new AlertDialog.Builder(this).setTitle(name).setView(pw)
                .setPositiveButton("Open", (x, y) -> background(() -> {
                    File tmp = new File(getCacheDir(), "view.keystore");
                    try {
                        Ui.copyFromUri(this, uri, tmp);
                        KeystoreInfo.Result r = KeystoreInfo.open(tmp, pw.getText().toString().toCharArray());
                        List<String[]> found = new ArrayList<>();
                        for (KeystoreInfo.Entry e : r.entries)
                            for (int i = 0; i < e.chain.size(); i++)
                                found.add(new String[]{e.alias + (e.chain.size() > 1 ? " #" + (i + 1) : ""),
                                        KeystoreInfo.toPem(e.chain.get(i))});
                        String text = KeystoreInfo.describe(r);
                        runOnUiThread(() -> { certs.clear(); certs.addAll(found); show("Keystore: " + name, text); });
                    } finally {
                        tmp.delete();
                    }
                }))
                .setNegativeButton("Cancel", null).show();
    }

    private void showApk(File apk, String name) {
        background(() -> {
            List<X509Certificate> list = KeystoreInfo.apkCertificates(apk);
            StringBuilder sb = new StringBuilder("Signature schemes: " + KeystoreInfo.apkSchemes(apk) + "\n");
            List<String[]> found = new ArrayList<>();
            if (list.isEmpty()) sb.append("\nNo signing certificate found (unsigned APK?).\n");
            for (int i = 0; i < list.size(); i++) {
                sb.append("\n-- Signer ").append(i + 1).append(" --\n").append(KeystoreInfo.describe(list.get(i)));
                found.add(new String[]{"signer " + (i + 1), KeystoreInfo.toPem(list.get(i))});
            }
            String text = sb.toString();
            runOnUiThread(() -> { certs.clear(); certs.addAll(found); show("APK: " + name, text); });
        });
    }

    private void showApkUri(Uri uri) {
        String name = Ui.displayName(this, uri);
        background(() -> {
            File tmp = new File(getCacheDir(), "view.apk");
            Ui.copyFromUri(this, uri, tmp);
            runOnUiThread(() -> showApk(tmp, name));
        });
    }

    @SuppressWarnings("deprecation")
    private void pickInstalled() {
        PackageManager pm = getPackageManager();
        java.util.List<PackageInfo> apps = pm.getInstalledPackages(0);
        java.util.List<String> labels = new java.util.ArrayList<>();
        for (PackageInfo pi : apps) labels.add(pm.getApplicationLabel(pi.applicationInfo) + "\n" + pi.packageName);
        Integer[] order = new Integer[apps.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (x, y) -> labels.get(x).compareToIgnoreCase(labels.get(y)));
        String[] items = new String[order.length];
        for (int i = 0; i < order.length; i++) items[i] = labels.get(order[i]);
        new AlertDialog.Builder(this).setTitle("Installed app signature").setItems(items, (d, w) ->
                showInstalled(apps.get(order[w]).packageName)).show();
    }

    @SuppressWarnings("deprecation")
    private void showInstalled(String pkg) {
        background(() -> {
            PackageManager pm = getPackageManager();
            java.util.List<X509Certificate> list = new java.util.ArrayList<>();
            try {
                Signature[] sigs;
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES);
                    sigs = pi.signingInfo.hasMultipleSigners()
                            ? pi.signingInfo.getApkContentsSigners()
                            : pi.signingInfo.getSigningCertificateHistory();
                } else {
                    sigs = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures;
                }
                java.security.cert.CertificateFactory cf = java.security.cert.CertificateFactory.getInstance("X.509");
                for (Signature sg : sigs)
                    list.add((X509Certificate) cf.generateCertificate(
                            new java.io.ByteArrayInputStream(sg.toByteArray())));
            } catch (Exception e) {
                runOnUiThread(() -> show("Error", e.toString()));
                return;
            }
            StringBuilder sb = new StringBuilder("Package: " + pkg + "\n");
            java.util.List<String[]> found = new java.util.ArrayList<>();
            for (int i = 0; i < list.size(); i++) {
                sb.append("\n-- Signer ").append(i + 1).append(" --\n").append(KeystoreInfo.describe(list.get(i)));
                found.add(new String[]{pkg + " #" + (i + 1), KeystoreInfo.toPem(list.get(i))});
            }
            String text = sb.toString();
            runOnUiThread(() -> { certs.clear(); certs.addAll(found); show("Installed: " + pkg, text); });
        });
    }

    private void share() {
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, out.getText().toString()), "Share signature details"));
    }

    private void showSigningKey() {
        background(() -> {
            Signing.Key k = Keys.get(this);
            StringBuilder sb = new StringBuilder(Keys.usingCustom(this)
                    ? "Source: your imported keystore\n" : "Source: APK Forge key (" + Keys.builtInFile(this).getName() + ")\n");
            sb.append("Alias: ").append(k.alias).append('\n');
            List<String[]> found = new ArrayList<>();
            for (int i = 0; i < k.chain.size(); i++) {
                sb.append("\n-- Certificate ").append(i + 1).append(" --\n").append(KeystoreInfo.describe(k.chain.get(i)));
                found.add(new String[]{k.alias, KeystoreInfo.toPem(k.chain.get(i))});
            }
            String text = sb.toString();
            runOnUiThread(() -> { certs.clear(); certs.addAll(found); show("Signing key used for rebuilds", text); });
        });
    }

    // ------------------------------------------------------------ find signing key
    private File pendingApk;

    private void findKey() {
        new AlertDialog.Builder(this).setTitle("Find signing key")
                .setMessage("Pick an APK, then a keystore file. APK Forge checks whether that keystore "
                        + "(and your own signing key) can sign updates to the app.\n\n"
                        + "The private key itself can't be recovered from an APK.")
                .setPositiveButton("Pick APK", (x, y) -> pick(REQ_FIND_APK))
                .setNegativeButton("Cancel", null).show();
    }

    private void matchAgainstKeystore(Uri ksUri) {
        String name = Ui.displayName(this, ksUri);
        EditText pw = Ui.input(this, "Keystore password (blank to skip)", true);
        new AlertDialog.Builder(this).setTitle("Keystore: " + name).setView(pw)
                .setPositiveButton("Check", (x, y) -> background(() -> {
                    java.util.Set<String> target = KeystoreInfo.apkFingerprints(pendingApk);
                    StringBuilder sb = new StringBuilder("APK: " + pendingApk.getName() + "\n");
                    if (target.isEmpty()) { runOnUiThread(() -> show("Find signing key",
                            "The APK has no readable signing certificate.")); return; }
                    for (String t : target) sb.append("Signer SHA-256: ").append(t).append('\n');
                    sb.append('\n');
                    File tmp = new File(getCacheDir(), "match.keystore");
                    Ui.copyFromUri(this, ksUri, tmp);
                    String hit = null;
                    try {
                        KeystoreInfo.Result r = KeystoreInfo.open(tmp, pw.getText().toString().toCharArray());
                        for (KeystoreInfo.Entry e : r.entries)
                            for (X509Certificate c : e.chain)
                                if (target.contains(KeystoreInfo.sha256(c))) hit = e.alias;
                    } catch (Exception ex) {
                        sb.append("Could not open ").append(name).append(": ").append(ex.getMessage()).append("\n\n");
                    } finally {
                        tmp.delete();
                    }
                    if (hit != null)
                        sb.append("MATCH in ").append(name).append("  (alias: ").append(hit).append(")\n")
                          .append("This keystore signs updates to the app in place.\n");
                    else
                        sb.append("No match in ").append(name).append(".\n");
                    try {
                        Signing.Key mine = Keys.get(this);
                        boolean m = target.contains(KeystoreInfo.sha256(mine.chain.get(0)));
                        sb.append("\nYour APK Forge key: ").append(m ? "MATCHES (you built this APK)" :
                                "different. Rebuilds use it; uninstall the original app once, then updates install in place.");
                    } catch (Exception ignored) {}
                    String text = sb.toString();
                    runOnUiThread(() -> show("Find signing key", text));
                }))
                .setNegativeButton("Cancel", null).show();
    }

    // ------------------------------------------------------------ actions
    private void exportCert() {
        if (certs.isEmpty()) { Toast.makeText(this, "Open a keystore or APK first", Toast.LENGTH_SHORT).show(); return; }
        String[] labels = new String[certs.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = certs.get(i)[0];
        new AlertDialog.Builder(this).setTitle("Export certificate (.pem, public only)").setItems(labels, (d, w) -> {
            pendingPem = certs.get(w)[1];
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/x-pem-file")
                    .putExtra(Intent.EXTRA_TITLE, Ui.safeName(labels[w]) + ".pem"), REQ_EXPORT_PEM);
        }).show();
    }

    private void copy() {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        cm.setPrimaryClip(ClipData.newPlainText("keystore", out.getText()));
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
    }

    interface Job { void run() throws Exception; }

    private void background(Job j) {
        new Thread(() -> {
            try {
                j.run();
            } catch (Exception e) {
                StringBuilder sb = new StringBuilder(e.getMessage() != null ? e.getMessage() : e.toString());
                for (Throwable c = e.getCause(); c != null; c = c.getCause()) sb.append("\n  caused by: ").append(c);
                String msg = sb.toString();
                runOnUiThread(() -> show("Error", msg));
            }
        }).start();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (req == REQ_KEYSTORE) openKeystore(uri);
        else if (req == REQ_APK) showApkUri(uri);
        else if (req == REQ_FIND_APK) {
            background(() -> {
                File tmp = new File(getCacheDir(), "find.apk");
                Ui.copyFromUri(this, uri, tmp);
                pendingApk = tmp;
                runOnUiThread(() -> pick(REQ_FIND_KS));
            });
        }
        else if (req == REQ_FIND_KS) matchAgainstKeystore(uri);
        else if (req == REQ_EXPORT_PEM && pendingPem != null) {
            try (OutputStream o = getContentResolver().openOutputStream(uri, "wt")) {
                o.write(pendingPem.getBytes(StandardCharsets.UTF_8));
                Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Ui.message(this, "Error", e.toString());
            }
        }
    }
}
