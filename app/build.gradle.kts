plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val repoName = (project.findProperty("githubRepo") as String?) ?: ""
val vCode = (project.findProperty("appVersionCode") as String?)?.toInt() ?: 1
val keystorePath: String? = System.getenv("KEYSTORE_FILE")

android {
    namespace = "com.example.screentranslator"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.screentranslator"
        minSdk = 30
        targetSdk = 34
        versionCode = vCode
        versionName = "1.$vCode"
        buildConfigField("String", "UPDATE_REPO", "\"$repoName\"")
        // Nearly every phone since ~2017 is 64-bit ARM; dropping other CPU types removes ~60% of the size.
        ndk { abiFilters += "arm64-v8a" }
    }
    buildFeatures { buildConfig = true }
    signingConfigs {
        create("release") {
            if (keystorePath != null) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = "screentranslator"
                keyPassword = System.getenv("KEYSTORE_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Stable release key (env KEYSTORE_FILE) so updates install over each other.
            signingConfig = if (keystorePath != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.0")

    // On-device OCR. The "unbundled" variants keep the text models out of the APK:
    // Google Play services downloads each script pack on demand (see Language packs screen).
    implementation("com.google.android.gms:play-services-mlkit-text-recognition:19.0.1")            // Latin
    implementation("com.google.android.gms:play-services-mlkit-text-recognition-chinese:16.0.1")
    implementation("com.google.android.gms:play-services-mlkit-text-recognition-japanese:16.0.1")
    implementation("com.google.android.gms:play-services-mlkit-text-recognition-korean:16.0.1")
    implementation("com.google.android.gms:play-services-mlkit-text-recognition-devanagari:16.0.1")
    implementation("com.google.android.gms:play-services-base:18.5.0")

    // On-device language detection + translation (translation models download once, then work offline)
    implementation("com.google.mlkit:language-id:17.0.6")
    implementation("com.google.mlkit:translate:17.0.3")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")
}
