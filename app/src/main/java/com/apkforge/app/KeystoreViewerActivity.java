package com.apkforge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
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
    private static final int REQ_KEYSTORE = 1, REQ_APK = 2, REQ_EXPORT_PEM = 3;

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
                "My signing key", (Runnable) this::showSigningKey,
                "Export cert…", (Runnable) this::exportCert,
                "Copy", (Runnable) this::copy));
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
