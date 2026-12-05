#!/usr/bin/env python3
"""
apkforge - decompile, edit, rebuild and re-sign APKs with ONE consistent key.

Why the key matters
-------------------
Android only installs an update over an existing app if both are signed with
the same certificate. You cannot extract the original developer's private key
from an APK. So:

  * If you HAVE the original keystore (your own app), pass it with --keystore
    and rebuilt APKs install over the original.
  * Otherwise apkforge creates ONE personal keystore (~/.apkforge/) and signs
    every rebuild with it. The first time, uninstall the original app; after
    that, every edit you rebuild installs over your previous build, with data
    kept.

Commands
--------
  setup                      download apktool + uber-apk-signer into ./tools
  keygen                     create your personal keystore (done automatically)
  decompile APK [-o DIR]     decode APK to an editable folder (smali, res, xml)
  export DIR [-o ZIP]        zip a project folder so an AI can edit it
  import ZIP [-o DIR]        unzip an edited project, ready to build
  build DIR [-o OUT.apk]     rebuild folder -> zipalign -> sign -> verify
  sign APK [-o OUT.apk]      sign an existing APK with your key
  info APK                   show signing certificate of an APK (short)
  certs APK                  full certificate details of an APK's signer(s)
  findkey APK --search DIR   find which of your keystores signed APK (matches the certificate)
  framework APK              install a framework APK so apktool can decode system apps
  androidkeystore M B PW     decrypt an Android SYSTEM keystore blob from YOUR rooted device
                             (nelenkov/keystore-decryptor; built on first use; NOT an APK signing key)
  keystore FILE              keystore viewer: list every entry with full details
                             (--storepass PW, --export-pem OUT.pem [--alias A])
  key                        show your key's fingerprint

Options for build/sign: --keystore FILE --alias NAME --storepass PW --keypass PW
"""
import argparse
import getpass
import json
import os
import shutil
import subprocess
import sys
import urllib.request
from pathlib import Path

FROZEN = getattr(sys, "frozen", False)  # running as a PyInstaller .exe
HERE = Path(sys.executable).resolve().parent if FROZEN else Path(__file__).resolve().parent
TOOLS = Path(os.environ.get("APKFORGE_TOOLS", HERE / "tools"))
HOME = Path(os.environ.get("APKFORGE_HOME", Path.home() / ".apkforge"))
CONFIG = HOME / "config.json"
DEFAULT_KEYSTORE = HOME / "apkforge.keystore"

DOWNLOADS = {
    "apktool.jar": "https://github.com/iBotPeaches/Apktool/releases/download/v2.10.0/apktool_2.10.0.jar",
    "uber-apk-signer.jar": "https://github.com/patrickfav/uber-apk-signer/releases/download/v1.3.0/uber-apk-signer-1.3.0.jar",
}

# For the optional Android-keystore decryptor (nelenkov/keystore-decryptor, Apache-2.0).
KSD_SOURCE = "https://codeload.github.com/nelenkov/keystore-decryptor/zip/refs/heads/master"
KSD_BCPROV = "https://repo1.maven.org/maven2/org/bouncycastle/bcprov-jdk15on/1.52/bcprov-jdk15on-1.52.jar"


def die(msg):
    print(f"error: {msg}", file=sys.stderr)
    sys.exit(1)


def run(cmd, **kw):
    print("  $ " + " ".join(str(c) for c in cmd))
    r = subprocess.run([str(c) for c in cmd], **kw)
    if r.returncode != 0:
        die(f"command failed ({r.returncode}): {cmd[0]}")
    return r


def need(tool):
    p = shutil.which(tool)
    if not p:
        die(f"'{tool}' not found. Install a JDK (Java 11+).")
    return p


def jar(name):
    p = TOOLS / name
    return p if p.exists() else None


def apktool_cmd():
    if shutil.which("apktool"):
        return ["apktool"]
    j = jar("apktool.jar")
    if j:
        return [need("java"), "-jar", j]
    die("apktool not found. Run:  python3 apkforge.py setup")


# ---------------------------------------------------------------- key config
def load_cfg():
    if CONFIG.exists():
        return json.loads(CONFIG.read_text())
    return {}


def save_cfg(cfg):
    HOME.mkdir(parents=True, exist_ok=True)
    CONFIG.write_text(json.dumps(cfg, indent=2))
    os.chmod(CONFIG, 0o600)


def keygen(args=None, quiet=False):
    if DEFAULT_KEYSTORE.exists():
        if not quiet:
            print(f"Keystore already exists: {DEFAULT_KEYSTORE}")
            show_key(None)
        return
    need("keytool")
    HOME.mkdir(parents=True, exist_ok=True)
    pw = (getattr(args, "storepass", None) or os.environ.get("APKFORGE_PASS")
          or getpass.getpass("New keystore password (min 6 chars): "))
    if len(pw) < 6:
        die("password must be at least 6 characters")
    name = getattr(args, "dname", None) or "CN=apkforge, O=apkforge"
    print(f"Creating keystore {DEFAULT_KEYSTORE}")
    run(["keytool", "-genkeypair", "-keystore", DEFAULT_KEYSTORE, "-storetype", "PKCS12",
         "-alias", "apkforge", "-keyalg", "RSA", "-keysize", "4096", "-validity", "36500",
         "-storepass", pw, "-keypass", pw, "-dname", name])
    save_cfg({"keystore": str(DEFAULT_KEYSTORE), "alias": "apkforge",
              "storepass": pw, "keypass": pw})
    print("\n*** BACK UP ~/.apkforge/ — lose this key and your rebuilt apps can "
          "no longer be updated in place. ***\n")


