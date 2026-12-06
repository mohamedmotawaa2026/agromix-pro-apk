plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.agromix.pro"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.agromix.pro"
        minSdk = 24
        targetSdk = 34
        versionCode = 49
        versionName = "6.7.0"
    }

    signingConfigs {
        create("agromixSign") {
            storeFile = file("agromix-release.jks")
            storePassword = "AgroMixPro2026!"
            keyAlias = "agromix"
            keyPassword = "AgroMixPro2026!"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("agromixSign")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("agromixSign")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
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
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("com.google.mlkit:text-recognition:16.0.1")
}
