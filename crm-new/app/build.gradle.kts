import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    testOptions { unitTests.isIncludeAndroidResources = true }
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
            // without the key a release is not built at all (see the end of this file): one signed with
            // another key can't be installed over the app on the phone
            signingConfig = if (!ksB64.isNullOrBlank()) signingConfigs.getByName("release") else null
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging { resources { excludes += listOf("META-INF/NOTICE.md", "META-INF/LICENSE.md") } }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    // Google sign-in and the sheet permission, only for new users (the first phone does not use them)
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation("com.google.android.gms:play-services-auth:21.2.0")
    // private mailboxes (IMAP), read straight from the phone
    implementation("com.sun.mail:android-mail:1.6.7")
    implementation("com.sun.mail:android-activation:1.6.7")
    testImplementation("com.icegreen:greenmail:1.6.15") { exclude(group = "com.sun.mail"); exclude(group = "jakarta.activation"); exclude(group = "com.sun.activation"); exclude(group = "junit") }
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.13")
}

gradle.taskGraph.whenReady {
    if (System.getenv("CRM_KEYSTORE_B64").isNullOrBlank() && allTasks.any { it.name == "packageRelease" })
        throw GradleException("CRM_KEYSTORE_B64 is missing: a release without the app's own signing key would not update the installed app")
}
