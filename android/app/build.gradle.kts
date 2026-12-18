plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.colynlowrey.aperture"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.colynlowrey.aperture"
        minSdk = 29      // Android 10+: covers the Pixel, gives us MediaStore RELATIVE_PATH
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
        compose = true
    }
}

dependencies {
    // Compose (modern declarative UI) -- versions come from the BOM.
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")

    // Activity + lifecycle glue so Compose can talk to Android basics.
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.core:core-ktx:1.13.1")

    // CameraX -- the friendly camera API. Teaches less, works more.
    // 1.4.2: 1.3.4 bundled a native lib (libimage_processing_util_jni.so)
    // built for 4 KB pages, tripping Android 15+'s 16 KB page-size
    // warning on-device. 1.4.2 ships it 16 KB-aligned AND still works
    // with AGP 8.5.2 / compileSdk 34 (1.5.3+ wants AGP 8.6+/SDK 35+ --
    // a toolchain upgrade for its own slice).
    implementation("androidx.camera:camera-core:1.4.2")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")

    // EXIF reader -- capture JPEGs carry their rotation as metadata; we
    // re-encode the bitmap, so we must apply it ourselves.
    implementation("androidx.exifinterface:exifinterface:1.3.7")

    // 16 KB page-size alignment: Compose pulls graphics-path 1.0.1 in
    // transitively, whose native lib is also 4 KB-aligned (same warning
    // as camera-core above). Pin to the rebuilt 1.1.0.
    implementation("androidx.graphics:graphics-path:1.1.0")

    // JVM unit tests: the mood-mapper phrase battery (every historical
    // on-device regression + the hue coverage) runs in milliseconds
    // with no device attached.
    testImplementation("junit:junit:4.13.2")
}
