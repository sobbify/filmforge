plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI passes a real signing key through these. Without one the APK is signed with the debug key,
// which installs fine but cannot be updated in place by a build from another machine.
val keystore: String? = System.getenv("FILMFORGE_KEYSTORE")?.takeIf { it.isNotBlank() }

android {
    namespace = "com.sobbify.filmforge"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sobbify.filmforge"
        minSdk = 29
        targetSdk = 35
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionName = System.getenv("VERSION_NAME")?.takeIf { it.isNotBlank() } ?: "1.0.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }

    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = file(keystore!!)
            storePassword = System.getenv("FILMFORGE_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("FILMFORGE_KEY_ALIAS")
            keyPassword = System.getenv("FILMFORGE_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (keystore != null) "release" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
