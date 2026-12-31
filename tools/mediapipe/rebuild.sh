#!/usr/bin/env bash
# Arguments are a fresh, dedicated, absolute build directory (outside the
# application) and optionally a list of ABIs for an interrupted rebuild.
set -euo pipefail
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK root}"
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the NDK r28c root}"
work=${1:?Pass a new absolute build directory without spaces}
[[ "$work" = /* && "$work" != *" "* ]] || exit 2
shift
here=$(cd "$(dirname "$0")" && pwd)
mp="$work/mediapipe-0.10.35"
cv="$work/opencv-4.12.0"
if [[ $# == 0 ]]; then
    mkdir "$work"
    cd "$work"
    curl --proto '=https' --proto-redir '=https' --retry 3 -fLsS \
        https://codeload.github.com/google-ai-edge/mediapipe/tar.gz/refs/tags/v0.10.35 -o mediapipe.tar.gz
    curl --proto '=https' --proto-redir '=https' --retry 3 -fLsS \
        https://codeload.github.com/opencv/opencv/tar.gz/refs/tags/4.12.0 -o opencv.tar.gz
    sha256sum -c <<'CHECKSUMS'
6b0e8490ab7f0f783937d4b25486cff469431adfe05c6f0217a5e63f68532113  mediapipe.tar.gz
44c106d5bb47efec04e531fd93008b3fcd1d27138985c5baf4eafac0e1ec9e9d  opencv.tar.gz
CHECKSUMS
    tar -xf mediapipe.tar.gz
    tar -xf opencv.tar.gz
    cat >> "$mp/WORKSPACE" <<'REPOSITORIES'

android_sdk_repository(name = "androidsdk", api_level = 36, build_tools_version = "35.0.0")
android_ndk_repository(name = "androidndk", api_level = 21)
bind(name = "android/crosstool", actual = "@androidndk//:toolchain")
REPOSITORIES
    set -- arm64-v8a x86_64 armeabi-v7a x86
fi
grep -q 'Pkg.Revision = 28.2.13676358' "$ANDROID_NDK_HOME/source.properties"
(cd "$mp" && bazel --version | grep -Fx 'bazel 7.4.1')
"$here/build-opencv.sh" "$cv" "$work" "$@"
"$here/build-tasks.sh" "$mp" "$work" "$@"
python3 "$here/pack.py" "$work/static-artifacts" "$work/output"
python3 "$here/notices.py" "$mp" "$cv" "$work/output/MediaPipe.txt"
