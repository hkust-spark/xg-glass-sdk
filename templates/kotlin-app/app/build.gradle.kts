plugins {
    alias(libs.plugins.android.application)
    // xg:device:rayneo:begin
    id("com.xgglass.rayneo.app")
    // xg:device:rayneo:end
}

import java.io.File
import java.util.Properties

// Device-specific local config (do NOT commit secrets).
// These BuildConfig fields are OPTIONAL fallbacks: users can now enter Rokid
// credentials at runtime via the in-app UI (recommended for end users).
// Developers who prefer build-time config can still set these in local.properties:
//   rokid.clientSecret=...
//   rokid.snRawName=sn_your_file_name_without_extension
val _localProps = Properties()
val _localPropsFile = rootProject.file("local.properties")
if (_localPropsFile.exists()) {
    _localPropsFile.inputStream().use { _localProps.load(it) }
}
val _sdkLocalProps = Properties()
val _sdkLocalPropsFile = rootDir.resolve("__XG_SDK_PATH__/local.properties")
if (_sdkLocalPropsFile.exists()) {
    _sdkLocalPropsFile.inputStream().use { _sdkLocalProps.load(it) }
}
fun _propOrEnv(key: String, envKey: String): String =
    (
        // `xg-glass init` writes blank keys as placeholders; skip them so the env vars still work.
        _localProps.getProperty(key)?.takeIf { it.isNotBlank() }
            ?: _sdkLocalProps.getProperty(key)?.takeIf { it.isNotBlank() }
            ?: System.getenv(envKey)
            ?: ""
    ).trim()
fun _escapeForBuildConfig(s: String): String =
    s.replace("\\", "\\\\").replace("\"", "\\\"")

val rokidClientSecret = _propOrEnv("rokid.clientSecret", "ROKID_CLIENT_SECRET")
val rokidSnRawName = _propOrEnv("rokid.snRawName", "ROKID_SN_RAW_NAME")

android {
    namespace = "com.example.xgglassapp"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.example.xgglassapp"
        minSdk = 28
        // xg:device:meta:begin
        // The Meta DAT SDK requires API 29.
        minSdk = 29
        // xg:device:meta:end
        targetSdk = 34
        versionCode = 1
        versionName = "0.0.1"

        buildConfigField("boolean", "XG_SIMULATOR", "false")
        buildConfigField("String", "XG_SIM_VIDEO_PATH", "\"\"")
        buildConfigField("String", "ROKID_CLIENT_SECRET", "\"${_escapeForBuildConfig(rokidClientSecret)}\"")
        buildConfigField("String", "ROKID_SN_RAW_NAME", "\"${_escapeForBuildConfig(rokidSnRawName)}\"")
    }

    buildFeatures {
        buildConfig = true
    }

    // Keep APK size reasonable when Flutter is present (Frame integration).
    // Generate per‑ABI APKs instead of one universal APK.
    splits {
        abi {
            isEnable = true
            reset()
            // Most real devices are arm64; keep armeabi-v7a for older 32-bit phones.
            // If you need to run on the Android emulator, add "x86_64" here.
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }

    buildTypes {
        debug { }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
}

// xg:device:rayneo:begin
xgRayneo {
    // The generated RayNeo glass-host APK will load this class by reflection.
    appEntryClass.set("__XG_ENTRY_CLASS__")
    logicProjectPath.set(":xgglass_app_logic")
    // RayNeo/Mercury vendor AARs (used for temple gestures / navigation on glasses)
    // Replaced by xg-glass init: __XG_SDK_PATH__/third_party/rayneo/aar
    mercuryAarDir.set(rootDir.resolve("__XG_SDK_PATH__/third_party/rayneo/aar").absolutePath)
    // hostProjectPath defaults to :xgglass_rayneo_glass_host
    // assetApkName defaults to rayneo_glass_app.apk
    // variant defaults to debug
}
// xg:device:rayneo:end

dependencies {
    implementation(libs.kotlinx.coroutines.android)

    // xg:device:all:begin
    // xg.glass SDK (single entry-point dependency)
    // Resolved via the composite build (xg-glass init); xgglass-universal-full is not published to Maven Central.
    implementation("io.github.hkust-spark:xgglass-universal-full:0.3.0")
    // xg:device:all:end
    // xg:device:partial:begin
    // xg.glass SDK (explicit artifacts for production-sized generated apps)
    implementation("io.github.hkust-spark:xgglass-core:0.3.0")
    implementation("io.github.hkust-spark:xgglass-core-android:0.3.0")
    implementation("io.github.hkust-spark:xgglass-app-contract:0.3.0")
    // xg:device:rokid:begin
    implementation("io.github.hkust-spark:xgglass-device-rokid:0.3.0")
    // xg:device:rokid:end
    // xg:device:rayneo:begin
    implementation("io.github.hkust-spark:xgglass-device-rayneo-installer:0.3.0")
    implementation("io.github.hkust-spark:xgglass-device-rayneo-runtime:0.3.0")
    // xg:device:rayneo:end
    // xg:device:meta:begin
    implementation("io.github.hkust-spark:xgglass-device-meta:0.3.0")
    // xg:device:meta:end
    // xg:device:frame:begin
    implementation("io.github.hkust-spark:xgglass-device-frame-embedded:0.3.0")
    // xg:device:frame:end
    // xg:device:omi:begin
    implementation("io.github.hkust-spark:xgglass-device-omi:0.3.0")
    // xg:device:omi:end
    // xg:device:even:begin
    implementation("io.github.hkust-spark:xgglass-device-even:0.3.0")
    // xg:device:even:end
    // xg:device:inmo:begin
    implementation("io.github.hkust-spark:xgglass-device-inmo-runtime:0.3.0")
    // xg:device:inmo:end
    // xg:device:simulator:begin
    implementation("io.github.hkust-spark:xgglass-device-simulator:0.3.0")
    // xg:device:simulator:end
    // xg:device:partial:end

    // Shared developer logic module (implements UniversalAppEntry)
    implementation(project(":xgglass_app_logic"))

    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("com.google.android.material:material:1.12.0")
}
