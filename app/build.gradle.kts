plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.bloblog"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.bloblog"
        minSdk = 31 // Android 12: BLUETOOTH_SCAN without location
        targetSdk = 36
        versionCode = 4
        versionName = "0.3.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
    androidResources { noCompress += "tflite" } // the model is memory-mapped, so it must be stored as it is
    buildTypes {
        release {
            isMinifyEnabled = true    // R8 removes unused library code
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // shortcut: signed with the debug key so it sideloads over the debug install; a real key is needed for any store
            signingConfig = signingConfigs.getByName("debug")
            ndk { abiFilters += "arm64-v8a" } // the phones; debug keeps every ABI so it runs on an emulator
        }
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("com.google.android.material:material:1.13.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.google.ai.edge.litert:litert:1.4.2") // runs the snore recogniser
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.7.0")
}