def resolve_key(args):
    if args.keystore:
        ks = Path(args.keystore)
        if not ks.exists():
            die(f"keystore not found: {ks}")
        sp = args.storepass or getpass.getpass(f"Password for {ks.name}: ")
        alias = args.alias
        if not alias:
            out = subprocess.run(["keytool", "-list", "-keystore", str(ks), "-storepass", sp],
                                 capture_output=True, text=True).stdout
            aliases = [l.split(",")[0] for l in out.splitlines()
                       if "PrivateKeyEntry" in l]
            if len(aliases) != 1:
                die(f"specify --alias (found: {aliases or 'none'})")
            alias = aliases[0]
        return {"keystore": str(ks), "alias": alias, "storepass": sp,
                "keypass": args.keypass or sp}
    keygen(args, quiet=True)
    return load_cfg()


# ---------------------------------------------------------------- signing
def sign(unsigned, out, key):
    out = Path(out)
    uber = jar("uber-apk-signer.jar")
    apksigner = shutil.which("apksigner")
    zipalign = shutil.which("zipalign")

    if uber:
        tmp = out.parent / (out.stem + "_signing")
        shutil.rmtree(tmp, ignore_errors=True)
        run([need("java"), "-jar", uber, "-a", unsigned, "-o", tmp,
             "--ks", key["keystore"], "--ksAlias", key["alias"],
             "--ksPass", key["storepass"], "--ksKeyPass", key["keypass"],
             "--allowResign", "--overwrite"])
        produced = next(tmp.glob("*.apk"))
        shutil.move(str(produced), out)
        shutil.rmtree(tmp, ignore_errors=True)
    elif apksigner:
        src = unsigned
        if zipalign:
            aligned = out.with_suffix(".aligned.apk")
            run([zipalign, "-f", "-p", "4", unsigned, aligned])
            src = aligned
        shutil.copy(src, out)
        run([apksigner, "sign", "--ks", key["keystore"], "--ks-key-alias", key["alias"],
             "--ks-pass", "pass:" + key["storepass"], "--key-pass", "pass:" + key["keypass"],
             out])
        if src != unsigned:
            Path(src).unlink(missing_ok=True)
    else:
        print("\nWARNING: no apksigner / uber-apk-signer found; falling back to "
              "jarsigner (v1 signature only).\n  Android 11+ apps usually need v2+ "
              "signatures. Run `python3 apkforge.py setup` to fix.\n")
        shutil.copy(unsigned, out)
        run([need("jarsigner"), "-keystore", key["keystore"], "-storepass", key["storepass"],
             "-keypass", key["keypass"], "-sigalg", "SHA256withRSA",
             "-digestalg", "SHA-256", out, key["alias"]], stdout=subprocess.DEVNULL)
    print(f"\nSigned: {out}")
    info_apk(out)


def strip_signature(apk, out):
    """Remove old META-INF signature files so the APK can be re-signed."""
    import zipfile
    with zipfile.ZipFile(apk) as zin, zipfile.ZipFile(out, "w") as zout:
        for item in zin.infolist():
            n = item.filename.upper()
            if n.startswith("META-INF/") and (n.endswith((".SF", ".RSA", ".DSA", ".EC"))
                                               or n == "META-INF/MANIFEST.MF"):
                continue
            zout.writestr(item, zin.read(item.filename))


# ---------------------------------------------------------------- info
def cert_fingerprint(apk):
    apksigner = shutil.which("apksigner")
    if apksigner:
        out = subprocess.run([apksigner, "verify", "--print-certs", str(apk)],
                             capture_output=True, text=True).stdout
        for l in out.splitlines():
            if "SHA-256" in l:
                return l.split(":", 1)[1].strip()
    out = subprocess.run(["keytool", "-printcert", "-jarfile", str(apk)],
                         capture_output=True, text=True).stdout
    for l in out.splitlines():
        if l.strip().startswith("SHA256:"):
            return l.split(":", 1)[1].strip()
    return None


def info_apk(apk):
    fp = cert_fingerprint(apk)
    print(f"  {Path(apk).name}  signer SHA-256: {fp or '(unsigned / unreadable)'}")
    return fp


def show_key(args):
    cfg = load_cfg()
    if not cfg:
        die("no key yet; run: python3 apkforge.py keygen")
    out = subprocess.run(["keytool", "-list", "-v", "-keystore", cfg["keystore"],
                          "-storepass", cfg["storepass"], "-alias", cfg["alias"]],
                         capture_output=True, text=True).stdout
    for l in out.splitlines():
        if l.strip().startswith(("Owner:", "SHA256:", "Valid")):
            print("  " + l.strip())
    print(f"  keystore: {cfg['keystore']}")


