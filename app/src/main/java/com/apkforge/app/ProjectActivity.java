package com.apkforge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.core.content.FileProvider;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import apkforge.core.ApkProject;
import apkforge.core.Signing;

public class ProjectActivity extends Activity {
    private static final int REQ_REPLACE = 1, REQ_ADD = 2, REQ_EXPORT_FILE = 3, REQ_SAVE_APK = 4, REQ_EXPORT_ZIP = 5;

    private ApkProject project;
    private File root, cur, pending;
    private final List<File> entries = new ArrayList<>();
    private ArrayAdapter<String> adapter;
    private TextView pathView, info;

    @Override
    protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        try {
            project = ApkProject.open(new File(getIntent().getStringExtra("dir")));
        } catch (Exception e) {
            Ui.message(this, "Error", e.toString());
            finish();
            return;
        }
        root = project.dir;
        cur = root;
        setTitle(root.getName());

        LinearLayout l = Ui.vertical(this);
        l.addView(Ui.buttonRow(this,
                "Build + sign", (Runnable) this::build,
                "Export .zip (for AI)", (Runnable) this::exportZip,
                "Install", (Runnable) this::install,
                "Share APK", (Runnable) this::share,
                "Save APK…", (Runnable) this::saveApk,
                "Search", (Runnable) this::search,
                "Signatures", (Runnable) this::signatures,
                "Add file here…", (Runnable) () -> pick(REQ_ADD, null)));
        info = Ui.text(this, "");
        l.addView(info);
        pathView = Ui.text(this, "");
        pathView.setTextSize(15);
        l.addView(pathView);

