# Qirtas — release builds DO minify (see build.gradle.kts).
# This file (app/proguard-rules.pro) is the ONLY keep file the build
# reads: proguardFiles("proguard-rules.pro") resolves relative to the
# module. A copy used to live at the repo root — it was never read and
# is now deleted. Do not add keep rules anywhere else.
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

# Keep the app's public entry points.
-keep class com.qirtas.scanner.MainActivity { *; }
-keep class com.qirtas.scanner.QirtasApp { *; }

# Cheap insurance for the tap path: the Activity Result contracts
# must survive R8, or every picker launch breaks.
-keep class androidx.activity.result.** { *; }

# Any native method: its name must survive exactly as written.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Annotations, generic signatures and source info many libraries need —
# SourceFile/LineNumberTable keep release stack traces readable.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
