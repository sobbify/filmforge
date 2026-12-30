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
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "com.sobbify.filmforge"
        minSdk = 29
        targetSdk = 35
        // Literal values so F-Droid can read them. Bump both before tagging a release.
        versionCode = 10006
        versionName = "1.0.6"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    // Compressed inside the APK: the model runtime would otherwise add tens of megabytes to the download.
    packaging { jniLibs { useLegacyPackaging = true } }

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
    // Runs the AI Framer models on the phone.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    testImplementation("junit:junit:4.13.2")
}
