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
  build DIR [-o OUT.apk]     rebuild folder -> zipalign -> sign -> verify
  sign APK [-o OUT.apk]      sign an existing APK with your key
  info APK                   show signing certificate of an APK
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


# ---------------------------------------------------------------- commands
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


def self_cmd():
    """Command that runs this program (works for script and .exe)."""
    return [sys.executable] if FROZEN else [sys.executable, str(Path(__file__).resolve())]


def gui():
    import threading
    import tkinter as tk
    from tkinter import filedialog, messagebox, simpledialog, scrolledtext

    root = tk.Tk()
    root.title("apkforge - APK decompile / rebuild / sign")
    root.geometry("760x560")
    custom = {"keystore": tk.StringVar(), "alias": tk.StringVar(), "pass": tk.StringVar()}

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
            launch(["info", f])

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
                     ("Show APK signer...", do_info),
                     ("Show my key", lambda: launch(["key"]))]:
        tk.Button(btns, text=text, command=fn).pack(side="left", padx=3)

    ks = tk.LabelFrame(root, text="Optional: use your own original keystore instead of the apkforge key")
    ks.pack(fill="x", padx=8)
    tk.Entry(ks, textvariable=custom["keystore"], width=50).grid(row=0, column=0, padx=4, pady=3)
    tk.Button(ks, text="Browse...", command=pick_ks).grid(row=0, column=1)
    tk.Button(ks, text="Clear", command=lambda: custom["keystore"].set("")).grid(row=0, column=2)
    tk.Label(ks, text="Alias").grid(row=1, column=0, sticky="w", padx=4)
    tk.Entry(ks, textvariable=custom["alias"], width=20).grid(row=1, column=0, padx=60, sticky="w")
    tk.Label(ks, text="Password").grid(row=1, column=0, sticky="e", padx=130)
    tk.Entry(ks, textvariable=custom["pass"], show="*", width=16).grid(row=1, column=0, sticky="e")

    log.pack(fill="both", expand=True, padx=8, pady=6)
    write("apkforge - edit APKs and re-sign them with one consistent key.\n"
          "Needs Java installed. First click 'Download tools'.\n"
          f"Tools folder: {TOOLS}\nKey folder:   {HOME}\n")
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

    i = sub.add_parser("info"); i.add_argument("apk")
    i.set_defaults(fn=lambda a: info_apk(a.apk))

    args = p.parse_args()
    args.fn(args)


if __name__ == "__main__":
    main()
