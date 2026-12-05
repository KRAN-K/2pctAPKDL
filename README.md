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

## About "same key"
The original developer's private key can't be extracted from an APK.
- You have the original keystore: `build MyApp --keystore my.jks`, and the rebuild installs over the original.
- You don't: apkforge signs every rebuild with your one personal key. Uninstall the original once. After that, every rebuild installs as an update and keeps the app's data.
