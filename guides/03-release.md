# 3. Publish a release

A release puts a new version on GitHub. Both **Android (`github` APK)** and **Desktop (Windows & Linux)** have automated GitHub Actions CD workflows that build, publish the GitHub Release, and sync download links on the website automatically.

---

## Automated CD (Recommended)

### Android (`github` APK)

1. Open `app/build.gradle.kts` and raise the version numbers:
   ```kotlin
   versionCode = 5        // add 1 every release — Android refuses lower/equal numbers
   versionName = "1.2.2"  // MAJOR.MINOR.PATCH
   ```
   Also update `"softwareVersion"` in `docs/index.html` to match `versionName`.
2. Commit, push `main`, and push a `v*` tag:
   ```powershell
   git add app/build.gradle.kts docs/index.html
   git commit -m "Release Android v1.2.2"
   git push origin main
   git tag v1.2.2
   git push origin v1.2.2
   ```
3. **GitHub Actions (`.github/workflows/android-release.yml`)** automatically:
   - Signs `SingComfy.apk` using the 4 repository secrets (`ANDROID_KEYSTORE_BASE64`, `ANDROID_STORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`)
   - Verifies the APK signature with `apksigner`
   - Publishes the `v*` GitHub Release (triggering in-app updates for existing Android users)
   - Dispatches `.github/workflows/deploy-pages.yml` on `main` to sync the website

### Desktop (Windows & Linux)

1. Open `desktop/package.json` and bump `"version"` (e.g. `"0.2.1"`).
2. Commit, push `main`, and push a `desktop-v*` tag:
   ```powershell
   git add desktop/package.json
   git commit -m "Release Desktop v0.2.1"
   git push origin main
   git tag desktop-v0.2.1
   git push origin desktop-v0.2.1
   ```
3. **GitHub Actions (`.github/workflows/desktop-release.yml`)** automatically builds Windows x64 (`.exe`, `.zip`), Linux x64 (`.deb`, `.rpm`, `.AppImage`), and Linux arm64 (experimental), publishes the GitHub Release, and syncs the website download links.

### Google Play (`play` AAB)

Google Play uploads are built locally using the same bumped `versionCode` / `versionName`:
```powershell
.\gradlew.bat bundlePlayRelease
```
Upload `app\build\outputs\bundle\playRelease\app-play-release.aab` in Play Console (see [guide 7](07-play-store.md)).

### Website & Donation QRs (`docs/`)

Pushing any change in `docs/` (including `docs/donate/config.json` or QR images) to `main` automatically deploys to `https://winthiha.github.io/singcomfy/` via `.github/workflows/deploy-pages.yml`. Both Desktop and Android (`github`) pick up updated donation QRs without needing a new app release.

---

## Check it worked

- Check workflow runs: `gh run list --limit 5`
- Open https://github.com/WinThiha/singcomfy/releases/latest/download/SingComfy.apk — it should download the new Android version.
- Open https://winthiha.github.io/singcomfy/ — verify the Desktop version badge and download links match the new release.
- In Android SingComfy: **⋮ → About SingComfy → Check for updates** on an older install should offer the new version.

---

## Manual Android Fallback (Local Build)

If you ever need to build and upload the Android APK manually from your PC instead of using CI:

1. Build the signed release APK (requires local `keystore.properties`; see [guide 4](04-signing-key.md)):
   ```powershell
   .\gradlew.bat assembleGithubRelease
   ```
2. Verify it's signed with your real key (SHA-256 digest must start with **`91d1c2775e2f870c`**):
   ```powershell
   & "$env:LOCALAPPDATA\Android\Sdk\build-tools\37.0.0\apksigner.bat" verify --print-certs app\build\outputs\apk\github\release\SingComfy-<version>-github-release.apk
   ```
3. Copy and rename the APK to exactly **`SingComfy.apk`** and upload it to a non-prerelease `v<version>` GitHub Release:
   ```powershell
   Copy-Item app\build\outputs\apk\github\release\SingComfy-<version>-github-release.apk $HOME\.singfx\release\SingComfy.apk -Force
   gh release create v<version> $HOME\.singfx\release\SingComfy.apk --repo WinThiha/singcomfy --title "SingComfy <version> (Android)" --generate-notes --target main
   ```

## If you made a mistake

- **Wrong notes:** edit the release on GitHub. Safe at any time.
- **Broken APK:** on the release page, delete the asset and upload a fixed `SingComfy.apk`. If people may already have the broken one, publish a new version with a higher `versionCode` and `versionName` instead.
- **Never** reuse a `versionCode`, and never sign with a different key.
