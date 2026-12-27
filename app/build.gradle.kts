plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.dataguard.simdata"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.dataguard.simdata"
        minSdk = 30          // Android 11+
        targetSdk = 35
        versionCode = 4
        versionName = "1.3"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    // Shizuku : exécute les appels système avec les droits ADB (shell) ou root
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    // Accès aux API internes (ISub / ITelephony) malgré les restrictions Android 9+
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:4.3")
}
