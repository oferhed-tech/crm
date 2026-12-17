import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.oferhed.crm"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.oferhed.crm"
        minSdk = 26
        targetSdk = 34
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }

    // Signing key comes from GitHub secrets (never stored in the repository).
    // Without the secrets the APK is signed with a temporary key: it installs fine, but each new version needs uninstall first.
    val ksB64 = System.getenv("CRM_KEYSTORE_B64")
    signingConfigs {
        if (!ksB64.isNullOrBlank()) {
            create("release") {
                val f = File(System.getProperty("java.io.tmpdir"), "crm-release.jks")
                f.writeBytes(Base64.getDecoder().decode(ksB64.trim()))
                storeFile = f
                storePassword = System.getenv("CRM_KEYSTORE_PASSWORD")
                keyAlias = "crm"
                keyPassword = System.getenv("CRM_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (!ksB64.isNullOrBlank()) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
}
