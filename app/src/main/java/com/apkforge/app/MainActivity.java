package com.apkforge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import apkforge.core.ApkProject;
import apkforge.core.Signing;

public class MainActivity extends Activity {
    private static final int REQ_OPEN_APK = 1, REQ_EXPORT_KEY = 2, REQ_IMPORT_KEY = 3, REQ_IMPORT_ZIP = 4;

    private final List<File> projects = new ArrayList<>();
    private ArrayAdapter<String> adapter;
    private TextView keyInfo;

    static File projectsDir(Activity a) {
        File d = new File(a.getExternalFilesDir(null), "projects");
        d.mkdirs();
        return d;
    }

    @Override
    protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        LinearLayout root = Ui.vertical(this);
        TextView welcome = Ui.text(this, "\uD83D\uDC4B Welcome to APK Forge\n\n"
                + "Take an app apart, change it, and build it back \u2014 signed with one key that stays the "
                + "same every time, so your edits install as updates.\n\n"
                + "Start below: open an APK or pick an installed app.");
        welcome.setTextSize(15);
        root.addView(welcome);
        root.addView(Ui.buttonRow(this,
                "Open APK file", (Runnable) this::openApk,
                "Installed app", (Runnable) this::pickInstalled,
                "Import edited .zip", (Runnable) this::importZip,
                "Signing key", (Runnable) this::keyDialog,
                "Keystore viewer", (Runnable) () -> startActivity(new Intent(this, KeystoreViewerActivity.class)),
                "Helper tools", (Runnable) this::showTools,
                Ui.themeLabel(this), (Runnable) this::cycleTheme));
        keyInfo = Ui.text(this, "");
        root.addView(keyInfo);
        TextView h = Ui.text(this, "Your projects  (tap to open · long-press to delete)");
        h.setTextSize(16);
        root.addView(h);

