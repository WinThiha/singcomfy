# Keep line numbers for readable crash reports
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ONNX Runtime looks up Java classes and methods by name from its JNI library.
# https://onnxruntime.ai/docs/build/android.html
-keep class ai.onnxruntime.** { *; }
