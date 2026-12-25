import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Clé de signature : fichier local jamais versionné (voir docs/PUBLICATION.md).
val cle = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "io.github.marlboro62.obd2ha"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.marlboro62.obd2ha"
        minSdk = 26
        targetSdk = 36
        versionCode = (property("obd2haCode") as String).toInt()
        versionName = property("obd2haVersion") as String
    }

    signingConfigs {
        if (cle.getProperty("storeFile") != null) create("release") {
            storeFile = rootProject.file(cle.getProperty("storeFile"))
            storePassword = cle.getProperty("storePassword")
            keyAlias = cle.getProperty("keyAlias")
            keyPassword = cle.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "regles.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    testOptions { unitTests.isIncludeAndroidResources = true }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    // Lecture du QR code sur le téléphone même, sans service Google
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    // Dashcam
    for (part in listOf("camera2", "lifecycle", "video", "effects", "view")) implementation("androidx.camera:camera-$part:1.7.0")
    // Envoi des vidéos : WebDAV demande des commandes que Java ne connaît pas
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Connexion à Google Drive
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation(platform("androidx.compose:compose-bom:2026.09.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
