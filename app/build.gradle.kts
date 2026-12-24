import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing: put grabpro-release.jks in the project folder next to keystore.properties.
// Without them the release build is simply left unsigned.
val keystore = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val keystoreFile = keystore.getProperty("storeFile")?.let { rootProject.file(it) }?.takeIf { it.exists() }

android {
    namespace = "uk.jj.grabpro"
    compileSdk = 36

    defaultConfig {
        applicationId = "uk.jj.grabpro"
        minSdk = 29            // Android 10
        targetSdk = 36         // Android 16
        versionCode = 7
        versionName = "1.0.6"
        // Phones and tablets from the last decade are all arm64. Add "armeabi-v7a" for old 32-bit devices.
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    signingConfigs {
        if (keystoreFile != null) create("release") {
            storeFile = keystoreFile
            storePassword = keystore.getProperty("storePassword")
            keyAlias = keystore.getProperty("keyAlias")
            keyPassword = keystore.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // NewPipe Extractor uses newer Java library calls (Stream.toList, URLEncoder with a Charset...) that
        // phones before Android 14 don't have; desugaring adds them, so Android 10 to 13 work too.
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Required by youtubedl-android: native libs must be extracted, not loaded from inside the APK.
    packaging {
        jniLibs { useLegacyPackaging = true }
        resources { excludes += setOf("META-INF/*.kotlin_module", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*") }
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "2g"
                it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
            }
        }
    }
    lint { checkReleaseBuilds = false }
}

val youtubedlAndroid = "0.18.1"
val newPipe = "v0.27.1"

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material3:material3-window-size-class")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.fragment:fragment-ktx:1.8.8")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.lifecycle:lifecycle-process:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.webkit:webkit:1.13.0")
    implementation("androidx.documentfile:documentfile:1.1.0")
    // Built-in player for downloaded files: Media3, with FFmpeg's audio decoders (Jellyfin build, LGPL 2.1+ / GPL 3)
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.8.0+1")
    // The built-in engine for every other video type (libVLC, LGPL 2.1+). Runs inside Grab Pro; no other app is used.
    implementation("org.videolan.android:libvlc-all:3.7.8")
    // The PIN and password strength meter (the Password Checker app's engine) uses zxcvbn (MIT).
    implementation("com.nulab-inc:zxcvbn:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // The YouTube engine: NewPipe Extractor (GPL-3.0), tried first for YouTube; yt-dlp is the backup.
    implementation("com.github.TeamNewPipe:NewPipeExtractor:$newPipe")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")

    // yt-dlp + ffmpeg + aria2c bundled for Android (GPL-3.0)
    implementation("io.github.junkfood02.youtubedl-android:library:$youtubedlAndroid")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:$youtubedlAndroid")
    implementation("io.github.junkfood02.youtubedl-android:aria2c:$youtubedlAndroid")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
    // Screens laid out and tapped in the tests. The manifest part goes into the debug build only, never the release.
    testImplementation(platform("androidx.compose:compose-bom:2025.05.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("androidx.test:core:1.6.1")   // real JSON parser for unit tests (Android's is a stub off-device)
}
