# PaperScanner (Android)

Offline document scanner built with Kotlin + Jetpack Compose (Material 3 Light Theme). Supports CameraX + Gallery capture, offline red-ink serial number OCR, filters (Original / Enhanced / Gray / B&W), compressed exports (JPG, PNG, WebP, PDF), and single + bulk Android sharing via FileProvider.

## Tech Stack
- **Language**: Kotlin 1.9.24
- **UI**: Jetpack Compose (Material 3, forced Light theme, 100% English)
- **Camera**: CameraX 1.3.4 (`camera-core`, `camera-camera2`, `camera-lifecycle`, `camera-view`)
- **OCR**: ML Kit Text Recognition 16.0.0 (on-device, fully offline)
- **EXIF**: `androidx.exifinterface:exifinterface:1.3.7`
- **Sharing**: Built-in Android `FileProvider` + `ACTION_SEND` / `ACTION_SEND_MULTIPLE` (zero extra libraries)
- **SDK**: minSdk 24, targetSdk 34, compileSdk 34, JDK 17

## How to Build the Debug APK

### Option 1 — Android Studio (Recommended)
1. Unzip `PaperScanner-Android.zip` and open the `PaperScanner` folder in Android Studio.
2. Wait for Gradle Sync to finish (requires JDK 17 and Android SDK 34).
3. Click **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
4. The APK is saved at `app/build/outputs/apk/debug/app-debug.apk`.

### Option 2 — Command Line (JDK 17 + Gradle 8.7 + Android SDK 34)
```bash
gradle assembleDebug --no-daemon
```

### Option 3 — Cloud Build via GitHub Actions (No Local Android Studio Needed)
1. Push this folder to a GitHub repository.
2. Open the **Actions** tab — `.github/workflows/build-apk.yml` automatically builds and attaches `PaperScanner-debug-apk` (`app-debug.apk`).
