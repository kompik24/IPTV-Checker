plugins {
    id("com.android.application")
}

// Если CI передал keystore — подписываем им, иначе release подписывается debug-ключом (APK устанавливается).
val keystorePath: String? = System.getenv("KEYSTORE_PATH")?.takeIf { it.isNotBlank() && File(it).exists() }

android {
    namespace = "com.kompik.iptvplayer"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.kompik.iptvplayer"
        minSdk = 21
        targetSdk = 35
        versionCode = 2
        versionName = "1.1.0"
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
    // Только ядро ExoPlayer и HLS. Без Compose, Kotlin, AppCompat, UI-библиотек.
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("net.sf.kxml:kxml2:2.3.0")   // настоящий XmlPullParser для тестов телепрограммы
}
