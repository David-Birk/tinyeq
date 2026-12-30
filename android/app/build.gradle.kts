import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Release-Signatur aus android/keystore.properties (nicht im Git), Aufbau:
//   storeFile=C:/Users/…/tinyeq-release.jks
//   storePassword=…
//   keyAlias=tinyeq
//   keyPassword=…
val keystoreFile = rootProject.file("keystore.properties")
val keystore = Properties().apply {
    if (keystoreFile.exists()) keystoreFile.inputStream().use { load(it) }
}

// Eine Version für App und Daemon, aus Cargo.toml.
val appVersion = Regex("(?m)^version = \"(\\d+)\\.(\\d+)\\.(\\d+)\"")
    .find(rootProject.file("../Cargo.toml").readText())!!.destructured.toList().map { it.toInt() }

android {
    namespace = "com.tinyeq"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.tinyeq"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersion[0] * 10_000 + appVersion[1] * 100 + appVersion[2]
        versionName = appVersion.joinToString(".")
        buildConfigField("String", "UPDATE_URL", "\"${rootProject.file("../release/url").readText().trim()}\"")
    }

    signingConfigs {
        if (keystoreFile.exists()) {
            create("release") {
                storeFile = file(keystore.getProperty("storeFile"))
                storePassword = keystore.getProperty("storePassword")
                keyAlias = keystore.getProperty("keyAlias")
                keyPassword = keystore.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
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
        buildConfig = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
}
