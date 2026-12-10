plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val stableKeystorePath = System.getenv("CHESS_KEYSTORE_PATH")
val stableKeystorePassword = System.getenv("CHESS_KEYSTORE_PASSWORD")
val stableKeyAlias = System.getenv("CHESS_KEY_ALIAS")
val stableKeyPassword = System.getenv("CHESS_KEY_PASSWORD")

android {
    namespace = "com.xradiuzz.chessai"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.xradiuzz.chessai.projection"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0-projection"
    }
    signingConfigs {
        if (!stableKeystorePath.isNullOrBlank()) {
            create("stable") {
                storeFile = file(stableKeystorePath)
                storePassword = stableKeystorePassword ?: error("CHESS_KEYSTORE_PASSWORD is missing")
                keyAlias = stableKeyAlias ?: error("CHESS_KEY_ALIAS is missing")
                keyPassword = stableKeyPassword ?: error("CHESS_KEY_PASSWORD is missing")
            }
        }
    }
    buildTypes {
        getByName("debug") {
            if (!stableKeystorePath.isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("stable")
            }
        }
    }
    buildFeatures { compose = true }
    packaging {
        jniLibs { useLegacyPackaging = true }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("com.github.bhlangonijr:chesslib:1.3.7")
}
