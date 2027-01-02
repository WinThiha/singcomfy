# Android verification record

January 1, 2027. The preparation branch starts at integration commit `033080b`. The original Linux checks below use version 1.7.2, code 13. The Windows follow-up supersedes the original optimized artifacts. All Android builds use a local debug identity. No package in this record is suitable for submission. See the [readiness decision](../07-play-store.md) and [production signing plan](signing.md).

## Windows follow-up and Android runtime

The transferred commit was `230f504`, 22 commits after integration. Both tracked AAR hashes matched the [source build record](mediapipe.md). Home used JDK 21 and WHPX with dedicated Android 16 API 36 x86-64 Google APIs emulators. Android reported 16,384-byte pages, airplane mode enabled and no active default network. The API 37 emulator stopped during boot before installation. The physical phone run below used a separate installation.

**Upgrade.** A scratch Play debug build of `033080b` with release signing configuration omitted launched offline. Running both CPU vision tests against it created a Google Data Transport job and the database names `com.google.android.datatransport.events` and `com.google.android.datatransport.events-journal`. Installing the updated Play APK in place preserved SHA-256 hashes of a synthetic pitch preference and timed lyric file, including after relaunch. This checks file continuity only.

The scheduled job survived replacement. Android reported `Ready: false`, `comp=false` and unsatisfied connectivity for the old JobInfoSchedulerService. No corresponding alarm was observed. Both database filenames remained. Only names were checked. No stored payload was read or deleted. The old service is absent from the new package. This offline check cannot establish behavior after a downgrade or network reconnection. Review retention before publishing the privacy answers.

**Release regression.** The original R8 output retained JNI methods but failed to initialize MediaPipe Graph. The stack-based Flogger lookup threw `IllegalStateException: no caller found on the stack for: E3.c`. Commit `ef1bbf4` preserves Flogger. The same Android app_process probe then constructed Graph and initialized ONNX 1.28.0 with telemetry disabled using optimized APK classes and extracted x86-64 libraries. This is a class-loading and JNI check outside the app UI.

**Debug APKs.** Both passed apksigner verification and 16 KB zipalign checks. Commit `f6692ef` exposes position and seeking on the preview waveform. Mixer tests exercise that control and the current Layout tray. The WebView fixture serves HTML through an intercepted HTTPS navigation so the exact-origin message channel operates on a committed page. The synthetic worklet and fallback tests retain the signal and timing assertions.

| Home debug APK | Bytes | SHA-256 |
| --- | ---: | --- |
| Play | 262,885,195 | `e015f5291eb3f56ef11241ddc647c6e45b67d6b5d1822b18330602e406a8e570` |
| GitHub | 263,065,998 | `6d31741c479af91c65fe6b9dee6b993c79d36488c86ead59206c3ecc86d5efa2` |

**Calibration retry.** Controlling the Compose clock (`7b26570`) and waiting for the countdown frame (`ff17fc5`) exposed an intermittent failure on both flavors. After Retry the controls disappeared but the old error and idle camera prompt remained. A quick retry can return the running flag to true before the parent effect observes false. Commit `1c6677b` adds a distinct attempt number to the effect key. Ten consecutive focused GitHub checks passed after the fix.

**Page size on upgrade.** The old x86-64 ONNX JNI library had 4 KB alignment. After updating from that build, Android reported `pageSizeCompat=4` and displayed an ELF compatibility warning. On a second, fresh API 36 emulator the same updated debug APK and the optimized Play APK launched without a warning and reported `pageSizeCompat=0`. All 24 libraries in each rebuilt debug APK passed the 16 KB ELF check. Recheck upgrades on Play-delivered builds before rollout. Avoid clearing user data to work around this warning.

**Permissions.** On the updated Play debug app, the Sing tab showed the synthetic key of +2. Rec displayed the disclosure. Denying camera and granting one-time microphone access produced audio-only preview. Android AppOps reported CAMERA ignored and RECORD_AUDIO running in preview, then a completed audio interval after Home. This emulator had no host audio input.

