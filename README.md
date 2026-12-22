# মায়া — Android APK Project

This Android Kotlin wrapper loads your live hosted web application (https://ais-pre-aqr652gdzpbbjgkmigblkp-708286566774.asia-southeast1.run.app) in a full-screen Chromium WebView with microphone, WebRTC audio, geolocation, and file-upload permissions enabled.

## Option A: Build APK Locally
1. Open this folder in **Android Studio** (or install JDK 17 + Android SDK).
2. Run:
   ```bash
   ./gradlew assembleDebug
   ```
   (Or in Android Studio: **Build > Build Bundle(s) / APK(s) > Build APK(s)**)
3. Your APK will be generated at:
   `app/build/outputs/apk/debug/app-debug.apk`

## Option B: Zero-Setup GitHub Actions APK Build
1. Push this folder to a GitHub repository.
2. Open the **Actions** tab and run **Build Android APK** (already configured in `.github/workflows/build-apk.yml`).
3. Download the compiled `app-debug.apk` artifact directly from GitHub.
