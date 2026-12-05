# APK Forge (Android)

An Android app that decompiles an APK, lets you edit it on the phone, and rebuilds it
signed with one key that stays the same for every build.

## What it does
- **Open APK file** or **Installed app**: decompiles the code (`classes*.dex` → smali) and extracts every other file.
- **Project screen**: browse the files, edit text files (smali, json, txt, html, properties…),
  replace or export binary files, add or delete files, and search all text.
- **Build + sign**: assembles the smali back to dex, rezips with zipalign-style alignment,
  then signs it (v1 + v2 + v3, using apksig).
- **Install / Share / Save APK**.
- **Signing key**: one key, created on first use. You can export it as a backup `.p12`,
  or import your own keystore (`.p12`, `.pfx` or `.bks`) instead.

- **Keystore viewer**: open any `.p12`, `.pfx` or `.bks` keystore and see every alias, owner, issuer,
  validity, key type and size, and SHA-256, SHA-1 and MD5 fingerprints. It can also show the
  certificate an APK is signed with (**Signatures** in a project shows the original APK and your
  last build) and your own signing key. You can copy the details or export a certificate as `.pem`.
- **Dark mode**: the **Theme** button cycles through System, Light and Dark.
- **App icon**: a proper launcher icon (adaptive on Android 8+).

### Certificate inspector (Keystore viewer)
A full signing-certificate inspector, like a standalone KeyStoreViewer:
- **Installed app…**: inspect the signing certificate of any installed app (no decompiling).
- **APK signature…**: open an APK file and view its signers.
- **Open keystore…**: read a `.p12`, `.pfx` or `.bks` keystore.
- Shows **MD5, SHA-1 and SHA-256** fingerprints, validity, and **public-key** info (RSA modulus and exponent).
- **Copy** or **Share** the details, or **export** a certificate as `.pem`.
- **Find signing key…**: pick an APK and a keystore; it reports whether that keystore (or your own key)
  can sign updates to the app. (A private key cannot be recovered from an APK — fingerprints only identify
  a certificate; a matching signature alone does not prove an app is safe.)

### The key
The original developer's private key can't be taken out of an APK.
- With the original keystore (your own app): import it, and rebuilds update the original in place.
- Without it: uninstall the original app once. From then on, every rebuild installs as an
  update, because each one is signed with the same APK Forge key.
- **Export a key backup.** Uninstalling APK Forge deletes its key. You can restore it
  with Import keystore and the password shown when you export.
  The exported `.p12` also works with the desktop tool: `apkforge.py build DIR --keystore apkforge-key.p12`.

### Limits
- Compiled resources (`AndroidManifest.xml`, `res/**/*.xml`, `resources.arsc`) stay compiled.
  You can replace them but not edit them as text. For manifest and layout edits, use the
  desktop apkforge tool (it uses apktool), then sign with the same exported key.
- Split APKs (app bundles from the Play Store) only get their base APK decompiled.

## Build it
**GitHub (no setup):** push this folder to a GitHub repository. The *Build APK Forge* workflow
runs automatically. Download the APK from the run's **Artifacts** section.

**Android Studio:** open this folder, then use *Build → Build APK(s)*.

**Command line** (needs the Android SDK and JDK 17): `./gradlew assembleRelease`.
The output is `app/build/outputs/apk/release/app-release.apk`.

## Code layout
- `core/`: pure-Java engine, also usable on a PC: `ApkProject` (decompile/build) and `Signing` (keys, apksig).
- `app/`: Android UI (`MainActivity`, `ProjectActivity`, `EditorActivity`, `Keys`, `Work`).
