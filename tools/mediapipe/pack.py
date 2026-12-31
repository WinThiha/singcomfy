"""Check the upstream Tasks build, then assemble its four Android ABIs into one AAR."""

import hashlib
import io
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import zipfile

LIB = "libmediapipe_tasks_jni.so"
MACHINES = {
    "arm64-v8a": "AArch64",
    "armeabi-v7a": "ARM",
    "x86_64": "Advanced Micro Devices X86-64",
    "x86": "Intel 80386",
}
SYSTEM_LIBS = {
    "libandroid.so", "libc.so", "libdl.so", "libEGL.so", "libGLESv2.so",
    "libjnigraphics.so", "liblog.so", "libm.so", "libz.so",
}
BANNED = (
    b"TasksStatsProtoLogger", b"RemoteLoggingClient", b"datatransport",
    b"com/google/firebase", b"clearcut", b"firebaselogging", b"android/transport",
)
LOGGING = "com.google.mediapipe.tasks.core.logging."


def require(condition, message):
    if not condition:
        raise ValueError(message)


def run(*args):
    return subprocess.check_output(args, env=dict(os.environ, LC_ALL="C"), text=True)


def verify_markers(name, data):
    lower = data.lower()
    for marker in BANNED:
        require(marker.lower() not in lower, f"{name}: unexpected {marker!r}")


def verify_jar(data, core, temp):
    with zipfile.ZipFile(io.BytesIO(data)) as jar:
        for entry in jar.namelist():
            verify_markers(entry, entry.encode() + jar.read(entry))
    if not core:
        return
    path = temp / "classes.jar"
    path.write_bytes(data)
    factory = run("javap", "-p", "-c", "-classpath", path, LOGGING + "TasksStatsLoggerFactory")
    require("TasksStatsDummyLogger.create:" in factory and factory.count("invokestatic") == 1,
            "Core must construct TasksStatsDummyLogger")
    dummy = run("javap", "-p", "-c", "-classpath", path, LOGGING + "TasksStatsDummyLogger")
    callbacks = re.findall(r"public void .*?;\s+Code:\s+([^}]+?)(?=\n\s*public |\n})", dummy)
    require(len(callbacks) == 8 and all(c.strip() == "0: return" for c in callbacks),
            "Review the dummy logger. Expected eight empty callbacks")
    print("Factory calls TasksStatsDummyLogger.create, eight no-op callbacks")


def verify_lib(abi, data, temp):
    path = temp / LIB
    path.write_bytes(data)
    verify_markers(abi, data)
    header = run("readelf", "-hW", path)
    require(re.search(r"Machine:\s+(.+)", header)[1].strip() == MACHINES[abi], f"{abi}: wrong CPU")
    dynamic = run("readelf", "-dW", path)
    needed = set(re.findall(r"\(NEEDED\).*?\[(.*?)\]", dynamic))
    require({"libc.so", "libEGL.so", "libGLESv2.so"} <= needed <= SYSTEM_LIBS,
            f"{abi}: review GPU support and runtime linkage {sorted(needed)}")
    loads = [line.split() for line in run("readelf", "-lW", path).splitlines()
             if line.lstrip().startswith("LOAD ")]
    require(loads and all(int(row[-1], 0) >= 16384 and
                          (int(row[1], 0) - int(row[2], 0)) % 16384 == 0 for row in loads),
            f"{abi}: invalid 16 KB LOAD segments")
    imports = run("readelf", "--dyn-syms", "-W", path)
    require(not re.search(r"\bUND\s+(socket|connect|getaddrinfo|gethostbyname|sendto|recvfrom)\b", imports),
            f"{abi}: inspect network imports")
    print(abi, hashlib.sha256(data).hexdigest(), "16 KB compatible, Android system libraries only")


def contents(path):
    with zipfile.ZipFile(path) as aar:
        return {name: aar.read(name) for name in aar.namelist()}


def build(src, dest):
    arm = src / "arm64-v8a"
    core = contents(arm / "tasks_core.aar")
    vision = arm / "tasks_vision.aar"
    common = {"AndroidManifest.xml", "classes.jar", "R.txt", "res/"}
    require(core.keys() == common | {f"jni/arm64-v8a/{LIB}"}, "Unexpected core AAR contents")
    vision_files = contents(vision)
    require(vision_files.keys() == common, "Unexpected vision AAR contents")
    with tempfile.TemporaryDirectory() as directory:
        temp = Path(directory)
        verify_jar(core["classes.jar"], True, temp)
        verify_jar(vision_files["classes.jar"], False, temp)
        for abi in MACHINES:
            name = f"jni/{abi}/{LIB}"
            if abi != "arm64-v8a":
                core[name] = (src / abi / LIB).read_bytes()
            verify_lib(abi, core[name], temp)

    dest.mkdir(exist_ok=True, parents=True)
    out = dest / "tasks-core-0.10.35-nolog.aar"
    with zipfile.ZipFile(out, "w") as archive:
        for name, data in sorted(core.items()):
            # Bazel's JNI zip step uses the current time. Normalize member metadata.
            info = zipfile.ZipInfo(name, (2010, 1, 1, 0, 0, 0))
            archive.writestr(info, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
    other = dest / "tasks-vision-0.10.35.aar"
    other.write_bytes(vision.read_bytes())
    for path in (out, other):
        print(hashlib.sha256(path.read_bytes()).hexdigest(), path.name)


if __name__ == "__main__":
    build(Path(sys.argv[1]), Path(sys.argv[2]))
