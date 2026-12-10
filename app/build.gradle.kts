plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Номерът на версията идва от GitHub Actions (-PbuildNumber=N). Локално е 1.
val buildNumber = (project.findProperty("buildNumber") as String?)?.toIntOrNull() ?: 1
val keystore: String? = System.getenv("KEYSTORE_FILE")

android {
    namespace = "bg.home.motioncam"
    compileSdk = 36

    defaultConfig {
        applicationId = "bg.home.motioncam"
        minSdk = 26
        targetSdk = 36
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
    }

    signingConfigs {
        create("release") {
            if (keystore != null) {
                storeFile = file(keystore)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    // Две версии от един код: github (APK със самообновяване от GitHub Releases, за теб и приятели)
    // и play (AAB за Google Play: без самообновяване и без REQUEST_INSTALL_PACKAGES, които Play забранява).
    flavorDimensions += "store"
    productFlavors {
        create("github") {
            dimension = "store"
            buildConfigField("boolean", "SELF_UPDATE", "true")
        }
        create("play") {
            dimension = "store"
            buildConfigField("boolean", "SELF_UPDATE", "false")
        }
    }

    buildTypes {
        release {
            // R8: смалява и оптимизира кода (Google Play го изисква при DEX над 10 MB).
            // mapping.txt влиза в AAB-то, така че Play Console показва четими сривове.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Без ключа от GitHub секретите се подписва с debug ключ (само за локални проби).
            signingConfig = if (keystore != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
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
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
}
