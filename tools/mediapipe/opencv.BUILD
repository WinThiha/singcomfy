# Override MediaPipe's Android OpenCV repository. Work with the same headers
# and version but keep the CPU code inside libmediapipe_tasks_jni.so.
package(default_visibility = ["//visibility:public"])

ABIS = ["arm64-v8a", "armeabi-v7a", "x86_64", "x86"]

[cc_library(
    name = "libopencv_" + abi,
    srcs = [
        abi + "/sdk/native/staticlibs/" + abi + "/libopencv_imgproc.a",
        abi + "/sdk/native/staticlibs/" + abi + "/libopencv_core.a",
        abi + "/sdk/native/3rdparty/libs/" + abi + "/libcpufeatures.a",
    ],
    hdrs = glob([abi + "/sdk/native/jni/include/**/*"], allow_empty = True),
    includes = [abi + "/sdk/native/jni/include"],
    linkopts = ["-lz"],
) for abi in ABIS]
