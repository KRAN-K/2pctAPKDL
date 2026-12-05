package com.apkforge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.EditText;
import android.widget.Toast;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Plain-text editor for smali, xml, json, txt ... files. */
public class EditorActivity extends Activity {
    private File file;
    private EditText et;
    private boolean dirty;
    private String lastFind = "";

    @Override
    protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        file = new File(getIntent().getStringExtra("path"));
        setTitle(file.getName());
        et = new EditText(this);
        et.setTypeface(Typeface.MONOSPACE);
        et.setTextSize(12);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setHorizontallyScrolling(true);
        et.setVerticalScrollBarEnabled(true);
        et.setBackground(null);
        setContentView(et);
        try {
            et.setText(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        } catch (Exception e) {
            Ui.message(this, "Cannot open", e.toString());
        }
        et.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int c, int d) {}
            public void onTextChanged(CharSequence s, int a, int c, int d) {}
            public void afterTextChanged(Editable s) { dirty = true; }
        });
        int line = getIntent().getIntExtra("line", 0);
        if (line > 0) et.post(() -> goToLine(line));
    }

    private void goToLine(int line) {
        String t = et.getText().toString();
        int off = 0;
        for (int i = 1; i < line && off >= 0; i++) {
            off = t.indexOf('\n', off);
            if (off >= 0) off++;
        }
        if (off < 0) off = t.length();
        et.requestFocus();
        et.setSelection(off);
        et.bringPointIntoView(off);
    }

    private boolean save() {
        try {
            Files.write(file.toPath(), et.getText().toString().getBytes(StandardCharsets.UTF_8));
            dirty = false;
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
            return true;
        } catch (Exception e) {
            Ui.message(this, "Save failed", e.toString());
            return false;
        }
    }

    private void find() {
        EditText q = Ui.input(this, "Find", false);
        q.setText(lastFind);
        new AlertDialog.Builder(this).setView(q).setPositiveButton("Next", (x, y) -> {
            lastFind = q.getText().toString();
            findNext();
        }).show();
    }

    private void findNext() {
        if (lastFind.isEmpty()) return;
        String t = et.getText().toString().toLowerCase();
        String n = lastFind.toLowerCase();
        int at = t.indexOf(n, et.getSelectionEnd());
        if (at < 0) at = t.indexOf(n); // wrap around
        if (at < 0) { Toast.makeText(this, "Not found", Toast.LENGTH_SHORT).show(); return; }
        et.requestFocus();
        et.setSelection(at, at + n.length());
        et.bringPointIntoView(at);
    }

    private void askLine() {
        EditText q = Ui.input(this, "Line number", false);
        q.setInputType(InputType.TYPE_CLASS_NUMBER);
        new AlertDialog.Builder(this).setView(q).setPositiveButton("Go", (x, y) -> {
            try { goToLine(Integer.parseInt(q.getText().toString())); } catch (NumberFormatException ignored) {}
        }).show();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu m) {
        m.add(0, 1, 0, "Save").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        m.add(0, 2, 0, "Find").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        m.add(0, 3, 0, "Find next");
        m.add(0, 4, 0, "Go to line");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        switch (item.getItemId()) {
            case 1: save(); return true;
            case 2: find(); return true;
            case 3: findNext(); return true;
            case 4: askLine(); return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public void onBackPressed() {
        if (!dirty) { super.onBackPressed(); return; }
        new AlertDialog.Builder(this).setTitle("Save changes?")
                .setPositiveButton("Save", (x, y) -> { if (save()) finish(); })
                .setNegativeButton("Discard", (x, y) -> finish())
                .setNeutralButton("Cancel", null).show();
    }
}
