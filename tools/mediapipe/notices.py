"""Collect license texts from the same trees Bazel and CMake used for the Android build."""

from collections import defaultdict
from pathlib import Path
import os
import sys

mp, cv, output = map(Path, sys.argv[1:])
ndk = Path(os.environ["ANDROID_NDK_HOME"])
# The execution root only links dependencies of the most recent ABI. Use the
# shared output base so notices from the other three targets remain available.
workspace = (mp / f"bazel-{mp.name}").resolve(strict=True)
if workspace.parent.name != "execroot":
    raise ValueError(f"Unexpected Bazel execution root: {workspace}")
external = workspace.parent.parent / "external"
notices = defaultdict(list)


def include(name, path, start=1, end=None):
    lines = path.read_text(encoding="utf-8-sig").splitlines()[start-1:end]
    text = "\n".join(line.rstrip() for line in lines).strip()
    if not text:
        raise ValueError(f"Missing notice for {name}")
    notices[text].append(name)


include("MediaPipe Tasks Core and Vision 0.10.35 (The MediaPipe Authors)", mp / "LICENSE")
include("OpenCV 4.12.0 core and imgproc", cv / "LICENSE")
include("OpenCV Android CPU features", cv / "3rdparty/cpufeatures/LICENSE")
include("Android NDK CPU features", ndk / "sources/android/cpufeatures/cpu-features.c", 1, 27)
# Android NDK r28c compiler-rt, libc++, libc++abi and unwinder notices.
include("Android NDK r28c LLVM runtimes", ndk / "NOTICE.toolchain", 2113, 3409)
for path in (
    "XNNPACK/LICENSE", "com_github_glog_glog_no_gflags/COPYING", "com_github_gflags_gflags/COPYING.txt",
    "com_google_absl/LICENSE", "com_google_audio_tools/LICENSE", "com_google_protobuf/LICENSE",
    "com_google_protobuf/third_party/utf8_range/LICENSE", "com_google_sentencepiece/sentencepiece/LICENSE",
    "com_googlesource_code_re2/LICENSE", "cpuinfo/LICENSE", "farmhash_archive/COPYING",
    "flatbuffers/LICENSE", "icu/icu4c/LICENSE", "org_tensorflow/LICENSE", "org_tensorflow_text/LICENSE",
    "pthreadpool/LICENSE", "ruy/LICENSE", "stblib/LICENSE", "zlib/LICENSE", "FP16/LICENSE", "FXdiv/LICENSE",
    "arm_neon_2_x86_sse/LICENSE", "gemmlowp/LICENSE", "eigen/COPYING.README", "eigen/COPYING.MPL2",
    "eigen/COPYING.APACHE", "eigen/COPYING.BSD", "eigen/COPYING.MINPACK",
):
    include(path, external / path)
include("Ooura FFT", external / "fft2d/readme.txt", 140, 145)
include("Ooura FFT2D", external / "fft2d/readme2d.txt", 67, 70)
include("PFFFT", external / "pffft/pffft.c", 1, 53)

intro = """SingComfy Android camera effects and clap detection

MediaPipe Tasks 0.10.35 built with usage logging disabled. This build includes
static OpenCV Android libraries. Build instructions and pinned source archives
are listed under tools/mediapipe and guides/play/mediapipe.md in SingComfy.
https://github.com/google-ai-edge/mediapipe/tree/v0.10.35
https://github.com/opencv/opencv/tree/4.12.0

Models from Google MediaPipe
Face Landmarker, Hand Landmarker and Selfie Segmenter (float16, version 1)
https://ai.google.dev/edge/mediapipe/solutions/vision/face_landmarker
https://ai.google.dev/edge/mediapipe/solutions/vision/hand_landmarker
https://ai.google.dev/edge/mediapipe/solutions/vision/image_segmenter

The unmodified Eigen source under the Mozilla Public License is available at
https://gitlab.com/libeigen/eigen/-/tree/4c38131a16803130b66266a912029504f2cf23cd

Java support libraries include Google Guava and Flogger under Apache License 2.0
and Protocol Buffers under its license below.
"""
with output.open("w", encoding="utf-8") as file:
    file.write(intro)
    for text, names in notices.items():
        file.write("\n" + "=" * 36 + "\n" + "\n".join(names) + "\n\n" + text + "\n")
