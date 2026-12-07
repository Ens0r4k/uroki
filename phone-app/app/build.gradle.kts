import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The signing key lives in ../keys (backed up by the owner), described in ../keystore.properties.
// It is the key every installed version was signed with, so updates install over the old app.
val signing = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "com.school.urokiband"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        // Must match the package name of the Mi Band app (band-app/src/manifest.json)
        applicationId = "com.school.urokiband"
        minSdk = 26
        targetSdk = 35
        versionCode = 170
        versionName = "1.7.0"
    }
    buildFeatures { buildConfig = true }
    signingConfigs {
        if (signing.isNotEmpty()) create("uroki") {
            storeFile = file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("uroki")
        }
        debug {
            signingConfig = signingConfigs.findByName("uroki")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    // Notify for Xiaomi's build of the Xiaomi wearable interconnect library (not the stock one)
    implementation(files("libs/xms-wearable-lib_1.4_release.aar"))
    implementation("androidx.annotation:annotation:1.9.1")
    implementation("androidx.core:core:1.13.1") // FileProvider for the Gemini photo
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
