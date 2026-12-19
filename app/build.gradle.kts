plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.fileforge.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.fileforge.app.community"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        // First release: one fully free Community edition.
        buildConfigField("boolean", "IS_COMMUNITY", "true")
        resValue("string", "app_name", "FileForge Community")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // TEMPORARY: TAndroidLame is GPL-3.0. Replace/audit before proprietary distribution.
    implementation("com.github.naman14:TAndroidLame:1.1") {
        exclude(group = "com.android.support", module = "support-compat")
    }

    val media3Version = "1.5.1"
    implementation("androidx.media3:media3-common:$media3Version")
    implementation("androidx.media3:media3-transformer:$media3Version")
    implementation("androidx.media3:media3-effect:$media3Version")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
