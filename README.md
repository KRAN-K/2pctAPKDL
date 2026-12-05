# apkforge

Decompile an APK, edit it, rebuild it, and sign every build with the same key.

## Requirements
- Python 3.8+ and Java (JDK 11+), on Windows, macOS or Linux.

## Windows .exe
1. Install Python 3 from python.org (tick "Add python.exe to PATH") and Java (for example Adoptium Temurin JDK 17).
2. Double-click `build_exe.bat`. It creates `dist\apkforge.exe`.
3. Double-click `apkforge.exe` to open the window: **Download tools**, then **Decompile APK**, edit the files, then **Build + sign folder**.
   It also works from a command prompt: `apkforge.exe decompile MyApp.apk`.

The tools download next to the .exe, into `tools\`. Your key is saved in `%USERPROFILE%\.apkforge`.

Or push this folder to GitHub: `.github/workflows/build-exe.yml` builds the .exe for you (look under Actions, then Artifacts).

## First run (Python)
    python apkforge.py setup      # downloads apktool + uber-apk-signer into ./tools
    python apkforge.py keygen     # creates your key in ~/.apkforge (BACK THIS UP)

On Windows, use `apkforge.bat` the same way, for example `apkforge setup`.

## Workflow
    python apkforge.py decompile MyApp.apk        # -> MyApp/ (smali, res, manifest)
    # edit files in MyApp/
    python apkforge.py build MyApp -o MyApp-mod.apk
    python apkforge.py info MyApp-mod.apk         # shows the signer fingerprint

## Keystore viewer
In the window, the **Keystore viewer** row has **Open keystore**, **My signing key** and
**Export certificate (.pem)**. From the command line:

    python apkforge.py keystore my.jks --storepass PASSWORD     # list every entry, with full details
    python apkforge.py keystore my.p12 --storepass PW --export-pem cert.pem [--alias NAME]
    python apkforge.py certs MyApp-mod.apk                       # who signed an APK

The viewer reads JKS, PKCS12 (.p12/.pfx) and JCEKS. It shows aliases, owner, issuer, validity,
key type and size, and SHA-256, SHA-1 and MD5 fingerprints.

## Certificate inspector
- `apkforge.py keystore FILE --storepass PW` — list every entry with MD5/SHA-1/SHA-256 and RSA modulus/exponent.
- `apkforge.py certs APK` — show who signed an APK.
- `apkforge.py findkey APK --search DIR` — scan a folder of your keystores for the one that signed APK.
- `apkforge.py framework APK` — install a framework APK so apktool can decode system apps.
In the window these are the **Keystore viewer** row: Open keystore, My signing key, Find signing key, Export certificate.
Fingerprints identify a signing certificate; they are not APK checksums, and a matching signature alone does not prove an app is safe.

## Android system keystore (advanced, optional)
`apkforge.py androidkeystore MASTERKEY BLOB PIN` builds and runs
[nelenkov/keystore-decryptor](https://github.com/nelenkov/keystore-decryptor) to decrypt a key
blob from **your own rooted device's** AndroidKeyStore (`/data/misc/keystore`), given the
`.masterkey` file and the device PIN. Only software blobs (Android 6, default key) can be
decrypted; hardware-backed keys cannot.

This is a forensics/research feature for your own device. It is **not** an APK signing key and
does not help re-sign APKs — those keys live in `.jks`/`.p12` files and cannot be pulled from an APK.

## App icon
The window and the built `apkforge.exe` use a bundled icon (`apkforge.ico`).

## Dark mode
The **Theme** button (top right) cycles through System, Light and Dark. System follows the
Windows app-mode setting. Your choice is saved in `~/.apkforge/ui.json`.

## About "same key"
The original developer's private key can't be extracted from an APK.
- You have the original keystore: `build MyApp --keystore my.jks`, and the rebuild installs over the original.
- You don't: apkforge signs every rebuild with your one personal key. Uninstall the original once. After that, every rebuild installs as an update and keeps the app's data.
