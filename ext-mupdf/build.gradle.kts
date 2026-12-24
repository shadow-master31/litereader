plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.litereader.ext.mupdf"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.litereader.ext.mupdf"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        // Phones only. Keeps the APK small. Debug builds also add x86_64 for emulators.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    signingConfigs {
        // Must be the same key as the host app; the host rejects anything else.
        val ks = System.getenv("LR_KEYSTORE")
        if (ks != null) create("lr") {
            storeFile = file(ks)
            storePassword = System.getenv("LR_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("LR_KEY_ALIAS")
            keyPassword = System.getenv("LR_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            // Not minified: the host loads the entry class by name.
            isMinifyEnabled = false
            signingConfigs.findByName("lr")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    packaging {
        // The host loads this APK's code and .so files itself, so the libraries must be
        // extracted to disk (nativeLibraryDir) instead of being mapped from inside the APK.
        jniLibs { useLegacyPackaging = true }
    }
}

dependencies {
    // Provided by the host at runtime.
    compileOnly(project(":api"))
    compileOnly("org.jetbrains.kotlin:kotlin-stdlib:2.0.20")
    implementation(providers.gradleProperty("MUPDF_COORD").get())
}