# ---------------------------------------------------------------- keystore viewer
def _pw_args(pw):
    return ["-storepass", pw] if pw else []


def cmd_keystore(args):
    ks = Path(args.file)
    if not ks.exists():
        die(f"no such file: {ks}")
    need("keytool")
    pw = args.storepass if args.storepass is not None else os.environ.get("APKFORGE_VIEW_PASS", "")
    with open(ks, "rb") as f:
        magic = f.read(4)
    fmt = {b"\xfe\xed\xfe\xed": "JKS", b"\xce\xce\xce\xce": "JCEKS"}.get(magic,
          "PKCS12" if magic[:1] == b"\x30" else "unknown (BKS?)")
    print(f"Keystore: {ks}\nFormat:   {fmt}\n")
    if args.export_pem:
        cmd = ["keytool", "-exportcert", "-rfc", "-keystore", str(ks), "-file", args.export_pem] + _pw_args(pw)
        if args.alias:
            cmd += ["-alias", args.alias]
        r = subprocess.run(cmd, input="\n", capture_output=True, text=True)
        print((r.stdout + r.stderr).replace("Enter keystore password:", "").strip())
        if r.returncode != 0:
            die("export failed (wrong password or alias? use --alias when there are several entries)")
        print(f"Exported certificate (public part only) to {args.export_pem}")
        return
    # Empty password: keytool still lists JKS (unverified); PKCS12 needs the password.
    r = subprocess.run(["keytool", "-list", "-v", "-keystore", str(ks)] + _pw_args(pw),
                       input="\n", capture_output=True, text=True)
    out = (r.stdout + r.stderr).replace("Enter keystore password:", "").strip()
    if r.returncode != 0:
        # keytool dumps a Java stack trace; keep only its one-line message
        msg = [l for l in out.splitlines() if l.startswith("keytool error")]
        print(msg[0] if msg else out.splitlines()[0] if out else "")
    else:
        print(out)
    if r.returncode != 0:
        die("could not open keystore (wrong or missing password, or unsupported type). "
            "Give the password with --storepass.")


def keystore_fingerprints(ks, password):
    """Return {sha256_fingerprint: 'alias'} for every cert in a keystore (public part, no key password needed)."""
    out = {}
    for pw in ([password] if password else []) + ["", "changeit"]:
        r = subprocess.run(["keytool", "-list", "-v", "-keystore", str(ks)] + (["-storepass", pw] if pw else []),
                           input="\n", capture_output=True, text=True)
        if r.returncode == 0 or "SHA256:" in r.stdout:
            alias = "?"
            for line in r.stdout.splitlines():
                line = line.strip()
                if line.startswith("Alias name:"):
                    alias = line.split(":", 1)[1].strip()
                elif line.startswith("SHA256:"):
                    out[line.split(":", 1)[1].replace(" ", "").upper()] = alias
            if out:
                return out
    return out


def cmd_findkey(args):
    apk = Path(args.apk)
    if not apk.exists():
        die(f"no such file: {apk}")
    target = (cert_fingerprint(apk) or "").replace(":", "").upper()
    if not target:
        die("could not read the APK's signing certificate (is it signed?)")
    print(f"APK signer SHA-256: {target}\n")
    search = Path(args.search or ".")
    exts = {".jks", ".keystore", ".p12", ".pfx", ".bks", ".jceks"}
    stores = [f for f in search.rglob("*") if f.is_file() and f.suffix.lower() in exts]
    if not stores:
        die(f"no keystore files under {search}")
    print(f"Scanning {len(stores)} keystore(s) under {search} ...")
    matches = []
    for ks in stores:
        fps = keystore_fingerprints(ks, args.storepass)
        for fp, alias in fps.items():
            if fp.replace(":", "") == target:
                matches.append((ks, alias))
                print(f"  MATCH  {ks}  (alias: {alias})")
    print()
    if matches:
        ks, alias = matches[0]
        print(f"Found the signing key. Rebuild with the SAME key so updates install in place:\n"
              f'  python apkforge.py build YOUR_PROJECT --keystore "{ks}" --alias "{alias}"')
    else:
        print("No matching keystore found. The private key cannot be recovered from the APK itself.\n"
              "Sign rebuilds with your own apkforge key instead (uninstall the original once):\n"
              "  python apkforge.py build YOUR_PROJECT")


