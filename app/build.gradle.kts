import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("android")
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.exists()) {
    keystorePropertiesFile.inputStream().use { keystoreProperties.load(it) }
}
val signingStoreFile = keystoreProperties.getProperty("storeFile")
    ?.takeIf { it.isNotBlank() }
    ?.let { rootProject.file(it) }
val hasLocalSigning = keystorePropertiesFile.exists() &&
    signingStoreFile?.exists() == true &&
    !keystoreProperties.getProperty("storePassword").isNullOrBlank() &&
    !keystoreProperties.getProperty("keyAlias").isNullOrBlank() &&
    !keystoreProperties.getProperty("keyPassword").isNullOrBlank()

if (!hasLocalSigning) {
    logger.warn(
        "Local signing is not configured: copy keystore.properties.example to keystore.properties " +
            "and fill in storeFile/storePassword/keyAlias/keyPassword. " +
            "Debug builds will use the default debug keystore; release builds will be unsigned."
    )
}

android {
    namespace = "com.nightpatrol.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.xingshao.checkin"
        minSdk = 26
        targetSdk = 36
        versionCode = 24
        versionName = "1.2.4"
    }

    signingConfigs {
        if (hasLocalSigning) {
            create("xingshao") {
                storeFile = requireNotNull(signingStoreFile)
                storePassword = requireNotNull(keystoreProperties.getProperty("storePassword"))
                keyAlias = requireNotNull(keystoreProperties.getProperty("keyAlias"))
                keyPassword = requireNotNull(keystoreProperties.getProperty("keyPassword"))
            }
        }
    }

    buildTypes {
        debug {
            if (hasLocalSigning) signingConfig = signingConfigs.getByName("xingshao")
        }
        release {
            if (hasLocalSigning) signingConfig = signingConfigs.getByName("xingshao")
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
}

dependencies {
    implementation(project(":core-domain"))
    implementation(project(":core-protocol"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
