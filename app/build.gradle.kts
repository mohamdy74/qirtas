plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.kapt")
}

android {
    namespace = "com.qirtas.scanner"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.qirtas.scanner"
        minSdk = 24
        targetSdk = 34
        versionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
        versionName = "0.1.0-mvp"
        // The dep set (OpenCV + PdfBox + ONNX + Tesseract + extended
        // icons) exceeds the 64K single-DEX method limit; minSdk 24 has
        // native multidex, so no support library is needed.
        multiDexEnabled = true

        // F18: ship arm64-v8a native libs only. OpenCV + ONNX Runtime +
        // Tesseract bundle a .so per ABI; the pre-filter debug APK was
        // ~300 MB with all ABIs (the filter below keeps arm64-v8a only). Virtually every Android phone sold in
        // the last 8 years is arm64; a single-ABI APK is a fraction of
        // the size. (If an x86_64 emulator build is ever needed, build
        // it with -Pabi=x86_64 — this filter is the default, not a wall.)
        ndk {
            abiFilters += ((project.findProperty("abi") as String?)
                ?: "arm64-v8a")
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            // Release signing comes only from CI env vars (GitHub Actions
            // decodes RELEASE_KEYSTORE_BASE64 into $RUNNER_TEMP). No
            // keystore, password, or key file is ever committed.
            storeFile = System.getenv("STORE_FILE")?.let { file(it) }
            storePassword = System.getenv("STORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEY_PASSWORD")
        }
    }

    lint {
        // No lint baseline exists yet; lint must not gate the release
        // build (it needs to download lint-gradle, unavailable in the
        // VM's offline mode). Run ./gradlew lintDebug separately once a
        // baseline exists.
        checkReleaseBuilds = false
    }

    buildTypes {
        release {
            // Signed only when the CI env vars are present; a local
            // assembleRelease without them stays unsigned (debug signing
            // is NOT silently substituted for a release build).
            if (System.getenv("STORE_FILE") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
            // Native-performance bar (v1): R8 shrinking on release
            // (debug stays unshrunk for fast iteration). Keeps live in
            // proguard-rules.pro (Room, PdfBox, ONNX, Tesseract, OpenCV).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        // SettingsScreen shows BuildConfig.VERSION_NAME; AGP 8+ defaults
        // BuildConfig generation off, so enable it explicitly.
        buildConfig = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    // Splash screen (Android 12+ API, backported to API 23).
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    // Full Material icon set: the vibrant grid + detail screens use
    // Filled icons (Folder, GridView, DocumentScanner, PhotoCamera,
    // CallMerge, CallSplit, Collections, Compress, Reorder, RotateRight,
    // TextFields, DragHandle, ArrowUpward/Downward, Undo) that live in
    // material-icons-extended, NOT in material-icons-core (verified
    // 2026-12-08 against the core 1.7.0 AAR — it holds only ~30 icons).
    // Removed once when nothing used it; the D8 OOM that motivated the
    // removal was a 512m heap, now 1024m locally (CI overrides -Xmx3g).
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.5")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.5")
    implementation("androidx.navigation:navigation-compose:2.7.7")

    // CameraX — live preview frames for edge-detection overlay
    val cameraxVersion = "1.3.4"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")

    // Room — local-only documents/pages/tags/OCR text
    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    kapt("androidx.room:room-compiler:$roomVersion")

    // OpenCV — edge detection, perspective warp, filters
    implementation("org.opencv:opencv:4.10.0")

    // PDF password protection (PdfDocument has no encryption)
    implementation("com.tom-roush:pdfbox-android:2.0.3.0")

    // OCR — pick from ocr-engine-evaluation.md (2026-12-08):
    // PRIMARY: PaddleOCR PP-OCRv5 on ONNX Runtime (best offline Arabic + phone photos).
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    // FALLBACK: Tesseract 5 (best clean English scans; simplest integration).
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")

    // App lock: BiometricPrompt (fingerprint) + own PIN pad.
    // (FragmentActivity itself comes from androidx.fragment:fragment,
    // pulled in transitively by biometric — no fragment-ktx needed.)
    implementation("androidx.fragment:fragment:1.6.2")
    implementation("androidx.biometric:biometric:1.1.0")
    // QR/barcode detection (v1 batch 3): ZXing core is pure Java,
    // fully offline, no Play services (ML Kit's barcode model downloads
    // via Play services — that would break the offline promise).
    implementation("com.google.zxing:core:3.5.3")

    // Long operations in the background (large-files study, rec 9):
    // compressing a big PDF runs in a WorkManager worker so it survives
    // rotation and the app going to the background, with progress the
    // UI observes. No network constraint — everything is local.
    implementation("androidx.work:work-runtime-ktx:2.9.0")

    // Unit tests (pure JVM logic).
    testImplementation("junit:junit:4.13.2")

    // Instrumented Android PDF renderer stress tests.
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
