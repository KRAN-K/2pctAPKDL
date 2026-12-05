package com.apkforge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import apkforge.core.ApkProject;

/** Runs a long task in the background while showing its log in a dialog. */
final class Work {
    interface Task { void run(ApkProject.Log log) throws Exception; }

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();

    static void run(Activity a, String title, Task task, Runnable onSuccess) {
        TextView tv = new TextView(a);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(12);
        tv.setTextIsSelectable(true);
        int p = Ui.dp(a, 12);
        tv.setPadding(p, p, p, p);
        ScrollView sv = new ScrollView(a);
        sv.addView(tv);
        AlertDialog d = new AlertDialog.Builder(a).setTitle(title).setView(sv)
                .setCancelable(false).setPositiveButton("Close", null).create();
        d.show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);

        ApkProject.Log log = msg -> a.runOnUiThread(() -> {
            tv.append(msg + "\n");
            sv.post(() -> sv.fullScroll(ScrollView.FOCUS_DOWN));
        });

        EXEC.execute(() -> {
            // smali/baksmali report errors on System.out/err: show them in the dialog too.
            PrintStream oldOut = System.out, oldErr = System.err;
            PrintStream fwd = new PrintStream(new LineForwarder(log), true);
            System.setOut(fwd);
            System.setErr(fwd);
            boolean ok = false;
            try {
                task.run(log);
                ok = true;
                log.log("\n✔ Done");
            } catch (Throwable t) {
                log.log("\n✘ ERROR: " + t);
                for (Throwable c = t.getCause(); c != null; c = c.getCause()) log.log("  caused by: " + c);
            } finally {
                fwd.flush();
                System.setOut(oldOut);
                System.setErr(oldErr);
            }
            final boolean success = ok;
            a.runOnUiThread(() -> {
                d.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                if (success && onSuccess != null) {
                    d.setOnDismissListener(x -> onSuccess.run());
                }
            });
        });
    }

    private static final class LineForwarder extends OutputStream {
        private final ApkProject.Log log;
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
        LineForwarder(ApkProject.Log log) { this.log = log; }
        @Override public synchronized void write(int b) {
            if (b == '\n') flush(); else buf.write(b);
        }
        @Override public synchronized void flush() {
            if (buf.size() > 0) { log.log(buf.toString()); buf.reset(); }
        }
    }
}
