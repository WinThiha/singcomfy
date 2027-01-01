# Rebuilding Android MediaPipe without Tasks usage logging

This build keeps Tasks Vision **0.10.35**, Google's GPU delegates, the CPU implementation, face and hand landmarks and selfie segmentation. The same local artifacts are used in both Android flavors. The app builds from the checked-in AARs. Bazel and the NDK are required only when reproducing or replacing them.

## Why a source build

[Google's MediaPipe privacy notice](https://developers.google.com/edge/mediapipe/solutions/privacy) describes on-device input processing and a separate stream of usage metrics. The Maven core AAR contains both dummy and real loggers. Merely finding the dummy class is insufficient. In the published artifact the factory selects the reporting path, including `TasksStatsProtoLogger`, `RemoteLoggingClient` and Google Data Transport. Its POM pulls in the API, CCT backend and runtime. Removing just the transport dependencies risks runtime failures.

The [official 0.10.35 build definition](https://github.com/google-ai-edge/mediapipe/blob/v0.10.35/mediapipe/tasks/java/com/google/mediapipe/tasks/core/BUILD#L73-L112) can generate a factory for the [dummy implementation](https://github.com/google-ai-edge/mediapipe/blob/v0.10.35/mediapipe/tasks/java/com/google/mediapipe/tasks/core/logging/TasksStatsDummyLogger.java). [The build script](../../tools/mediapipe/build-tasks.sh) sets `ENABLE_TASKS_USAGE_LOGGING=0` explicitly. No upstream logging class was hand-edited.

The first native link depended on `libopencv_java4.so`, absent from its AAR. Dropping OpenCV would remove CPU code needed for image conversion. The [OpenCV recipe](../../tools/mediapipe/build-opencv.sh) builds static core and imgproc libraries and CPU feature support from upstream 4.12.0. [The Bazel override](../../tools/mediapipe/opencv.BUILD) links them into the Tasks JNI library. `EXCLUDE_OPENCV_SO_LIB=1` omits a separate Java OpenCV shared object. GPU support stays enabled. The failed dynamic build is excluded.

## Reproduction on Linux

1. Start in the SingComfy repository. Use a fresh absolute work directory outside the checkout, on a filesystem that supports symlinks, without spaces. Reserve room for source archives, all four CMake trees and Bazel output. Allow hours on small machines. Builds are CPU- and memory-intensive. Avoid running Android emulators or other large builds concurrently on a small host.
2. Use Linux x86-64 with Bash, curl, GNU tar, coreutils, binutils including readelf, zip/unzip, patch, Git, development tools and certificates. The tested toolchain used Debian 12, GCC/G++ 12.2, JDK 17, Python 3.11, Bazel 7.4.1, CMake 3.25.1 and Ninja 1.11.1. Use Android SDK platform 36, Build Tools 35.0.0 and NDK r28c (28.2.13676358). Install SDK packages under their applicable terms. Ensure `java`, `javap`, `bazel`, `python3`, `cmake`, `ninja`, `gcc` and `g++` are on PATH.
3. Point `ANDROID_HOME` to the SDK and `ANDROID_NDK_HOME` to r28c. Set `ANDROID_NDK_ROOT` to the same directory if required by the host SDK. Use a JDK that can validate the upstream download endpoints. Bazel retrieves transitive archives specified by the release workspace. Do not substitute unverified source mirrors, cached third-party AARs or arbitrary native binaries.
4. Run the following from the repository root. Choose a new path each time. `JOBS` defaults to 2. Lower it if necessary.

```bash
work="$HOME/singcomfy-mediapipe-0.10.35"
JOBS=2 tools/mediapipe/rebuild.sh "$work"
sha256sum "$work"/output/*.aar
```

[rebuild.sh](../../tools/mediapipe/rebuild.sh) verifies both source digests before extracting the archives and appends the Android SDK, NDK and C++ toolchain declarations to the extracted WORKSPACE. Android API 21 here is the native toolchain baseline. The application minimum remains API 29. The script builds the official Tasks Core and Vision AAR targets for ARM64 and the corresponding JNI target for each additional ABI. To resume an interrupted build in the same verified directory, pass the remaining ABIs, for example `tools/mediapipe/rebuild.sh "$work" armeabi-v7a x86`. All four outputs are required at packaging time.

| Pinned input | SHA-256 |
| --- | --- |
| [MediaPipe v0.10.35](https://codeload.github.com/google-ai-edge/mediapipe/tar.gz/refs/tags/v0.10.35) | `6b0e8490ab7f0f783937d4b25486cff469431adfe05c6f0217a5e63f68532113` |
| [OpenCV 4.12.0](https://codeload.github.com/opencv/opencv/tar.gz/refs/tags/4.12.0) | `44c106d5bb47efec04e531fd93008b3fcd1d27138985c5baf4eafac0e1ec9e9d` |
| [Bazel Linux x86-64 7.4.1](https://github.com/bazelbuild/bazel/releases/tag/7.4.1) | `c97f02133adce63f0c28678ac1f21d65fa8255c80429b588aeeba8a1fac6202b` |

## Inspect before replacing

Both flavors use [the same pinned local archives](../../app/build.gradle.kts#L87). The pre-build check fails on missing or changed files. Dependency resolution also rejects the published MediaPipe group and Google Data Transport. Local AARs lack Maven metadata, so the app [declares the Java support libraries explicitly](../../app/build.gradle.kts#L148).

| Archive | SHA-256 |
| --- | --- |
| [Tasks Core 0.10.35, four ABIs](../../app/libs/tasks-core-0.10.35-nolog.aar) | `d3238f06a889d621e215d5735622f8e84d237e2ab355840e12bf547149a9b043` |
| [Tasks Vision 0.10.35](../../app/libs/tasks-vision-0.10.35.aar) | `e2f0e0b63dea220d0424802fbbd4050dfb3b19c616b969c48f12d6c49cf94cde` |

[pack.py](../../tools/mediapipe/pack.py) checks the archive member list, reviews actual JVM bytecode using javap, scans uncompressed Java class files and native binaries for reporting markers, checks ELF CPU identity, system dependencies, EGL/GLES, common network imports and every load segment. It then combines all four ABIs, ordering the core entries and normalizing ZIP member timestamps. It preserves the source-built Vision AAR. Use the verification steps even after a successful compile.

```bash
python3 tools/mediapipe/pack.py "$work/static-artifacts" "$work/checked"
cmp "$work/checked/tasks-core-0.10.35-nolog.aar" "$work/output/tasks-core-0.10.35-nolog.aar"
unzip -p "$work/output/tasks-core-0.10.35-nolog.aar" classes.jar > "$work/core.jar"
javap -classpath "$work/core.jar" -c -p com.google.mediapipe.tasks.core.logging.TasksStatsLoggerFactory
javap -classpath "$work/core.jar" -c -p com.google.mediapipe.tasks.core.logging.TasksStatsDummyLogger
```

- The factory must call `TasksStatsDummyLogger.create`. All eight void reporting callbacks must consist of a single return. The interfaces and snapshot value object remain legitimate. In this build the source core classes JAR digest was `29afcce44290984a4414d92247b35d946ee8a765eda2fb08611cf9f113ae20d3`. The previously published version's was `ed93fb00abb8f83dfc5657ce9d9f39fda7dfcb8fb69ab076305c9d8b5477de90`. Vision matched the corresponding Maven Vision file byte for byte. The implementation difference is in Core.
- [notices.py](../../tools/mediapipe/notices.py) reads the actual Bazel external tree, OpenCV, MediaPipe and NDK r28c notices. Review and carry forward `output/MediaPipe.txt` to [the notice asset](../../app/src/main/assets/notices/MediaPipe.txt). The ONNX notice is separate, sourced from Microsoft's [license](https://github.com/microsoft/onnxruntime/blob/v1.28.0/LICENSE) and [ThirdPartyNotices.txt](https://github.com/microsoft/onnxruntime/blob/v1.28.0/ThirdPartyNotices.txt) with whitespace normalized. Both can be read under About SingComfy → Camera and AI licenses. Recheck native, header-only, Java and model grants with every update.
- Compare the AARs with [the local dependencies](../../app/libs) and the digests in [Gradle](../../app/build.gradle.kts). Do not update pins to make an unexplained mismatch pass. Check the expanded JARs, per-ABI ELF payloads and compiler inputs. A repeated packaging step is deterministic for identical inputs. A fresh compiler, workspace path, compression library or transitive toolchain can change binary bytes. Independent byte-for-byte reproduction across machines has not been established.
- Confirm the deployed DEX, merged manifest and runtime dependency graph contain no transport backend, scheduling service, receiver or telemetry implementation. Verify the minified build too. See [the verification record](verification.md). Keep the [framework JNI rules](../../app/proguard-rules.pro) consistent with [upstream](https://github.com/google-ai-edge/mediapipe/blob/v0.10.35/mediapipe/java/com/google/mediapipe/framework/proguard.pgcfg).
- Run [VisionTasksTest](../../app/src/androidTest/java/com/singcomfy/app/recorder/VisionTasksTest.kt) with a synthetic frame. Check face tracking and segmentation, the GPU delegate, fallback and clap checks on physical phones with real sensors before release. System library linkage alone cannot demonstrate camera or GPU behavior.

## Deferred delivery and limits of proof

The public GitHub 1.7.2 manifest includes Data Transport backend discovery, a job scheduler service and an alarm receiver. Treat upgrades as different from fresh installs. A previous version may have recorded metrics, created an app-private event database, registered scheduled work or already transmitted reports. The new dependency omits the producer, transport code and components. It does not delete legacy private data, revoke anything already transmitted or cancel every job on the device. Reintroducing a transport SDK later warrants a migration review before allowing it to process old storage.

On an isolated upgrade device, inspect package-scoped services, scheduled jobs, alarms and database **names** before and after the update. Check idle, connectivity changes, charging, process restart and reboot. Use a synthetic camera test without web navigation, lyrics, model requests or update traffic when distinguishing reporting paths. Never export real user content. Static inspection of bytecode and ELF imports is limited. It cannot rule out dynamic loading, system diagnostics, website traffic or every future runtime path. [WebView crash reporting](https://developer.android.com/develop/ui/views/layout/webapps/webview-privacy) and [external requests](data-safety.md) are separate from MediaPipe usage logging.