**Emulator limits.** After the retry fix the 3 GB emulator passed the 26 Play tests without the separation model. Android then recorded a LOW_MEMORY kill at 1.5 GB RSS during the separate inference test. The GitHub run was interrupted by an Android system crash. Previous successful emulator runs do not rule out memory problems on low-RAM hardware.

**Rebuilt Play artifacts at `1c6677b`.** Debug signing only. The 14 JVM tests per flavor, APK signature and alignment, bundle signature and bundletool 1.18.3 validation passed. Both artifacts contained 24 native libraries with minimum ELF LOAD alignment of 16,384 bytes. The bundle specified PAGE_ALIGNMENT_16K. All 86 locally generated split APKs passed 16 KB zipalign. All 24 split libraries matched their bundle counterparts by SHA-256.

| Home optimized output | Bytes | SHA-256 |
| --- | ---: | --- |
| Play APK | 192,912,637 | `bbc16fb3e5b235dab189ffd9f55a5ab56b0a0b9f0edc888e23e680de800527f5` |
| Play AAB | 87,057,939 | `91013cca1aa71b547f1c53beb7a90ba36997ca3d31e07d0fadc1ea4e48a154ec` |

## Physical phone results at `1c6677b`

Both flavors passed all 27 Android tests on an ARM64 phone running API 37 with 4,096-byte pages. No tests were skipped. The phone run checks a different CPU and page size from the 16 KB emulator.

A disposable source archive used the same app and test sources with only the debug application ID suffix and label changed to isolate the installation. Both test APKs targeted `com.singcomfy.app.qa1c6677b`. Play ran first. GitHub replaced only that QA package. The test runner and QA package were removed afterwards. The existing SingComfy Debug app retained its version, first-install time and last-update time.

| Phone check | Play | GitHub |
| --- | ---: | ---: |
| Instrumentation without the optional model | 26/26 in 53.25 s | 26/26 in 52.13 s |
| Verified model processing silence | 1/1 in 14.04 s | 1/1 in 13.96 s |
| Highest observed inference process VmHWM | 1,479,096 KiB | 1,477,236 KiB |

The first group covered 15 mixer and calibration checks, two recorder consent checks, cancellation of a pending gallery copy, two CPU vision checks, both WebView audio paths, three model and lyrics consent or deletion checks, and ONNX initialization. The camera calibration retry also passed three further focused runs. All media was synthetic. Camera, microphone and broad media permissions remained ungranted. No QA Data Transport job, alarm or database directory was observed after testing.

