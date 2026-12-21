plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.htmlvaultlite"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.htmlvaultlite"
        minSdk = 26
        targetSdk = 34
        versionCode = 8
        versionName = "2.5"
    }
    // Stable signing key from CI secrets, so updates install over the old app. Without the secrets: normal debug key.
    val ciKey = System.getenv("KEYSTORE_FILE")
    signingConfigs {
        create("ci") {
            if (ciKey != null) {
                storeFile = file(ciKey)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = "htmlvaultlite"
                keyPassword = System.getenv("KEYSTORE_PASSWORD")
            }
        }
    }
    buildTypes {
        debug { if (ciKey != null) signingConfig = signingConfigs.getByName("ci") }
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("androidx.documentfile:documentfile:1.0.1")
    testImplementation("junit:junit:4.13.2")
}
