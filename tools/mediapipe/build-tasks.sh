#!/usr/bin/env bash
# Build out of tree. No dependency on the Android app's signing configuration.
set -euo pipefail
src=$1
work=$2
shift 2
here=$(cd "$(dirname "$0")" && pwd)
cv="$work/static-opencv"
mkdir -p "$cv"
cp "$here/opencv.BUILD" "$cv/BUILD.bazel"
printf '%s\n' 'workspace(name = "android_opencv")' > "$cv/WORKSPACE"
cd "$src"
base=mediapipe/tasks/java/com/google/mediapipe/tasks
export HERMETIC_PYTHON_VERSION=3.11
export CC="${CC:-$(command -v gcc)}" CXX="${CXX:-$(command -v g++)}"
for abi in "$@"; do
    test -s "$cv/$abi/sdk/native/staticlibs/$abi/libopencv_imgproc.a"
    out="$work/static-artifacts/$abi"
    mkdir -p "$out"
    if [[ "$abi" == arm64-v8a ]]; then
        targets=("//$base/core:tasks_core" "//$base/vision:tasks_vision")
    else
        targets=("//$base/core:libmediapipe_tasks_jni.so")
    fi
    bazel --output_user_root="$work/bzl" --host_jvm_args=-Xmx1480m --host_jvm_args=-XX:ActiveProcessorCount=3 --max_idle_secs=180 build \
        --jobs="${JOBS:-2}" --local_resources=memory=2100 --local_resources=cpu="${JOBS:-2}" \
        --config=android --cpu="$abi" --fat_apk_cpu="$abi" --platforms="@//third_party/android:$abi" \
        --define=ENABLE_TASKS_USAGE_LOGGING=0 --define=EXCLUDE_OPENCV_SO_LIB=1 \
        --override_repository="android_opencv=$cv" --action_env=PATH \
        --repo_env=HERMETIC_PYTHON_VERSION=3.11 --repo_env=CC --repo_env=CXX \
        --show_progress_rate_limit=45 --verbose_failures -c opt "${targets[@]}"
    if [[ "$abi" == arm64-v8a ]]; then
        install -m 0644 "bazel-bin/$base/core/tasks_core.aar" "bazel-bin/$base/vision/tasks_vision.aar" "$out/"
    else
        install -m 0644 "bazel-bin/$base/core/libmediapipe_tasks_jni.so" "$out/"
    fi
done
