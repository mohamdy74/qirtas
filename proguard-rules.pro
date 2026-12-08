# Qirtas release shrinking (R8). Debug builds are unshrunk.
# Keep rules for everything that uses reflection / JNI / generated code.

# Room: entities, DAOs and the generated implementation.
-keep class com.qirtas.scanner.data.** { *; }
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.**

# PdfBox-Android: reflection over model classes + resource loading.
-keep class com.tom_roush.pdfbox.** { *; }
-dontwarn com.tom_roush.**

# ONNX Runtime: JNI entry points + model classes.
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Tesseract4Android: JNI surface (com.googlecode.tesseract.android).
-keep class com.googlecode.tesseract.android.** { *; }
-dontwarn com.googlecode.tesseract.**

# OpenCV: JNI forwarding (org.opencv.android + core/imgproc).
-keep class org.opencv.** { *; }
-dontwarn org.opencv.**

# ZXing core: pure Java, no reflection, but keep the public API stable.
-keep class com.google.zxing.** { *; }

# Biometric / CameraX / Compose: standard library keeps.
-keep class androidx.biometric.** { *; }
-keep class androidx.camera.** { *; }

# Kotlin serialization of our own model classes is not used; keep the
# app's public entry points anyway.
-keep class com.qirtas.scanner.MainActivity { *; }
-keep class com.qirtas.scanner.QirtasApp { *; }
