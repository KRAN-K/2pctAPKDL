# APK breakdown & keystore toolkit — resources

Tools that help take an APK apart, inspect signing, and audit secrets. Use them only on apps
you own or are authorized to test. Fingerprints identify a signing certificate — they are not
APK checksums, and a matching signature alone does not prove an app is safe.

## Built in to apkforge
- **decompile / build** — apktool-based unpack, edit, rebuild (full resource decode on desktop).
- **sign** — re-sign with one consistent key (uber-apk-signer / apksigner).
- **keystore / certs / findkey** — certificate inspector: MD5 / SHA-1 / SHA-256, RSA modulus,
  and locate which of your keystores signed an APK.
- **androidkeystore** — decrypt an AndroidKeyStore blob from your own rooted device
  (nelenkov/keystore-decryptor, Apache-2.0). Not an APK signing key.

## External tools you can add
- **apk_api_key_extractor** — https://github.com/alessandrodd/apk_api_key_extractor
  Finds API keys hardcoded in an APK (string resources, manifest, Java and native code).
  Good for auditing your own app for leaked secrets. Needs Python 3 + Java:
  `git clone --recursive https://github.com/alessandrodd/apk_api_key_extractor && pip3 install -r requirements.txt`
- **DeStringCare** — https://github.com/DainisGorbunovs/DeStringCare
  Recovers StringCare-obfuscated strings from an APK. Needs Python 3:
  `pip install destringcare` then `destringcare your.apk`.
  (Its `twofish` dependency may need a C compiler; on Windows use WSL or a prebuilt wheel.)
- **APKscan** — https://github.com/LucasFaudman/apkscan
  Scans for secrets, endpoints and sensitive data after decompiling/deobfuscating Android files
  (.apk, .dex, .jar, .aar, .aab …). Great for auditing your own app. Python: `pip install apkscan`.
- **mobile-secrets-extractor** — https://github.com/davidangelos/mobile-secrets-extractor
  A shell script that decompiles an APK (apktool + jadx) and runs gitleaks, trufflehog and ggshield
  over the output, saving each tool's findings. For auditing apps you own or are authorized to test.
- **RevDroid** — https://github.com/yourmemecommunity-sy/RevDroid
  A self-hosted (Docker) static analyzer: reads the manifest, classifies permissions, decompiles,
  finds hardcoded secrets and insecure patterns, and produces a 0-100 risk score with a PDF report.
  Defensive/educational; analyze only apps you own or are authorized to test.
- **ApkSentinel** — https://github.com/ismailtsdln/ApkSentinel
  A fast Go CLI for static APK analysis: detects hard-coded secrets, API keys, sensitive URLs and
  security misconfigurations, with obfuscation resolution. Install Go, then `go install` it.
- **android-keystore topic** — https://github.com/topics/android-keystore
  A directory of related keystore projects to explore.

## Not included
- **KaraZajac/Keystore_Decrypter** ("MFKeys Decrypt") is a **Flipper Zero** SubGhz keystore tool,
  not an Android/APK tool, so it is not part of this toolkit.
