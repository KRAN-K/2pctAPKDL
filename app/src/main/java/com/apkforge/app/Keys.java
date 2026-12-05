package com.apkforge.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.security.SecureRandom;

import apkforge.core.Signing;

/**
 * The ONE key every rebuild is signed with.
 * Default: a key APK Forge creates on first use (export a backup from the key screen!).
 * Optional: your own keystore (e.g. the original app's .p12) imported from the key screen.
 */
final class Keys {
    private Keys() {}

    static final String ALIAS = "apkforge";

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("keys", Context.MODE_PRIVATE);
    }

    static File builtInFile(Context c) { return new File(c.getFilesDir(), "apkforge-key.p12"); }
    static File customFile(Context c) { return new File(c.getFilesDir(), "custom-keystore"); }

    static boolean usingCustom(Context c) {
        return prefs(c).getBoolean("custom", false) && customFile(c).exists();
    }

    /** Password of the built-in key (shown to the user when they export a backup). */
    static synchronized String builtInPassword(Context c) {
        SharedPreferences p = prefs(c);
        String pw = p.getString("pw", null);
        if (pw == null) {
            String chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
            SecureRandom r = new SecureRandom();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16; i++) sb.append(chars.charAt(r.nextInt(chars.length())));
            pw = sb.toString();
            p.edit().putString("pw", pw).apply();
        }
        return pw;
    }

    /** Loads the active key, creating the built-in one on first use. Call off the UI thread. */
    static synchronized Signing.Key get(Context c) throws Exception {
        SharedPreferences p = prefs(c);
        if (usingCustom(c)) {
            String kp = p.getString("customKeyPass", "");
            return Signing.load(customFile(c), p.getString("customPass", "").toCharArray(),
                    p.getString("customAlias", ""), kp.isEmpty() ? null : kp.toCharArray());
        }
        File f = builtInFile(c);
        char[] pw = builtInPassword(c).toCharArray();
        if (!f.exists()) return Signing.createKeystore(f, pw, ALIAS, "APK Forge");
        return Signing.load(f, pw, ALIAS, null);
    }

    /** Tries the given keystore and, if it opens, makes it the active key. */
    static Signing.Key useCustom(Context c, File ks, String pass, String alias, String keyPass) throws Exception {
        Signing.Key k = Signing.load(ks, pass.toCharArray(), alias,
                keyPass.isEmpty() ? null : keyPass.toCharArray());
        prefs(c).edit().putBoolean("custom", true).putString("customPass", pass)
                .putString("customAlias", k.alias).putString("customKeyPass", keyPass).apply();
        return k;
    }

    static void useBuiltIn(Context c) {
        prefs(c).edit().putBoolean("custom", false).apply();
    }
}
