# Signed Release APK Setup (Seamless Updates Without Uninstalling)

By default, GitHub Actions builds a debug APK. To publish signed release APKs so users can update directly over the installed app:

## 1. Generate a keystore once (keep it safe & private)
```bash
keytool -genkeypair -v -keystore release.jks -alias amar_release -keyalg RSA -keysize 2048 -validity 10000
```

## 2. Convert keystore to base64
```bash
base64 -w 0 release.jks
```

## 3. Add these 4 GitHub Repository Secrets
Go to **GitHub Repo → Settings → Secrets and variables → Actions → New repository secret**:
- `ANDROID_KEYSTORE_BASE64` — output of step 2
- `ANDROID_KEYSTORE_PASSWORD` — your keystore password
- `ANDROID_KEY_ALIAS` — `amar_release`
- `ANDROID_KEY_PASSWORD` — your key password

Every push or manual run will then auto-increment `versionCode` using `github.run_number` and sign `amar-companion-latest.apk`.
