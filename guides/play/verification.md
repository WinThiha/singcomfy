# Android verification record

January 1, 2027. The preparation branch starts at integration commit `033080b`. These checks use version 1.7.2, code 13, on a Linux x86-64 host. All Android builds use a local debug identity. No package in this record is suitable for submission. See the [readiness decision](../07-play-store.md) and [production signing plan](signing.md).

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

## Library and host checks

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

## Debug builds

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

## Minified Play build and bundle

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

## Physical-device and owner checks

Use the [device checklist](testing.md) before release. Verify camera quality and GPU delegate selection, CPU fallback on unsupported devices, clap timing with real hands and a microphone, headset and Bluetooth changes, audio feedback, lock and call interruptions, one-time permissions, privacy switches, low space, long-track inference and long exports. Check real websites and media only with permission. The owner's phone and installed test app were left untouched.

Test a real Play-delivered upgrade only after the owner approves the signing plan and release version. A debug update cannot prove compatibility with a GitHub release certificate. Policy publication, private contact details, Console declarations, commercial status, actual testers and third-party rights remain owner decisions.