def ensure_ksdecryptor():
    """Build tools/ksdecryptor.jar (nelenkov/keystore-decryptor) on first use. Needs a JDK + network."""
    import io, tempfile, zipfile
    jarf = TOOLS / "ksdecryptor.jar"
    if jarf.exists():
        return jarf
    TOOLS.mkdir(parents=True, exist_ok=True)
    need("javac"); need("jar")
    bc = TOOLS / "bcprov-jdk15on-1.52.jar"
    if not bc.exists():
        print("downloading BouncyCastle (bcprov 1.52) ...")
        urllib.request.urlretrieve(KSD_BCPROV, bc)
    with tempfile.TemporaryDirectory() as td:
        td = Path(td)
        srcroot = None
        if shutil.which("git"):
            print("cloning keystore-decryptor source (git) ...")
            r = subprocess.run(["git", "clone", "--depth", "1",
                                "https://github.com/nelenkov/keystore-decryptor",
                                str(td / "ksd")])
            if r.returncode == 0:
                srcroot = td / "ksd"
        if srcroot is None:
            print("downloading keystore-decryptor source (zip) ...")
            data = urllib.request.urlopen(KSD_SOURCE).read()
            zipfile.ZipFile(io.BytesIO(data)).extractall(td)
            srcroot = next(td.glob("keystore-decryptor-*"))
        srcs = list((srcroot / "src").rglob("*.java"))
        classes = td / "classes"
        classes.mkdir()
        print("compiling ...")
        run([need("javac"), "-cp", str(bc), "-d", str(classes)] + [str(x) for x in srcs])
        # fat jar: BouncyCastle classes + compiled classes, Main-Class set
        with zipfile.ZipFile(bc) as z:
            z.extractall(classes)
        for junk in classes.glob("META-INF/*"):
            if junk.suffix.upper() in (".SF", ".RSA", ".DSA"):
                junk.unlink()
        mf = td / "mf.txt"
        mf.write_text("Main-Class: org.nick.ksdecryptor.Main\n")
        run([need("jar"), "cfm", str(jarf), str(mf), "-C", str(classes), "."])
    print(f"built {jarf}")
    return jarf


def cmd_androidkeystore(args):
    """Decrypt an Android SYSTEM keystore blob from YOUR OWN rooted device.

    This is NOT an APK signing key and will not help re-sign APKs. It decrypts
    AndroidKeyStore blobs (app-generated keys) extracted from /data/misc/keystore,
    given the .masterkey file and the device PIN/password. Only software blobs
    (Android 6, default key) can be decrypted; hardware-backed keys cannot.
    """
    for f in (args.masterkey, args.blob):
        if not Path(f).exists():
            die(f"no such file: {f}")
    jarf = ensure_ksdecryptor()
    print("Note: decrypts a device's AndroidKeyStore blob, not an APK signing key.\n")
    run([need("java"), "-jar", jarf, args.masterkey, args.blob, args.password])


def cmd_framework(args):
    """Install a framework APK so apktool can decode apps that depend on it (system apps)."""
    run(apktool_cmd() + ["if", args.apk])
    print("Framework installed. You can now decompile apps that use it.")


def cmd_certs(args):
    apk = Path(args.apk)
    if not apk.exists():
        die(f"no such file: {apk}")
    apksigner = shutil.which("apksigner")
    uber = jar("uber-apk-signer.jar")
    if apksigner:
        run([apksigner, "verify", "-v", "--print-certs", apk])
    elif uber:
        run([need("java"), "-jar", uber, "-a", apk, "--onlyVerify", "--verbose"])
    print("\n--- certificate details (keytool) ---")
    r = subprocess.run(["keytool", "-printcert", "-jarfile", str(apk)], capture_output=True, text=True)
    text = (r.stdout + r.stderr).strip()
    print(text if "Owner" in text else
          "(no v1 signature: keytool can't read v2/v3-only APKs; see the verifier output above)")


# ---------------------------------------------------------------- commands
def cmd_export(args):
    """Zip a decompiled project folder so an AI / another machine can edit it."""
    import zipfile
    d = Path(args.dir)
    if not (d / "apktool.yml").exists() and not (d / "original.apk").exists():
        die(f"{d} is not a decompiled project")
    out = Path(args.output or f"{d.name}-project.zip")
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        for f in d.rglob("*"):
            if f.is_file():
                z.write(f, f.relative_to(d).as_posix())
    print(f"Exported {out}\nEdit the files inside, re-zip the same folder, then: apkforge import {out}")


def cmd_import(args):
    """Unzip an edited project zip into a folder, ready for `build`."""
    import zipfile
    z = Path(args.zip)
    out = Path(args.output or z.stem)
    if out.exists():
        shutil.rmtree(out)
    with zipfile.ZipFile(z) as zf:
        for m in zf.namelist():
            if ".." in m.replace("\\", "/").split("/") or m.startswith("/"):
                die(f"unsafe path in zip: {m}")
        zf.extractall(out)
    # lift a single wrapping folder if present
    if not (out / "apktool.yml").exists():
        subs = [x for x in out.iterdir() if x.is_dir()]
        if len(subs) == 1 and (subs[0] / "apktool.yml").exists():
            for c in subs[0].iterdir():
                c.rename(out / c.name)
    print(f"Imported to {out}/\nNow rebuild:  apkforge build {out}")


def cmd_tools(args):
    """Print the curated list of APK-breakdown / keystore helper tools."""
    rf = HERE / "RESOURCES.md"
    if not rf.exists():
        rf = Path(getattr(sys, "_MEIPASS", HERE)) / "RESOURCES.md"
    print(rf.read_text() if rf.exists() else "RESOURCES.md not found next to apkforge.")


def cmd_setup(args):
    TOOLS.mkdir(parents=True, exist_ok=True)
    for name, url in DOWNLOADS.items():
        dest = TOOLS / name
        if dest.exists():
            print(f"have {dest}")
            continue
        print(f"downloading {name} ...")
        urllib.request.urlretrieve(url, dest)
    need("java"); need("keytool")
    print("setup complete")


