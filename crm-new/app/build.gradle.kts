import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.oferhed.crmnew"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.oferhed.crmnew"
        minSdk = 26
        targetSdk = 34
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }

    // Same signing secrets as the old app, so every new version installs over the last one.
    val ksB64 = System.getenv("CRM_KEYSTORE_B64")
    signingConfigs {
        if (!ksB64.isNullOrBlank()) {
            create("release") {
                val f = File(System.getProperty("java.io.tmpdir"), "crmnew-release.jks")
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
            isMinifyEnabled = false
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
    // Google sign-in and the sheet permission, only for new users (the first phone does not use them)
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation("com.google.android.gms:play-services-auth:21.2.0")
}
