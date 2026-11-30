plugins {
    id("com.android.application")
}

// Если CI передал keystore — подписываем им, иначе release подписывается debug-ключом (APK устанавливается).
val keystorePath: String? = System.getenv("KEYSTORE_PATH")?.takeIf { it.isNotBlank() && File(it).exists() }

android {
    namespace = "com.kompik.cleanup"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.kompik.cleanup"
        minSdk = 8          // Android 2.2 — как у исходного приложения
        targetSdk = 35      // новые Android (14+) не ставят приложения с targetSdk < 23
        versionCode = 1
        versionName = "1.0.0"
        vectorDrawables.generatedDensities("mdpi", "hdpi", "xhdpi", "xxhdpi")
    }
    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = File(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (keystorePath != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    lint { checkReleaseBuilds = false; abortOnError = false }
}

dependencies {
    // Никаких библиотек: только фреймворк Android.
    testImplementation("junit:junit:4.13.2")
}