The [inference test](../../app/src/androidTest/java/com/singcomfy/app/dsp/OfflineRuntimeTest.kt#L22) ran separately after each consent test group. The pinned model was staged locally and its SHA-256 checked on the phone. All 3,145,728 outputs were finite. The memory figures cover the test process, including Android and ONNX. A single silent input cannot establish full-track speed, audio quality or safe operation on devices with less memory. The emulator kill remains relevant.

An additional Android `app_process` probe in the QA sandbox used the optimized Play APK's DEX files and ARM64 libraries. MediaPipe Graph construction and ONNX 1.28.0 initialization with telemetry disabled both succeeded. The optimized package was not installed over the user's app. A Play-delivered upgrade and real camera, microphone and headset checks remain separate.

## Repeating the checks

Use JDK 17, Gradle 8.11.1, Android SDK 36 and Build Tools 35.0.0. Run the commands from the repository root. The app's [debug signing switch](../../app/build.gradle.kts#L12) skips the release signing properties. Keep the switch on **every** invocation for this exercise.

```bash
sh ./gradlew -PsignWithDebug :app:verifyMediaPipe \
    :app:compilePlayDebugKotlin :app:compileGithubDebugKotlin \
    :app:testPlayDebugUnitTest :app:testGithubDebugUnitTest \
    :app:compilePlayDebugAndroidTestKotlin :app:compileGithubDebugAndroidTestKotlin
sh ./gradlew -PsignWithDebug :app:assemblePlayDebug :app:assembleGithubDebug \
    :app:assemblePlayDebugAndroidTest :app:assembleGithubDebugAndroidTest
sh ./gradlew -PsignWithDebug :app:assemblePlayRelease :app:bundlePlayRelease
for cfg in playDebugRuntimeClasspath githubDebugRuntimeClasspath playReleaseRuntimeClasspath; do
    sh ./gradlew -PsignWithDebug :app:dependencies --configuration "$cfg"
done
```

## Original Linux library and host checks

- [MediaPipe source build](mediapipe.md) passed the archive checks twice. Both pairs of AARs were byte-identical and the regenerated notice file matched the app asset. The factory invokes the dummy logger. All eight reporting callbacks contain a single return. The Gradle build uses both pinned files in each distribution.
- Each JNI library below has the correct ELF CPU, 16 KB-compatible load segments and Android system dependencies only, including EGL and GLES. The [verification tool](../../tools/mediapipe/pack.py) found no known reporting markers or common direct socket imports. Those checks cannot establish that all device, web or system activity is private.

| MediaPipe JNI architecture | SHA-256 |
| --- | --- |
| arm64-v8a | `0653bffda78c900a6e7977411ab698f60aa08988f470a2258b8d627a8072227a` |
| armeabi-v7a | `62d14ffb73d2b039c4d8762984d33c787c4c67d1b64c7a3ae1e7ade429482773` |
| x86_64 | `c570945ccdc96efc0f266ddb1715bbe4e38f29596916173ce4a7eb6e6ae84a72` |
| x86 | `f1549708501729ef533b51c750b10d7e97d5b1c463a1f4deb5ef64c8d8e258ff` |

- [Model and license evidence](models-and-lyrics.md) includes byte comparisons for the three camera assets and the optional separation model. The host ran the pinned model on silence with ONNX Runtime 1.28.0 and diagnostics disabled. All 3,145,728 output values were finite. No song, personal recording or provider lyrics were needed.
- A host JavaScript harness ran the [pitch and vocal processors](../../app/src/main/assets/web_dsp_worklet.js) for 12,800 frames each with finite outputs. With simulated browser objects, the [bridge](../../app/src/main/assets/web_dsp_bridge.js) rejected insecure documents, subframes and a replayed connection. The worklet and fallback paths passed checks for controls, stereo blocks, timestamps, pause and resume. This harness does not exercise real browser scheduling or third-party websites.

## Original Linux debug builds

Both flavors compiled with the local libraries. All **14 JVM tests passed per flavor** across six suites, with no failures, errors or skips. Coverage includes the existing Studio Mixer tests, partial downloads, content integrity, LRCLIB backoff, recording-cache isolation and expiry, browser messages and links. Both instrumentation APKs also built. Building a test APK does not execute the tests.

| Build under `app/build/outputs/apk/` | Bytes | SHA-256 of this local build |
| --- | ---: | --- |
| `play/debug/SingComfy-1.7.2-play-debug.apk` | 261,053,265 | `c2aeb48fd56d9c9df5d3be10d83bae03affce372b9d1a85886c754f9f4d28773` |
| `github/debug/SingComfy-1.7.2-github-debug.apk` | 261,234,000 | `b2d64226bfc7bdb35ad3e91e4f22efcd3258243590e80e6a7174c17aa9d0de0c` |

Both identify as `com.singcomfy.app.debug`. They can replace one another when signed alike. Keep them off a phone that is still running another test. Local debug certificates and packaging timestamps can change these hashes on a rebuild.

For each APK, set `apk` to the built file and inspect the installed code paths with the Android SDK tools.

```bash
apksigner verify "$apk"
zipalign -c -P 16 4 "$apk"
apkanalyzer manifest print "$apk"
for logger in TasksStatsLoggerFactory TasksStatsDummyLogger; do
    apkanalyzer dex code --class "com.google.mediapipe.tasks.core.logging.$logger" "$apk"
done
```

- Both signatures and alignments passed. The complete decompiled factory and dummy class instructions matched across the two debug packages. The factory selects the dummy logger and all eight reporting methods contain only `return-void`. No real Tasks reporting logger, RemoteLoggingClient, Data Transport, Clearcut, Firebase or Google Mobile Ads implementation markers were found in the eleven DEX files of either APK.
- Each APK contained 24 native libraries. For each of the four ABIs, these are MediaPipe Tasks JNI, ONNX Runtime and its JNI binding, AndroidX graphics path and the CameraX image processing and surface JNI utilities. Checked every ELF load segment with `readelf -lW` and each uncompressed library's ZIP data offset for 16 KB alignment. The bundled camera models, JavaScript and notice assets matched the sources. Neither APK included an ONNX model.
- Manifest inspection confirmed target 36, optional camera, autofocus and microphone hardware, disabled backup and cleartext, the WebView usage opt-out, and private recording file providers. Both include microphone and camera permissions, audio library access, legacy read access through API 32, playback and export services, and the dataSync permission through API 34. No Live FX, projection, accessibility or reporting components were found. Only GitHub included the updater, its provider, package installation and broad video permissions.

## Original Linux minified Play build and bundle

The debug-signed release APK and bundle both built with R8, resource shrinking and the release lint gate. The package is `com.singcomfy.app`. These artifacts use a **test certificate**. Do not upload them or try to install them over a public GitHub APK.

| Local output under `app/build/outputs/` | Bytes | SHA-256 |
| --- | ---: | --- |
| `apk/play/release/SingComfy-1.7.2-play-release-debugsigned.apk` | 192,814,333 | `4f96ababc7cc0f8a039a377a4172e8978526c485e85b6e9094bc861d45471943` |
| `bundle/playRelease/app-play-release.aab` | 87,025,126 | `1b3639d19f3a9de29620fe771be88cf1d4a332c2e44ab6ae943820d62af8e807` |

- `apksigner verify` for the APK, `jarsigner -verify` for the AAB and bundletool 1.18.3 validation passed. Both packaged manifests preserved the Play exclusions and service types. Both had two DEX files and all 24 aligned native libraries. The license texts, vision models and web scripts matched the sources.
- The runtime dependency reports for Play debug, Play release and GitHub debug contained no unresolved dependencies, published Tasks packages, Google Data Transport, Clearcut, Firebase, Google Mobile Ads or Google Analytics dependencies. Local AARs are checked separately. A second project with a deliberately changed copy of the Vision archive failed `verifyMediaPipe` as intended.
- The release R8 mapping preserved the native framework entry points including Graph, Packet, PacketCreator, MediaPipeException, the serialized message class and ONNX Runtime classes. The mapping showed the dummy constructor being inlined. The usage report showed removal of the factory and eight empty reporting callbacks. The two release DEX files had none of the reporting markers above. Absence of a class name after obfuscation alone would be weak evidence.
- The bundle configuration specifies `PAGE_ALIGNMENT_16K`. Generated an unsigned local universal APK and a default split set with bundletool for inspection. The universal APK passed the same content and alignment checks. All 86 split APKs passed `zipalign -c -P 16 4`. Each of the four ABI splits contained six uncompressed native libraries at 16 KB offsets, byte-identical to the checked ELF files in the AAB.
- Bundletool estimated compressed downloads of 28.92 to 28.96 MB for ARM64, 26.90 to 26.94 MB for 32-bit ARM, 31.94 to 31.99 MB for x86-64 and 32.10 to 32.14 MB for x86. These decimal estimates exclude the optional model. Check the final Play-generated sizes, device splits and app signing certificate in Console.

To repeat locally, set `bundletool` to the bundletool JAR path and use a new output directory. These commands need no production signing material.

```bash
bundle=app/build/outputs/bundle/playRelease/app-play-release.aab
out=$(mktemp -d)
java -jar "$bundletool" validate --bundle="$bundle"
java -jar "$bundletool" dump config --bundle="$bundle"
java -jar "$bundletool" dump manifest --module=base --bundle="$bundle"
java -jar "$bundletool" build-apks --bundle="$bundle" --output="$out/default.apks"
java -jar "$bundletool" build-apks --bundle="$bundle" --output="$out/universal.apks" --mode=universal
java -jar "$bundletool" get-size total --apks="$out/default.apks" --dimensions=ABI
unzip -q "$out/default.apks" 'splits/*.apk' -d "$out"
for split in "$out"/splits/*.apk; do zipalign -c -P 16 4 "$split" || exit 1; done
```

## Version 1.8.0 (code 14) pre-submission verification

January 2, 2027, commit `11ffd14` (after `033080b`..`d5558fd`). Reviewed by Astra (`gpt-6.3-astra`, `high`, 3 rounds, Round 3 verdict `APPROVE`; `R1-01`..`R1-06` resolved with zero P0/P1 regressions).

- **Checks passed on `11ffd14`:** `git diff --check`, `:app:verifyMediaPipe`, `:app:compilePlayDebugKotlin`, `:app:compileGithubDebugKotlin`, `:app:testPlayDebugUnitTest`, `:app:testGithubDebugUnitTest`, and `:app:bundlePlayRelease -PsignWithDebug` (including `lintVitalPlayRelease` and `minifyPlayReleaseWithR8`, 1 m 51 s).
- **On-device GPU export benchmarks (ARM64 API 37 phone, `00149159N000424`):**
  - `SPLIT` (102.4 s take, 3,072 frames): 27.2 s GPU video (`glMs=6.5 s`, `segMs=0`) + 15.3 s audio = **42.6 s total** (~113 fps video).
  - `CORNER_PIP` (91.3 s take, 2,738 frames): 24.5 s GPU video (`specMs=0.4 s`, `glMs=7.7 s`, `segMs=0`) + 13.5 s audio = **38.1 s total** (~112 fps video).
  - `FLOATING_CARD` completed on-device; live Review FX, R1-01..R1-06 fixes (mask/backdrop orientation, drag gestures, Save tap-through guard, landscape watermark width) verified on `192.168.100.3:36175`.
- **Debug-signed `1.8.0` Play AAB audit (do NOT upload):** `83,900,205` bytes, SHA-256 `1043cdd4de26f4670688c950442310d6577f14ebc07a9d51fb96ac849dba83eb`.
  - Merged manifest: `com.singcomfy.app`, `versionCode=14`, `versionName=1.8.0`, `minSdk=29`, `targetSdk=36`, `allowBackup=false`, `usesCleartextTraffic=false`, `WebView.MetricsOptOut=true`. No `READ_MEDIA_VIDEO`, accessibility, overlay, package installer, `AD_ID`, or capture FGS permissions.
  - Archive contents: 24 native libraries (4 ABIs), 0 bundled `.onnx`, 2 vision assets (`hand_landmarker.task`, `selfie_segmenter.tflite`; `face_landmarker.task` removed), 2 DEX files, **0** telemetry/ad marker hits (`datatransport`, `RemoteLoggingClient`, `TasksStatsRealLogger`, `play.core`, `firebase`, `google.ads`, `AD_ID`).
- **Play Store graphics staged:** [icon-512x512.png](assets/icon-512x512.png) (512x512 RGBA PNG, 298 KB) and [feature-1024x500.png](assets/feature-1024x500.png) (1024x500 RGB PNG without alpha, 570 KB).
- **Local doc links:** 177 checked, 0 broken.

## Physical-device and owner checks

Use the [device checklist](testing.md) before release. Verify camera quality and GPU delegate selection, CPU fallback on unsupported devices, clap timing with real hands and a microphone, headset and Bluetooth changes, audio feedback, lock and call interruptions, one-time permissions, privacy switches, low space, long-track inference and long exports. Check real websites and media only with permission.

Test a real Play-delivered upgrade only after the owner approves the signing plan and release version. A debug update cannot prove compatibility with a GitHub release certificate. Policy publication, private contact details, Console declarations, commercial status, actual testers and third-party rights remain owner decisions.