def cmd_decompile(args):
    apk = Path(args.apk)
    if not apk.exists():
        die(f"no such file: {apk}")
    out = Path(args.output or apk.with_suffix(""))
    cmd = apktool_cmd() + ["d", "-f", apk, "-o", out]
    if args.no_src:
        cmd.append("-s")
    if args.no_res:
        cmd.append("-r")
    run(cmd)
    meta = {"source_apk": str(apk.resolve()), "original_signer": cert_fingerprint(apk)}
    (out / "apkforge.json").write_text(json.dumps(meta, indent=2))
    print(f"\nDecompiled to {out}/\n  edit smali/, res/, AndroidManifest.xml, then run:\n"
          f"  {'apkforge' if FROZEN else 'python apkforge.py'} build {out}")


def cmd_build(args):
    d = Path(args.dir)
    if not (d / "apktool.yml").exists():
        die(f"{d} is not an apktool project (no apktool.yml)")
    key = resolve_key(args)
    out = Path(args.output or f"{d.name}-mod.apk")
    unsigned = out.with_suffix(".unsigned.apk")
    run(apktool_cmd() + ["b", d, "-o", unsigned])
    sign(unsigned, out, key)
    unsigned.unlink(missing_ok=True)
    meta = d / "apkforge.json"
    if meta.exists():
        orig = json.loads(meta.read_text()).get("original_signer")
        new = cert_fingerprint(out)
        if orig and new and orig != new:
            print("\nNOTE: signed with a different key than the original APK. "
                  "Uninstall the original once before installing; later rebuilds "
                  "with this key will update in place.")
        elif orig and orig == new:
            print("\nSame key as original — installs as an update.")


def cmd_sign(args):
    apk = Path(args.apk)
    key = resolve_key(args)
    out = Path(args.output or apk.with_name(apk.stem + "-signed.apk"))
    stripped = out.with_suffix(".stripped.apk")
    strip_signature(apk, stripped)
    sign(stripped, out, key)
    stripped.unlink(missing_ok=True)


# ---------------------------------------------------------------- theme
THEMES = {
    "light": {"bg": "#f3f3f3", "fg": "#1e1e1e", "field": "#ffffff", "button": "#e1e1e1",
              "active": "#d0d0d0", "select": "#0078d4", "selfg": "#ffffff", "log": "#ffffff"},
    "dark": {"bg": "#202124", "fg": "#e8eaed", "field": "#2d2e31", "button": "#3c4043",
             "active": "#4a4f55", "select": "#3d6fb4", "selfg": "#ffffff", "log": "#17181a"},
}
UI_PREFS = HOME / "ui.json"


def ui_mode():
    try:
        return json.loads(UI_PREFS.read_text()).get("theme", "system")
    except Exception:
        return "system"


def set_ui_mode(mode):
    HOME.mkdir(parents=True, exist_ok=True)
    UI_PREFS.write_text(json.dumps({"theme": mode}))


