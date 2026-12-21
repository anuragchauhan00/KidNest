# KidNest — Building & releasing

## ⚠️ Back up your signing key — this is critical

Your upload key lives in **`kidnest-release.jks`** (passwords are in `keystore.properties`).

- **If you lose this file or its password, you can never update the app again** under the
  same listing — you'd have to publish a brand-new app.
- **Back it up now** somewhere safe and private (password manager + an offline copy).
- **Never commit** `kidnest-release.jks` or `keystore.properties` to a public repo — they
  are already in `.gitignore`.

Upload key SHA-256 (for your records / Play App Signing):
```
59:EE:19:38:EC:E1:95:B2:20:0C:72:F1:C5:32:E3:A7:63:73:91:A2:84:54:8C:16:2D:47:8C:6E:F8:9A:FE:F2
```

When you first upload, enable **Play App Signing** (the default): Google holds the real
"app signing key" and your `.jks` is the "upload key". If the upload key is ever lost, Google
can help you reset it — but only if Play App Signing is on.

## Prerequisites
- JDK 17 (this project used Homebrew `openjdk@17`).
- Android SDK with **platform 36** and **build-tools 36.0.0** installed.
- `local.properties` points at the SDK (already created).

## Build the release App Bundle (.aab) — upload this to Play
```bash
cd ~/Documents/kidlauncher
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
./gradlew :app:bundleRelease
# output: app/build/outputs/bundle/release/app-release.aab
```
A copy is also kept at `KidNest-release.aab` in the project root.

## Build a signed APK (for sideloading / quick testing)
```bash
./gradlew :app:assembleRelease
# output: app/build/outputs/apk/release/app-release.apk
```

## Publishing an update later
1. Bump the version in `app/build.gradle`:
   - `versionCode` → increase by 1 (e.g. 1 → 2). **Required** for every upload.
   - `versionName` → a human label (e.g. "1.1").
2. Rebuild: `./gradlew :app:bundleRelease`.
3. Upload the new `.aab` to a Play release.

## Two build systems in this project
- **Gradle** (this guide) — produces the signed `.aab`/`.apk` for the Play Store.
- **`build.sh`** (hand-rolled aapt2/d8) — a fast debug APK for quick sideload testing during
  development. Both read the **same** source in `src/` and `res/`; only the manifest differs
  (`app/src/main/AndroidManifest.xml` for Gradle, `AndroidManifest.xml` for `build.sh`). If
  you change a permission or the app name, update **both** manifests.

## Current release facts
- applicationId: `com.kidlauncher.app`
- versionCode 1, versionName "1.0"
- minSdk 21, targetSdk 36, compileSdk 36  (meets Play's Android-16 requirement)
- Permissions: `VIBRATE`, `QUERY_ALL_PACKAGES` only
