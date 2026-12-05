package com.apkforge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Small helpers so the UI can be built in code (no layout XML needed). */
final class Ui {
    private Ui() {}

    // ------------------------------------------------------------ theme
    static final String[] THEME_MODES = {"system", "light", "dark"};

    static String themeMode(Context c) {
        return c.getSharedPreferences("ui", Context.MODE_PRIVATE).getString("theme", "system");
    }

    static void setThemeMode(Context c, String mode) {
        c.getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putString("theme", mode).apply();
    }

    static boolean isDark(Context c) {
        String m = themeMode(c);
        if (m.equals("dark")) return true;
        if (m.equals("light")) return false;
        int night = c.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return night == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    /** Call in every Activity.onCreate BEFORE super.onCreate. */
    static void applyTheme(Activity a) {
        a.setTheme(isDark(a) ? android.R.style.Theme_Material
                : android.R.style.Theme_Material_Light_DarkActionBar);
    }

    static String themeLabel(Context c) {
        String m = themeMode(c);
        return "Theme: " + Character.toUpperCase(m.charAt(0)) + m.substring(1);
    }

    static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static LinearLayout vertical(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = dp(c, 8);
        l.setPadding(p, p, p, p);
        return l;
    }

    /** A horizontally scrollable row of buttons. */
    static View buttonRow(Context c, Object... labelsAndActions) {
        LinearLayout row = new LinearLayout(c);
        for (int i = 0; i < labelsAndActions.length; i += 2) {
            Button b = new Button(c);
            b.setText((String) labelsAndActions[i]);
            b.setAllCaps(false);
            final Runnable r = (Runnable) labelsAndActions[i + 1];
            b.setOnClickListener(v -> r.run());
            row.addView(b);
        }
        HorizontalScrollView h = new HorizontalScrollView(c);
        h.addView(row);
        return h;
    }

    static TextView text(Context c, String s) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextIsSelectable(true);
        t.setPadding(dp(c, 4), dp(c, 4), dp(c, 4), dp(c, 4));
        return t;
    }

    static EditText input(Context c, String hint, boolean password) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(password
                ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                : InputType.TYPE_CLASS_TEXT);
        return e;
    }

    static void message(Activity a, String title, String msg) {
        new AlertDialog.Builder(a).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show();
    }

    static String displayName(Context c, Uri uri) {
        try (Cursor cur = c.getContentResolver().query(uri, null, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                int i = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) return cur.getString(i);
            }
        } catch (Exception ignored) {
        }
        String p = uri.getLastPathSegment();
        return p != null ? p : "app.apk";
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        try (InputStream i = in; OutputStream o = out) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = i.read(buf)) > 0) o.write(buf, 0, n);
        }
    }

    static void copyFromUri(Context c, Uri uri, File dest) throws IOException {
        dest.getParentFile().mkdirs();
        InputStream in = c.getContentResolver().openInputStream(uri);
        if (in == null) throw new IOException("Cannot read " + uri);
        copy(in, new FileOutputStream(dest));
    }

    static void copyToUri(Context c, File src, Uri uri) throws IOException {
        OutputStream out = c.getContentResolver().openOutputStream(uri, "wt");
        if (out == null) throw new IOException("Cannot write " + uri);
        copy(new FileInputStream(src), out);
    }

    static String safeName(String s) {
        String n = s.replaceAll("(?i)\\.apk$", "").replaceAll("[^A-Za-z0-9._-]+", "_");
        return n.isEmpty() ? "app" : n;
    }

    /** True if the file looks like text (no NUL bytes in the first 8 KB). */
    static boolean isText(File f) {
        if (f.length() > 8 * 1024 * 1024) return false;
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[8192];
            int n = in.read(b);
            for (int i = 0; i < n; i++) if (b[i] == 0) return false;
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
