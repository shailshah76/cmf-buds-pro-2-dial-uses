import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystoreFile = rootProject.file("keystore.properties")

android {
    namespace = "com.reeldial.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.reeldial.app"
        minSdk = 26          // first version with gestures that can be held and continued
        targetSdk = 35
        versionCode = 4
        versionName = "1.3"
    }
    // The signing key stays out of Git. Without it, builds use Android's own debug key.
    val signing = if (keystoreFile.exists()) signingConfigs.create("project") {
        val keys = Properties().apply { keystoreFile.inputStream().use(::load) }
        storeFile = file(keys.getProperty("storeFile"))
        storePassword = keys.getProperty("storePassword")
        keyAlias = keys.getProperty("keyAlias")
        keyPassword = keys.getProperty("keyPassword")
    } else signingConfigs["debug"]
    buildTypes {
        debug { signingConfig = signing }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signing
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies { testImplementation("junit:junit:4.13.2") }
