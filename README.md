# 2%APK (Chrome extension)

Download any free app's APK from Google Play. If the download comes as a bundle (.xapk/.apkm/.apks),
2%APK converts it to a single .apk automatically.

## Install
1. Download this repo (**Code -> Download ZIP**) and unzip it somewhere permanent (e.g. `D:\Claude\2pctAPKDL`).
2. Chrome -> `chrome://extensions` -> turn on **Developer mode** -> **Load unpacked** -> pick the folder.
3. That's it. APKs, and XAPKs with a single APK inside, work right away.

**Split apps (optional one-time setup):** when an app arrives as split APKs, the popup shows
**Set up the converter (one time)**. Click it to download the setup, click again to run it.
It installs a small helper (plus Java if missing) so Chrome can merge splits into one APK,
then converts the waiting XAPK automatically. `xapk-converter\install.bat` does the same thing.

## Use
- Open an app page on play.google.com and click the 2%APK icon. The app is filled in automatically; click **Download APK**.
- Or paste any Play link / package name into the box.
- Progress shows in the popup; a notification pops up when the APK is ready (click it to open the folder).

What happens to the download:
| Downloaded file | Result |
|---|---|
| `.apk` | Ready as-is |
| `.xapk` with one APK inside | Unzipped inside Chrome before saving; you only get the `.apk` (original signature kept). No setup needed |
| `.xapk` with split APKs | Saved, then merged into one APK by the helper (needs install.bat) and re-signed. Uninstall any Play Store copy before installing |
| OBB game data | Saved in a "<name> - obb" folder; copy to `/sdcard/Android/obb/` |

Settings (in the popup):
- **Convert XAPK to APK automatically**: on by default.
- **Delete the .xapk after converting**: on by default; applies to split apps merged by the helper.

Files over 300 MB are handed to Chrome's own downloader, so the helper converts them instead.

## Extras
- **Other download sites** in the popup: APKCombo, APKMirror, APKPure, Evozi (pick specific versions/architectures).
- Red **Download APK** button on Play app pages, and right-click any Play app link -> *Download APK with 2%APK*.
- `xapk-converter\xapk-to-apk.bat`: drag-and-drop converter for bundles you already have.
- `xapk-converter\uninstall.bat`: removes the helper.

## Notes
- Free apps only. Files come from APKPure (a third-party mirror), not Google.
- Re-signed (merged) APKs can't update over the Play Store version, and apps that check their own signature may refuse to run. Install those splits with SAI instead.