        ListView list = new ListView(this);
        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<>());
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> { if (pos < projects.size()) openProject(projects.get(pos)); });
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            if (pos >= projects.size()) return true;
            File d = projects.get(pos);
            new AlertDialog.Builder(this).setTitle("Delete project?").setMessage(d.getName())
                    .setPositiveButton("Delete", (x, y) -> { ApkProject.deleteTree(d); refresh(); })
                    .setNegativeButton("Cancel", null).show();
            return true;
        });
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);

        Intent in = getIntent();
        if (b == null && in != null && Intent.ACTION_VIEW.equals(in.getAction()) && in.getData() != null) {
            decompileUri(in.getData());
        } else if (b == null) {
            maybeWelcome();
        }
    }

    /** Friendly one-time intro with the basic steps. */
    private void maybeWelcome() {
        android.content.SharedPreferences p = getSharedPreferences("ui", MODE_PRIVATE);
        if (p.getBoolean("welcomed", false)) return;
        p.edit().putBoolean("welcomed", true).apply();
        new AlertDialog.Builder(this)
                .setTitle("Welcome to APK Forge \uD83D\uDC4B")
                .setMessage("Here's the idea in four steps:\n\n"
                        + "1.  Open an APK, or pick an installed app.\n"
                        + "2.  Browse and edit its files (code, text, images).\n"
                        + "3.  Tap Build + sign to make your new APK.\n"
                        + "4.  Install it.\n\n"
                        + "APK Forge creates one signing key for you automatically. Tip: open "
                        + "Signing key \u2192 Export backup and keep it safe, so you never lose it.\n\n"
                        + "Please only modify apps you own or are allowed to.")
                .setPositiveButton("Let's go", null)
                .setNeutralButton("Set up my key", (d, w) -> keyDialog())
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        updateKeyInfo();
    }

    private void refresh() {
        projects.clear();
        adapter.clear();
        File[] dirs = projectsDir(this).listFiles(f -> new File(f, ApkProject.ORIGINAL).isFile());
        if (dirs != null) {
            Arrays.sort(dirs, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
            for (File d : dirs) {
                projects.add(d);
                adapter.add(d.getName());
            }
        }
        if (projects.isEmpty())
            adapter.add("No projects yet — tap “Open APK file” or “Installed app” above to begin.");
    }

    private void updateKeyInfo() {
        new Thread(() -> {
            String s;
            try {
                Signing.Key k = Keys.get(this);
                s = "Key: " + (Keys.usingCustom(this) ? "your keystore (" + k.alias + ")" : "APK Forge key")
                        + "\nSHA-256 " + k.sha256().substring(0, 23) + "…";
            } catch (Exception e) {
                s = "Key error: " + e.getMessage();
            }
            final String t = s;
            runOnUiThread(() -> keyInfo.setText(t));
        }).start();
    }

    private void showTools() {
        StringBuilder sb = new StringBuilder();
        try (java.io.BufferedReader r = new java.io.BufferedReader(
                new java.io.InputStreamReader(getAssets().open("RESOURCES.md")))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
        } catch (Exception e) {
            sb.append("Could not load resources: ").append(e);
        }
        android.widget.TextView tv = Ui.text(this, sb.toString());
        tv.setTextSize(12);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        int pad = Ui.dp(this, 12);
        sv.setPadding(pad, pad, pad, pad);
        sv.addView(tv);
        new AlertDialog.Builder(this).setTitle("Helper tools for breaking down APKs")
                .setView(sv).setPositiveButton("Close", null).show();
    }

    /** System -> Light -> Dark -> System. */
    private void cycleTheme() {
        String cur = Ui.themeMode(this);
        String next = cur.equals("system") ? "light" : cur.equals("light") ? "dark" : "system";
        Ui.setThemeMode(this, next);
        recreate();
    }

    private void openProject(File dir) {
        startActivity(new Intent(this, ProjectActivity.class).putExtra("dir", dir.getAbsolutePath()));
    }

    private File newProjectDir(String name) {
        String base = Ui.safeName(name);
        File d = new File(projectsDir(this), base);
        for (int i = 2; d.exists(); i++) d = new File(projectsDir(this), base + "-" + i);
        return d;
    }

    // ------------------------------------------------------------ open APK
    private void openApk() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        startActivityForResult(i, REQ_OPEN_APK);
    }

    private void decompileUri(Uri uri) {
        String name = Ui.displayName(this, uri);
        File dir = newProjectDir(name);
        File tmp = new File(getCacheDir(), "input.apk");
        Work.run(this, "Decompiling " + name, log -> {
            log.log("Copying " + name + "...");
            Ui.copyFromUri(this, uri, tmp);
            try {
                ApkProject.decompile(tmp, dir, log);
            } finally {
                tmp.delete();
            }
        }, () -> { refresh(); openProject(dir); });
    }

    /** Import an edited project zip (from an AI / another machine) and open it, ready to build. */
    private void importZip() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        startActivityForResult(i, REQ_IMPORT_ZIP);
    }

    private void importZipUri(Uri uri) {
        String name = Ui.displayName(this, uri);
        File dir = newProjectDir(name.replaceAll("(?i)\\.zip$", "") + "-edited");
        Work.run(this, "Importing " + name, log -> {
            try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new java.io.IOException("Cannot read " + name);
                apkforge.core.ApkProject.importZip(in, dir, log);
            }
        }, () -> { refresh(); openProject(dir); });
    }

    private void pickInstalled() {
        PackageManager pm = getPackageManager();
        List<ApplicationInfo> apps = new ArrayList<>();
        for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
            if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0 && !ai.packageName.equals(getPackageName())) apps.add(ai);
        }
        List<String> labels = new ArrayList<>();
        for (ApplicationInfo ai : apps) labels.add(pm.getApplicationLabel(ai) + "\n" + ai.packageName);
        Integer[] order = new Integer[apps.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        Arrays.sort(order, (x, y) -> labels.get(x).compareToIgnoreCase(labels.get(y)));
        String[] items = new String[order.length];
        for (int i = 0; i < order.length; i++) items[i] = labels.get(order[i]);

        new AlertDialog.Builder(this).setTitle("Pick an installed app").setItems(items, (d, which) -> {
            ApplicationInfo ai = apps.get(order[which]);
            String label = pm.getApplicationLabel(ai).toString();
            Runnable go = () -> {
                File dir = newProjectDir(label);
                Work.run(this, "Decompiling " + label, log ->
                        ApkProject.decompile(new File(ai.sourceDir), dir, log),
                        () -> { refresh(); openProject(dir); });
            };
            if (ai.splitSourceDirs != null && ai.splitSourceDirs.length > 0) {
                new AlertDialog.Builder(this).setTitle("Split app")
                        .setMessage(label + " is installed as " + (ai.splitSourceDirs.length + 1)
                                + " APK parts. Only the base APK is decompiled; the rebuilt base alone "
                                + "may not install or run. Continue?")
                        .setPositiveButton("Continue", (x, y) -> go.run())
                        .setNegativeButton("Cancel", null).show();
            } else {
                go.run();
            }
        }).show();
    }

    // ------------------------------------------------------------ key
    private void keyDialog() {
        boolean custom = Keys.usingCustom(this);
        String msg = custom
                ? "Rebuilds are signed with YOUR imported keystore."
                : "Rebuilds are signed with the APK Forge key, created on this phone.\n\n"
                + "Export a backup! If APK Forge is uninstalled the key is gone and your "
                + "modded apps can no longer be updated in place.";
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("Signing key").setMessage(msg + "\n\n"
                        + "To sign with the original app's key you need the original keystore "
                        + "(.p12 / .pfx / .bks). It cannot be extracted from an APK.")
                .setNeutralButton("Import keystore…", (x, y) -> {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                    startActivityForResult(i, REQ_IMPORT_KEY);
                });
        if (custom) {
            b.setPositiveButton("Use APK Forge key", (x, y) -> { Keys.useBuiltIn(this); updateKeyInfo(); });
        } else {
            b.setPositiveButton("Export backup…", (x, y) -> {
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/x-pkcs12").putExtra(Intent.EXTRA_TITLE, "apkforge-key.p12");
                startActivityForResult(i, REQ_EXPORT_KEY);
            });
        }
        b.setNegativeButton("Close", null).show();
    }

    private void importKeystore(Uri uri) {
        LinearLayout l = Ui.vertical(this);
        EditText pass = Ui.input(this, "Keystore password", true);
        EditText alias = Ui.input(this, "Key alias (blank = only key)", false);
        EditText keyPass = Ui.input(this, "Key password (blank = same)", true);
        l.addView(pass);
        l.addView(alias);
        l.addView(keyPass);
        new AlertDialog.Builder(this).setTitle(Ui.displayName(this, uri)).setView(l)
                .setPositiveButton("Use this key", (x, y) -> Work.run(this, "Importing keystore", log -> {
                    File dest = Keys.customFile(this);
                    Ui.copyFromUri(this, uri, dest);
                    Signing.Key k = Keys.useCustom(this, dest, pass.getText().toString(),
                            alias.getText().toString().trim(), keyPass.getText().toString());
                    log.log("Using key '" + k.alias + "'\n" + k.subject() + "\nSHA-256 " + k.sha256());
                }, this::updateKeyInfo))
                .setNegativeButton("Cancel", null).show();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (req == REQ_OPEN_APK) {
            decompileUri(uri);
        } else if (req == REQ_IMPORT_KEY) {
            importKeystore(uri);
        } else if (req == REQ_IMPORT_ZIP) {
            importZipUri(uri);
        } else if (req == REQ_EXPORT_KEY) {
            Work.run(this, "Exporting key", log -> {
                Keys.get(this); // make sure it exists
                Ui.copyToUri(this, Keys.builtInFile(this), uri);
                log.log("Saved. Keystore password (write it down):\n\n    " + Keys.builtInPassword(this)
                        + "\n\nAlias: " + Keys.ALIAS
                        + "\n\nTo restore: Signing key → Import keystore… and enter this password."
                        + "\nThe desktop apkforge tool can use it too (--keystore).");
            }, null);
        }
    }
}
