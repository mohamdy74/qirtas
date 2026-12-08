// Top-level build file — Qirtas offline document scanner
plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    // Kotlin 2.0+: the Compose Compiler Gradle plugin is REQUIRED when
    // compose is enabled (composeOptions.kotlinCompilerExtensionVersion
    // alone no longer works).
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
}
