---
name: singcomfy-release
description: Release SingComfy for Android (GitHub APK CD and optional Play AAB), Desktop (Windows & Linux CD), and Website/Donation QRs. Use when the user asks to cut a release, bump versions, tag/push a release, or update hosted donation QR assets.
---

# SingComfy Release Procedure

Follow this checklist whenever cutting a SingComfy release. Never read, print, or commit `keystore.properties` or signing key files.

## 1. Clarify Scope & Version Numbers

Confirm with the user (unless already specified):
- **Targets:** Android (`github` APK), Android (`play` AAB), Desktop (Windows & Linux), and/or Website (`docs/`).
- **Version bumps:**
  - **Android** (`app/build.gradle.kts`): increment `versionCode` by `+1` and bump `versionName` (`MAJOR.MINOR.PATCH`), e.g. `1.2.2` → `1.2.3`. Also update `"softwareVersion"` in `docs/index.html` to match.
  - **Desktop** (`desktop/package.json`): bump `"version"`, e.g. `0.2.1` → `0.2.2`.

## 2. Pre-flight Checks

1. Verify branch and working tree:
   ```powershell
   git rev-parse --abbrev-ref HEAD
   git status --short
   ```
   Releases should be cut from `main` with no unintended uncommitted edits.
2. Run targeted checks for the targets being released:
   - **Android:** `.\gradlew.bat :app:compilePlayDebugKotlin :app:compileGithubDebugKotlin --console=plain`
   - **Desktop:** `Push-Location desktop; npx tsc --noEmit; Pop-Location`
3. Verify Play-flavor safety if Android UI changed: ensure no Live FX, self-updater, or in-app donation UI/links leak into `app/src/play/`.

## 3. Bump Versions & Commit

1. Apply version edits:
   - Android: `app/build.gradle.kts` (`versionCode`, `versionName`) and `docs/index.html` (`softwareVersion`).
   - Desktop: `desktop/package.json` (`version`).
2. Commit and push to `main`:
   ```powershell
   git add app/build.gradle.kts desktop/package.json docs/index.html
   git commit -m "Release Android v<androidVer> & Desktop v<desktopVer>"
   git push origin main
   ```
   *(Adjust files and commit message when releasing only one platform.)*

## 4. Trigger Automated CD via Tags

Confirm the exact tag name(s) with the user if not already approved, then push:

- **Android (`github` APK):**
  ```powershell
  git tag v<androidVer>
  git push origin v<androidVer>
  ```
  Triggers `.github/workflows/android-release.yml`: decodes signing secrets (`ANDROID_KEYSTORE_BASE64`, `ANDROID_STORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`), builds signed `SingComfy.apk`, verifies its cert, publishes the latest GitHub Release, and dispatches `deploy-pages.yml` on `main`.

- **Desktop (Windows & Linux):**
  ```powershell
  git tag desktop-v<desktopVer>
  git push origin desktop-v<desktopVer>
  ```
  Triggers `.github/workflows/desktop-release.yml`: builds Windows x64 (`.exe`, `.zip`), Linux x64 (`.deb`, `.rpm`, `.AppImage`), and Linux arm64 (experimental), publishes the GitHub Release, and dispatches `deploy-pages.yml` on `main`.

- **Android (`play` AAB — optional, manual Play Console upload):**
  ```powershell
  .\gradlew.bat bundlePlayRelease
  ```
  Output: `app\build\outputs\bundle\playRelease\app-play-release.aab` (upload in Google Play Console per `guides/07-play-store.md`).

- **Website / Hosted Donation QRs only:**
  - Update `docs/donate/config.json` and/or `docs/donate/*.png` (bump `?v=` query strings in `config.json` and `docs/index.html` static fallback).
  - Push to `main` — `.github/workflows/deploy-pages.yml` deploys automatically, and both Desktop and Android (`github`) apps pick up updated QRs without a new app release.

## 5. Post-Release Verification

1. Check GitHub Actions runs:
   ```powershell
   gh run list --limit 5
   ```
   Confirm `Android Release (GitHub APK)`, `Desktop Release (Windows & Linux)`, and `Deploy Website (GitHub Pages)` all complete with `success`.
2. Verify live releases and website links:
   ```powershell
   gh release list --limit 5
   (Invoke-WebRequest -Uri "https://winthiha.github.io/singcomfy/?t=$(Get-Date -UFormat %s)" -Headers @{"Cache-Control"="no-cache"} -UseBasicParsing).Content -split "`n" | Where-Object { $_ -match "desktop-v|softwareVersion|SingComfy-Setup" } | Select-Object -First 8
   ```
3. Report the release URLs, workflow run IDs, and verified live website versions to the user.
