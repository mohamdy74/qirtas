# Qirtas / قرطاس

Offline document scanner + PDF toolkit for Android. Native Kotlin + Jetpack Compose.
100% offline, no account, no telemetry, no ads, no watermark, no paywall.
Arabic-first UI (English available), full RTL.

## Build

```bash
bash scripts/download-models.sh   # OCR models (PaddleOCR + Tesseract) — free, Apache-2.0
./gradlew assembleDebug            # debug APK
./gradlew assembleRelease          # release APK (needs the release keystore, see below)
```

Requirements: JDK 21, Android SDK 34, Gradle 8.7.

## Release signing

The release APK is signed in GitHub Actions from four repository secrets
(Settings → Secrets and variables → Actions) — never committed:

- `RELEASE_KEYSTORE_BASE64` — base64 of the release keystore file
- `RELEASE_STORE_PASSWORD` — keystore password
- `RELEASE_KEY_ALIAS` — key alias (`qirtas`)
- `RELEASE_KEY_PASSWORD` — key password

The workflow (`.github/workflows/build-apk.yml`) builds on every push to `main`
and publishes the signed APK + `.apk.sha256` as a GitHub Release. The in-app
updater verifies the `.sha256` file before offering a build.

## Binary assets (not in the snapshot push)

The snapshot push carries text files only. These binaries are added separately
via GitHub Desktop:

- `app/src/main/res/mipmap-*/ic_launcher*.png` — launcher icons
- `gradle/wrapper/gradle-wrapper.jar` — Gradle wrapper
- `app/src/main/assets/ocr/*.onnx`, `app/src/main/assets/tessdata/*.traineddata`
  — OCR models; **or** run `scripts/download-models.sh` instead of committing them
