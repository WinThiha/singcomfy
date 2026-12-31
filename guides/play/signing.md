# Keep GitHub installs upgradable

**Recommended owner decision**. Keep `com.singcomfy.app` for both release channels. During Play App Signing enrollment, supply the existing GitHub app-signing key through Google's protected enrollment process and register a separate Play upload key. First establish that the owner controls the matching key and accepts Google holding a copy. Do this before distributing even a closed test to existing GitHub users. [Android's signing guide](https://developer.android.com/studio/publish/app-signing) and [Play App Signing](https://support.google.com/googleplay/android-developer/answer/9842756?hl=en) describe multi-store signing and enrollment.

## Evidence from public releases

The public APK files were downloaded on December 31, 2026. Their SHA-256 digests matched the GitHub release metadata. Android Build Tools 35.0.0 `apksigner verify --print-certs` verified their signatures, and `aapt2 dump badging` returned the package and version. No private key material was used.

| Published artifact | Package | Version code | File SHA-256 |
| --- | --- | ---: | --- |
| [GitHub 1.7.2](https://github.com/WinThiha/singcomfy/releases/tag/v1.7.2) | `com.singcomfy.app` | 13 | `c7729f009c798dc5a13deb3159b2b4915be918acc3c626645bd3a5492f291326` |
| [GitHub 1.5.0](https://github.com/WinThiha/singcomfy/releases/tag/v1.5.0) | `com.singcomfy.app` | 9 | `62e86e233ae00cf1b1d852344aee59c66d826f1fc36ab3ec60db93a588d06b5f` |

Both public APKs have this **signer certificate SHA-256**.

```text
91d1c2775e2f870c72adb9c4d8b5cfbeac1e4dfcc39ecc159cbda86cdb838999
```

Compare it with the **app signing certificate** in Play Console and a Play-delivered APK. The upload certificate authenticates submissions. A match against that certificate alone says nothing about what Android will install. The current owner key, any Console enrollment, package registration, key rotation history and track codes have not been inspected.

## Release sequence

1. Confirm which developer account owns the package and check its [Android developer verification](https://developer.android.com/developer-verification) status for both Play and direct distribution. Verify the latest public GitHub release, every Play track and any unpublished builds already in circulation.
2. [Gradle](../../app/build.gradle.kts#L22) currently targets API 36 with minimum API 29, code 13 and name 1.7.2. Both [flavors](../../app/build.gradle.kts#L32) use the same release ID. Allocate one monotonically increasing sequence across both channels. Use at least 14 for the next build if 13 is still the maximum, with a new user-visible version. Never reuse a Play code. A newer GitHub sideload can leave Play unable to update that device until a higher eligible Play code exists. See [versioning](https://developer.android.com/studio/publish/versioning).
3. Owner only, verify key custody and secure recovery, choose to provide the existing app-signing key in the official Play flow, then compare the resulting public fingerprint above. Keep using that app-signing key for direct GitHub APKs. A new Google-generated app-signing key would break the simple upgrade path. Rotation and signing lineages need separate device testing.
4. The [existing signing block](../../app/build.gradle.kts#L38) selects one signing configuration for both release flavors. Before release, arrange isolated signing inputs for the owner-controlled Play upload and GitHub signing jobs. Never replace the GitHub signing identity with an upload-only identity. Do not pass private files through chat or commit them.
5. Only the owner should build the production `bundlePlayRelease` with the approved upload configuration. Expect `app/build/outputs/bundle/playRelease/app-play-release.aab`. Do not submit any artifact from the local verification run. [Debug builds](../../app/build.gradle.kts#L48) share `com.singcomfy.app.debug` and can replace each other when signed alike. The local debug-signed release keeps the real package ID with a different certificate. Testing it over a public install cannot prove upgrade compatibility.
6. Test with a Play-delivered internal or closed track APK on an isolated device. [Internal app sharing](https://support.google.com/googleplay/android-developer/answer/9844679?hl=en) re-signs packages with a test key. Do not use that channel to establish certificate continuity. [Update eligibility](https://developer.android.com/google/play/app-updates) also depends on store library membership, country, device, testing eligibility, version and installer rules. Matching IDs and keys do not guarantee automatic conversion to Play updates.

## Data and feature checks before roll-out

- Start with a public GitHub install on a spare device. Save a test bookmark, key, playlist, route profile, local lyrics, instrumental and MP4 from material you own where supported. Finish all exports before updating. Use fictitious data. Keep independent copies of valuable media.
- Enroll the test account, install the higher-code Play build over the existing package, and verify no uninstall or reset was required. Confirm settings, file grants, lyrics, stems, [song memory](../../app/src/main/java/com/singcomfy/app/dsp/SongMemoryStore.kt#L45), profiles, playback and recording visibility. Check both newly granted and denied permissions. Recheck legacy caches and scheduled jobs. Do not rely on backup to migrate private data. [Cloud and transfer exclusions](../../app/src/main/res/xml/data_extraction_rules.xml#L3) are intentional.
- The older public APK included Live FX. This integration has removed it from both Android builds. Explain that change to existing users. [GitHub](../../app/src/github/AndroidManifest.xml#L4) can scan videos and install user-approved updates. [Play](../../app/src/play/java/com/singcomfy/app/FlavorFeature.kt#L13) uses individual video selection and Play updates. Losing broad video access may require selecting a file again. A recording from another installation may remain in Movies while being inaccessible to the app until picked.
- Test a higher-code GitHub APK over the test Play build separately if that path will be supported. Check package installer prompts and update ownership. Document any platform restriction. Both channels replace the same app and share its data, so communicate feature changes before users switch.

If the signing identity cannot be preserved, decide whether to use a distinct Play ID and support both installs. A new ID starts a separate private data store. Keeping the existing ID with an unrelated certificate generally requires uninstalling the existing app and risks losing private data. Stop and plan explicit migration before choosing either route.
