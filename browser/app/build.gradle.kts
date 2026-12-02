plugins {
    id("com.android.application")
}

// Если CI передал keystore — подписываем им, иначе release подписывается debug-ключом (APK устанавливается).
val keystorePath: String? = System.getenv("KEYSTORE_PATH")?.takeIf { it.isNotBlank() && File(it).exists() }

android {
    namespace = "com.kompik.litebrowser"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.kompik.litebrowser"
        minSdk = 21
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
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
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources {
            excludes += setOf("META-INF/*.version", "META-INF/*.kotlin_module", "DebugProbesKt.bin", "kotlin/**", "**/*.kotlin_builtins")
        }
    }
    lint { checkReleaseBuilds = false; abortOnError = false }
}

dependencies {
    // Без сторонних библиотек: только Android SDK и системный WebView.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // настоящий org.json для тестов (в android.jar он заглушка)
}