def system_is_dark():
    """Windows: 'Choose your app mode'; macOS: AppleInterfaceStyle; else light."""
    try:
        if os.name == "nt":
            import winreg
            k = winreg.OpenKey(winreg.HKEY_CURRENT_USER,
                               r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize")
            return winreg.QueryValueEx(k, "AppsUseLightTheme")[0] == 0
        if sys.platform == "darwin":
            r = subprocess.run(["defaults", "read", "-g", "AppleInterfaceStyle"],
                               capture_output=True, text=True)
            return "dark" in r.stdout.lower()
    except Exception:
        pass
    return False


def effective_theme(mode=None):
    mode = mode or ui_mode()
    if mode == "system":
        return "dark" if system_is_dark() else "light"
    return mode


def dark_title_bar(root, dark):
    """Ask Windows 10/11 to draw a dark window title bar."""
    if os.name != "nt":
        return
    try:
        import ctypes
        root.update_idletasks()
        hwnd = ctypes.windll.user32.GetParent(root.winfo_id())
        val = ctypes.c_int(1 if dark else 0)
        for attr in (20, 19):  # DWMWA_USE_IMMERSIVE_DARK_MODE (new, old builds)
            if ctypes.windll.dwmapi.DwmSetWindowAttribute(hwnd, attr, ctypes.byref(val), 4) == 0:
                break
    except Exception:
        pass


def apply_theme(root, name):
    import tkinter as tk
    c = THEMES[name]
    root.configure(bg=c["bg"])

    def walk(w):
        cls = w.winfo_class()
        try:
            if cls in ("Frame", "Toplevel"):
                w.configure(bg=c["bg"])
            elif cls == "Labelframe":
                w.configure(bg=c["bg"], fg=c["fg"])
            elif cls == "Label":
                w.configure(bg=c["bg"], fg=c["fg"])
            elif cls == "Button":
                w.configure(bg=c["button"], fg=c["fg"], activebackground=c["active"],
                            activeforeground=c["fg"], highlightbackground=c["bg"])
            elif cls == "Entry":
                w.configure(bg=c["field"], fg=c["fg"], insertbackground=c["fg"],
                            selectbackground=c["select"], selectforeground=c["selfg"],
                            highlightbackground=c["bg"], disabledbackground=c["bg"])
            elif cls == "Text":
                w.configure(bg=c["log"], fg=c["fg"], insertbackground=c["fg"],
                            selectbackground=c["select"], selectforeground=c["selfg"],
                            highlightbackground=c["bg"])
            elif cls == "Scrollbar":
                w.configure(bg=c["button"], troughcolor=c["bg"], activebackground=c["active"])
        except tk.TclError:
            pass
        for k in w.winfo_children():
            walk(k)

    walk(root)
    dark_title_bar(root, name == "dark")


def self_cmd():
    """Command that runs this program (works for script and .exe)."""
    return [sys.executable] if FROZEN else [sys.executable, str(Path(__file__).resolve())]


def gui():
    import threading
    import tkinter as tk
    from tkinter import filedialog, messagebox, simpledialog, scrolledtext

    root = tk.Tk()
    root.title("apkforge - APK decompile / rebuild / sign")
    try:
        _icon = (Path(getattr(sys, "_MEIPASS", HERE)) / "apkforge.ico")
        if _icon.exists():
            root.iconbitmap(default=str(_icon))
    except Exception:
        pass
    root.geometry("760x560")
    custom = {"keystore": tk.StringVar(), "alias": tk.StringVar(), "pass": tk.StringVar()}

    header = tk.Frame(root)
    header.pack(fill="x", padx=10, pady=(10, 4))
    tk.Label(header, text="\u2692  Welcome to APK Forge", font=("Segoe UI", 15, "bold")).pack(anchor="w")
    tk.Label(header, text="Take an APK apart, change it, and build it back \u2014 signed with one key that stays the same.",
             font=("Segoe UI", 9)).pack(anchor="w")
    tk.Label(header, text="New here?  1) Download tools   2) Decompile an APK   3) edit the files   4) Build + sign",
             font=("Segoe UI", 9, "italic"), fg="#1F6FEB").pack(anchor="w", pady=(2, 0))

    log = scrolledtext.ScrolledText(root, height=20, font=("Consolas", 9))
    busy = tk.BooleanVar(value=False)

    def write(text):
        log.insert("end", text)
        log.see("end")

    def launch(args, env_extra=None):
        if busy.get():
            messagebox.showinfo("apkforge", "Already running, please wait.")
            return
        busy.set(True)
        write("\n> apkforge " + " ".join(a for a in args if "pass" not in a.lower()) + "\n")
        env = dict(os.environ, **(env_extra or {}))
        kw = {}
        if os.name == "nt":
            kw["creationflags"] = 0x08000000  # CREATE_NO_WINDOW

        def worker():
            try:
                p = subprocess.Popen(self_cmd() + args, stdout=subprocess.PIPE,
                                     stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL,
                                     text=True, env=env, **kw)
                for line in p.stdout:
                    root.after(0, write, line)
                rc = p.wait()
                root.after(0, write, "Done.\n" if rc == 0 else f"FAILED (exit {rc})\n")
            finally:
                root.after(0, busy.set, False)
        threading.Thread(target=worker, daemon=True).start()

    def key_args():
        """Key options + env; creates the personal key on first use."""
        if custom["keystore"].get():
            a = ["--keystore", custom["keystore"].get(), "--storepass", custom["pass"].get()]
            if custom["alias"].get():
                a += ["--alias", custom["alias"].get()]
            return a, {}
        if not DEFAULT_KEYSTORE.exists():
            pw = simpledialog.askstring("Create your signing key",
                                        "No key yet. Choose a password (min 6 chars).\n"
                                        "It is saved in ~/.apkforge - back that folder up!",
                                        show="*", parent=root)
            if not pw or len(pw) < 6:
                messagebox.showerror("apkforge", "Password must be at least 6 characters.")
                return None, None
            return [], {"APKFORGE_PASS": pw}
        return [], {}

    def do_decompile():
        f = filedialog.askopenfilename(filetypes=[("APK", "*.apk"), ("All", "*.*")])
        if f:
            launch(["decompile", f, "-o", str(Path(f).with_suffix(""))])

    def do_build():
        d = filedialog.askdirectory(title="Pick the decompiled folder (has apktool.yml)")
        if not d:
            return
        a, env = key_args()
        if a is None:
            return
        out = str(Path(d).parent / (Path(d).name + "-mod.apk"))
        launch(["build", d, "-o", out] + a, env)

    def do_sign():
        f = filedialog.askopenfilename(filetypes=[("APK", "*.apk")])
        if not f:
            return
        a, env = key_args()
        if a is None:
            return
        launch(["sign", f] + a, env)

    def do_info():
        f = filedialog.askopenfilename(filetypes=[("APK", "*.apk")])
        if f:
            launch(["certs", f])

    def do_view_keystore():
        f = filedialog.askopenfilename(title="Keystore viewer - pick a keystore",
                                       filetypes=[("Keystores", "*.jks *.keystore *.p12 *.pfx *.bks *.jceks"),
                                                  ("All", "*.*")])
        if not f:
            return
        pw = simpledialog.askstring("Keystore password",
                                    "Password (leave blank to list a JKS without checking):",
                                    show="*", parent=root)
        if pw is None:
            return
        launch(["keystore", f], {"APKFORGE_VIEW_PASS": pw})

    def do_android_keystore():
        messagebox.showinfo("Android system keystore",
            "This decrypts a key blob from YOUR OWN rooted device's AndroidKeyStore "
            "(/data/misc/keystore). It needs the .masterkey file, the key blob, and the "
            "device PIN. It is NOT an APK signing key and won't help re-sign APKs. "
            "Only software blobs (Android 6, default key) can be decrypted.")
        mk = filedialog.askopenfilename(title="Pick the .masterkey file")
        if not mk:
            return
        blob = filedialog.askopenfilename(title="Pick the key blob (e.g. 1000_USRPKEY_...)")
        if not blob:
            return
        pin = simpledialog.askstring("Device PIN / password", "Device PIN or password:", parent=root)
        if pin is None:
            return
        launch(["androidkeystore", mk, blob, pin])

    def do_export_cert():
        f = filedialog.askopenfilename(title="Export certificate from keystore",
                                       filetypes=[("Keystores", "*.jks *.keystore *.p12 *.pfx *.bks *.jceks"),
                                                  ("All", "*.*")])
        if not f:
            return
        pw = simpledialog.askstring("Keystore password", "Password:", show="*", parent=root)
        if pw is None:
            return
        alias = simpledialog.askstring("Alias", "Alias (blank if the keystore has one entry):", parent=root) or ""
        out = filedialog.asksaveasfilename(defaultextension=".pem", initialfile=(alias or "certificate") + ".pem",
                                           filetypes=[("PEM certificate", "*.pem")])
        if not out:
            return
        a = ["keystore", f, "--export-pem", out] + (["--alias", alias] if alias else [])
        launch(a, {"APKFORGE_VIEW_PASS": pw})

    def do_findkey():
        f = filedialog.askopenfilename(title="Find signing key - pick the APK",
                                       filetypes=[("APK", "*.apk"), ("All", "*.*")])
        if not f:
            return
        d = filedialog.askdirectory(title="Folder to scan for your keystores")
        if not d:
            return
        pw = simpledialog.askstring("Password", "Keystore password to try (blank to skip):",
                                    show="*", parent=root) or ""
        a = ["findkey", f, "--search", d] + (["--storepass", pw] if pw else [])
        launch(a)

    def do_my_key():
        cfg = load_cfg()
        if custom["keystore"].get():
            launch(["keystore", custom["keystore"].get()], {"APKFORGE_VIEW_PASS": custom["pass"].get()})
        elif cfg:
            launch(["keystore", cfg["keystore"]], {"APKFORGE_VIEW_PASS": cfg["storepass"]})
        else:
            messagebox.showinfo("apkforge", "No key yet - it is created on your first build.")

    def pick_ks():
        f = filedialog.askopenfilename(filetypes=[("Keystore", "*.jks *.keystore *.p12 *.pfx"),
                                                  ("All", "*.*")])
        if f:
            custom["keystore"].set(f)

    btns = tk.Frame(root)
    btns.pack(fill="x", padx=8, pady=6)
    for text, fn in [("1. Download tools (setup)", lambda: launch(["setup"])),
                     ("2. Decompile APK...", do_decompile),
                     ("3. Build + sign folder...", do_build),
                     ("Re-sign APK...", do_sign),
                     ("APK certificate...", do_info)]:
        tk.Button(btns, text=text, command=fn).pack(side="left", padx=3)

    mode = tk.StringVar(value=ui_mode())
    labels = {"system": "Theme: System", "light": "Theme: Light", "dark": "Theme: Dark"}

    def cycle_theme():
        nxt = {"system": "light", "light": "dark", "dark": "system"}[mode.get()]
        mode.set(nxt)
        set_ui_mode(nxt)
        theme_btn.configure(text=labels[nxt])
        apply_theme(root, effective_theme(nxt))

    theme_btn = tk.Button(btns, text=labels[mode.get()], command=cycle_theme)
    theme_btn.pack(side="right", padx=3)

    kv = tk.LabelFrame(root, text="Inspect & find keys (optional)")
    kv.pack(fill="x", padx=8, pady=(0, 6))
    for text, fn in [("Open keystore...", do_view_keystore),
                     ("My signing key", do_my_key),
                     ("Find signing key...", do_findkey),
                     ("Export certificate (.pem)...", do_export_cert),
                     ("Android keystore (root)...", do_android_keystore),
                     ("Helper tools...", lambda: launch(["tools"]))]:
        tk.Button(kv, text=text, command=fn).pack(side="left", padx=3, pady=3)

    ks = tk.LabelFrame(root, text="Advanced: sign with your own keystore instead of the APK Forge key")
    ks.pack(fill="x", padx=8)
    tk.Entry(ks, textvariable=custom["keystore"], width=50).grid(row=0, column=0, padx=4, pady=3)
    tk.Button(ks, text="Browse...", command=pick_ks).grid(row=0, column=1)
    tk.Button(ks, text="Clear", command=lambda: custom["keystore"].set("")).grid(row=0, column=2)
    tk.Label(ks, text="Alias").grid(row=1, column=0, sticky="w", padx=4)
    tk.Entry(ks, textvariable=custom["alias"], width=20).grid(row=1, column=0, padx=60, sticky="w")
    tk.Label(ks, text="Password").grid(row=1, column=0, sticky="e", padx=130)
    tk.Entry(ks, textvariable=custom["pass"], show="*", width=16).grid(row=1, column=0, sticky="e")

    log.pack(fill="both", expand=True, padx=8, pady=6)
    write("Hi! This panel shows what each step is doing \u2014 you don't have to read it.\n\n"
          "First time? Click \u201cDownload tools\u201d once. Then \u201cDecompile APK\u2026\u201d, edit the\n"
          "files it creates, and \u201cBuild + sign folder\u2026\u201d to get your new APK.\n"
          "Your signing key is made automatically and saved safely on this PC.\n\n"
          f"(Java required. Tools: {TOOLS}  \u00b7  Key: {HOME})\n")
    apply_theme(root, effective_theme(mode.get()))
    if os.environ.get("APKFORGE_GUI_SELFTEST"):  # CI: build window, try both themes, close
        def selftest():
            apply_theme(root, "dark")
            assert root.cget("bg") == THEMES["dark"]["bg"]
            apply_theme(root, "light")
            assert root.cget("bg") == THEMES["light"]["bg"]
            print(f"GUI selftest OK (system theme: {effective_theme('system')})")
            root.destroy()
        root.after(800, selftest)
    root.mainloop()


def main():
    if len(sys.argv) == 1:  # double-clicked / no arguments -> open the window
        try:
            return gui()
        except Exception as e:  # no display / no tkinter -> fall back to help
            print(f"(GUI unavailable: {e})\n")
    p = argparse.ArgumentParser(description="Decompile, edit, rebuild and re-sign APKs with a consistent key.",
                                formatter_class=argparse.RawDescriptionHelpFormatter, epilog=__doc__)
    sub = p.add_subparsers(dest="cmd", required=True)

    def keyopts(sp):
        sp.add_argument("--keystore", help="use this keystore instead of the apkforge one")
        sp.add_argument("--alias")
        sp.add_argument("--storepass")
        sp.add_argument("--keypass")

    sub.add_parser("setup").set_defaults(fn=cmd_setup)
    sub.add_parser("tools", help="list helper tools for breaking down APKs").set_defaults(fn=cmd_tools)

    ex = sub.add_parser("export", help="zip a project folder for AI editing")
    ex.add_argument("dir"); ex.add_argument("-o", "--output"); ex.set_defaults(fn=cmd_export)
    im = sub.add_parser("import", help="unzip an edited project zip, ready to build")
    im.add_argument("zip"); im.add_argument("-o", "--output"); im.set_defaults(fn=cmd_import)
    k = sub.add_parser("keygen"); k.add_argument("--storepass"); k.add_argument("--dname")
    k.set_defaults(fn=keygen)
    sub.add_parser("key").set_defaults(fn=show_key)

    d = sub.add_parser("decompile"); d.add_argument("apk"); d.add_argument("-o", "--output")
    d.add_argument("--no-src", action="store_true", help="keep classes.dex (no smali)")
    d.add_argument("--no-res", action="store_true", help="keep resources.arsc as-is")
    d.set_defaults(fn=cmd_decompile)

    b = sub.add_parser("build"); b.add_argument("dir"); b.add_argument("-o", "--output")
    keyopts(b); b.set_defaults(fn=cmd_build)

    s = sub.add_parser("sign"); s.add_argument("apk"); s.add_argument("-o", "--output")
    keyopts(s); s.set_defaults(fn=cmd_sign)

    v = sub.add_parser("keystore", help="keystore viewer"); v.add_argument("file")
    v.add_argument("--storepass"); v.add_argument("--alias"); v.add_argument("--export-pem")
    v.set_defaults(fn=cmd_keystore)
    c = sub.add_parser("certs"); c.add_argument("apk"); c.set_defaults(fn=cmd_certs)

    fk = sub.add_parser("findkey", help="locate which keystore signed an APK")
    fk.add_argument("apk"); fk.add_argument("--search", help="folder to scan (default: current)")
    fk.add_argument("--storepass", help="password to try on the keystores")
    fk.set_defaults(fn=cmd_findkey)

    fw = sub.add_parser("framework", help="install a framework APK for apktool")
    fw.add_argument("apk"); fw.set_defaults(fn=cmd_framework)

    ak = sub.add_parser("androidkeystore",
                        help="decrypt an Android system keystore blob from your own rooted device")
    ak.add_argument("masterkey", help="the .masterkey file from /data/misc/keystore")
    ak.add_argument("blob", help="the key blob file (e.g. 1000_USRPKEY_mykey)")
    ak.add_argument("password", help="the device PIN / password")
    ak.set_defaults(fn=cmd_androidkeystore)

    i = sub.add_parser("info"); i.add_argument("apk")
    i.set_defaults(fn=lambda a: info_apk(a.apk))

    args = p.parse_args()
    args.fn(args)


if __name__ == "__main__":
    main()
