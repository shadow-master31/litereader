plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.litereader"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.litereader"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        val indexUrl = providers.gradleProperty("EXTENSION_INDEX_URL").get()
        buildConfigField("String", "DEFAULT_INDEX_URL", "\"$indexUrl\"")
    }

    signingConfigs {
        // Reader extensions must be signed with the same key as this app, or the app refuses them.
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
            signingConfigs.findByName("lr")?.let { signingConfig = it }
            isMinifyEnabled = true
            isShrinkResources = true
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
    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    // Reader API shared with extensions. Extensions load it from this app's classloader.
    implementation(project(":api"))
    // Declared explicitly: extensions compile against the stdlib but do not bundle it.
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.0.20")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.5")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
}