        ListView list = new ListView(this);
        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<>());
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> tap(entries.get(pos)));
        list.setOnItemLongClickListener((p, v, pos, id) -> { fileMenu(entries.get(pos)); return true; });
        l.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(l);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    File outputApk() {
        File d = new File(getExternalFilesDir(null), "output");
        d.mkdirs();
        return new File(d, root.getName() + "-mod.apk");
    }

    private void refresh() {
        String orig = project.get("originalSigner");
        File out = outputApk();
        info.setText("Original signer: " + (orig == null ? "unsigned/unknown" : orig.substring(0, 23) + "…")
                + (out.exists() ? "\nLast build: " + out.getName() + " (" + out.length() / 1024 + " KB)" : "\nNot built yet"));
        pathView.setText("/" + rel(cur));
        entries.clear();
        adapter.clear();
        if (!cur.equals(root)) {
            entries.add(cur.getParentFile());
            adapter.add("⬆  ..");
        }
        File[] kids = cur.listFiles();
        if (kids != null) {
            Arrays.sort(kids, (x, y) -> x.isDirectory() != y.isDirectory()
                    ? (x.isDirectory() ? -1 : 1) : x.getName().compareToIgnoreCase(y.getName()));
            for (File k : kids) {
                if (cur.equals(root) && (k.getName().equals(ApkProject.ORIGINAL) || k.getName().equals(ApkProject.META)))
                    continue;
                entries.add(k);
                adapter.add(k.isDirectory() ? "📁  " + k.getName() : "      " + k.getName() + "  (" + size(k.length()) + ")");
            }
        }
    }

    private String rel(File f) {
        String r = root.toURI().relativize(f.toURI()).getPath();
        return r;
    }

    private static String size(long n) {
        return n < 1024 ? n + " B" : n < 1 << 20 ? n / 1024 + " KB" : String.format("%.1f MB", n / 1048576.0);
    }

    @Override
    public void onBackPressed() {
        if (!cur.equals(root)) { cur = cur.getParentFile(); refresh(); }
        else super.onBackPressed();
    }

    private void tap(File f) {
        if (f.isDirectory()) { cur = f; refresh(); return; }
        if (Ui.isText(f)) openEditor(f, 0);
        else fileMenu(f);
    }

    private void openEditor(File f, int line) {
        startActivity(new Intent(this, EditorActivity.class)
                .putExtra("path", f.getAbsolutePath()).putExtra("line", line));
    }

    private void fileMenu(File f) {
        if (f.equals(cur.getParentFile())) return;
        String note = Ui.isText(f) ? "" : "\n\nBinary file. Compiled XML (AndroidManifest.xml, res/*.xml) "
                + "and resources.arsc can only be replaced, not edited as text.";
        String[] items = f.isDirectory() ? new String[]{"Delete folder"}
                : new String[]{"Edit as text", "Replace with…", "Export…", "Delete"};
        new AlertDialog.Builder(this).setTitle(f.getName() + (f.isDirectory() ? "" : note.isEmpty() ? "" : " (binary)"))
                .setItems(items, (d, w) -> {
                    String it = items[w];
                    if (it.startsWith("Edit")) openEditor(f, 0);
                    else if (it.startsWith("Replace")) pick(REQ_REPLACE, f);
                    else if (it.startsWith("Export")) {
                        pending = f;
                        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                                .putExtra(Intent.EXTRA_TITLE, f.getName()), REQ_EXPORT_FILE);
                    } else {
                        new AlertDialog.Builder(this).setTitle("Delete " + f.getName() + "?")
                                .setMessage("It will be left out of the rebuilt APK.")
                                .setPositiveButton("Delete", (x, y) -> { ApkProject.deleteTree(f); refresh(); })
                                .setNegativeButton("Cancel", null).show();
                    }
                }).show();
    }

    private void pick(int req, File target) {
        pending = target;
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), req);
    }

    /** Save the whole project as a zip so an AI / another machine can edit it, then re-import. */
    private void exportZip() {
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip").putExtra(Intent.EXTRA_TITLE, root.getName() + "-project.zip"), REQ_EXPORT_ZIP);
    }

    // ------------------------------------------------------------ build / install
    private void build() {
        File out = outputApk();
        Work.run(this, "Build + sign", log -> {
            File unsigned = new File(getCacheDir(), "unsigned.apk");
            try {
                project.build(unsigned, log);
                log.log("Signing...");
                Signing.Key key = Keys.get(this);
                File tmp = new File(out.getPath() + ".tmp");
                Signing.sign(unsigned, tmp, key);
                if (!tmp.renameTo(out)) throw new Exception("Cannot write " + out);
            } finally {
                unsigned.delete();
            }
            String signer = Signing.signerSha256(out);
            log.log("Signed: " + out.getName() + "\nSHA-256 " + signer);
            String orig = project.get("originalSigner");
            if (orig != null && !orig.equals(signer)) {
                log.log("\nNote: different key than the original app. Uninstall the original ONCE; "
                        + "after that every rebuild installs as an update.");
            } else if (orig != null) {
                log.log("\nSame key as the original: installs as an update.");
            }
        }, this::refresh);
    }

    private Uri outputUri() {
        File out = outputApk();
        if (!out.exists()) { Ui.message(this, "Not built", "Tap “Build + sign” first."); return null; }
        return FileProvider.getUriForFile(this, getPackageName() + ".files", out);
    }

    private void install() {
        Uri uri = outputUri();
        if (uri == null) return;
        if (!getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(this).setTitle("Allow installs")
                    .setMessage("Allow APK Forge to install apps, then tap Install again.")
                    .setPositiveButton("Open settings", (x, y) -> startActivity(new Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()))))
                    .setNegativeButton("Cancel", null).show();
            return;
        }
        startActivity(new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
    }

    private void share() {
        Uri uri = outputUri();
        if (uri == null) return;
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND)
                .setType("application/vnd.android.package-archive")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share APK"));
    }

    private void saveApk() {
        if (outputUri() == null) return;
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/vnd.android.package-archive")
                .putExtra(Intent.EXTRA_TITLE, outputApk().getName()), REQ_SAVE_APK);
    }

    /** Opens the keystore viewer on the original APK or the last build. */
    private void signatures() {
        File out = outputApk();
        File orig = new File(root, ApkProject.ORIGINAL);
        if (!out.exists()) { viewApk(orig); return; }
        new AlertDialog.Builder(this).setTitle("Show signature of")
                .setItems(new String[]{"Original APK", "Last build (" + out.getName() + ")"},
                        (d, w) -> viewApk(w == 0 ? orig : out)).show();
    }

    private void viewApk(File apk) {
        startActivity(new Intent(this, KeystoreViewerActivity.class).putExtra("apk", apk.getAbsolutePath()));
    }

    // ------------------------------------------------------------ search
    private void search() {
        EditText q = Ui.input(this, "Text to find (e.g. a string or method name)", false);
        new AlertDialog.Builder(this).setTitle("Search all text files").setView(q)
                .setPositiveButton("Search", (x, y) -> runSearch(q.getText().toString()))
                .setNegativeButton("Cancel", null).show();
    }

    private void runSearch(String needle) {
        if (needle.isEmpty()) return;
        List<String> labels = new ArrayList<>();
        List<File> files = new ArrayList<>();
        List<Integer> lines = new ArrayList<>();
        Work.run(this, "Searching “" + needle + "”", log -> {
            String lower = needle.toLowerCase();
            for (File f : ApkProject.listFiles(root)) {
                if (labels.size() >= 500) { log.log("(stopped at 500 matches)"); break; }
                String n = f.getName();
                if (n.equals(ApkProject.ORIGINAL) || n.equals(ApkProject.META) || !Ui.isText(f)) continue;
                try (BufferedReader r = new BufferedReader(new FileReader(f))) {
                    String line;
                    int no = 0;
                    while ((line = r.readLine()) != null) {
                        no++;
                        if (line.toLowerCase().contains(lower)) {
                            labels.add(rel(f) + ":" + no + "\n" + line.trim());
                            files.add(f);
                            lines.add(no);
                        }
                    }
                }
            }
            log.log(labels.size() + " matches. Close to see them.");
        }, () -> {
            if (labels.isEmpty()) return;
            new AlertDialog.Builder(this).setTitle(labels.size() + " matches")
                    .setItems(labels.toArray(new String[0]), (d, w) -> openEditor(files.get(w), lines.get(w)))
                    .show();
        });
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            switch (req) {
                case REQ_REPLACE:
                    Ui.copyFromUri(this, uri, pending);
                    break;
                case REQ_ADD:
                    // At the top level, new files go into files/ (the APK contents).
                    File dir = cur.equals(root) ? new File(root, ApkProject.FILES) : cur;
                    Ui.copyFromUri(this, uri, new File(dir, Ui.displayName(this, uri)));
                    break;
                case REQ_EXPORT_FILE:
                    Ui.copyToUri(this, pending, uri);
                    break;
                case REQ_SAVE_APK:
                    Ui.copyToUri(this, outputApk(), uri);
                    break;
                case REQ_EXPORT_ZIP: {
                    java.io.OutputStream os = getContentResolver().openOutputStream(uri, "wt");
                    if (os == null) throw new Exception("Cannot write zip");
                    project.exportZip(os, m -> {});
                    Ui.message(this, "Exported", "Project saved as a .zip.\n\nEdit the files inside it "
                            + "(or have an AI edit them), zip the same folder, then use "
                            + "\u201cImport edited .zip\u201d on the home screen to rebuild.");
                    break;
                }
            }
            refresh();
        } catch (Exception e) {
            Ui.message(this, "Error", e.toString());
        }
    }
}
