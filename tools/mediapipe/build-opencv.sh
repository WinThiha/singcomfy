#!/usr/bin/env bash
# Produce just the static Android image code needed by the Tasks CPU path.
set -euo pipefail
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the NDK r28c root}"
src=$1
work=$2
shift 2
for abi in "$@"; do
    build="$work/cv-build-$abi"
    cmake -G Ninja -S "$src" -B "$build" \
        -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-21 -DANDROID_STL=c++_static \
        -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$work/static-opencv/$abi" \
        -DBUILD_LIST=core,imgproc -DBUILD_SHARED_LIBS=OFF \
        -DBUILD_TESTS=OFF -DBUILD_PERF_TESTS=OFF -DBUILD_EXAMPLES=OFF -DBUILD_JAVA=OFF \
        -DBUILD_ANDROID_PROJECTS=OFF -DBUILD_ANDROID_EXAMPLES=OFF \
        -DWITH_IPP=OFF -DWITH_ITT=OFF -DWITH_KLEIDICV=OFF -DWITH_CAROTENE=OFF \
        -DWITH_OPENCL=OFF -DWITH_TBB=OFF -DWITH_LAPACK=OFF -DWITH_EIGEN=OFF \
        -DWITH_PROTOBUF=OFF -DBUILD_ZLIB=OFF -DWITH_CPUFEATURES=ON
    cmake --build "$build" --parallel "${JOBS:-2}" --target install
done
