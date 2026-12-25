plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "xin.ctkqiang.internyet"
    compileSdk = 35

    defaultConfig {
        applicationId = "xin.ctkqiang.internyet"
        minSdk = 26
        targetSdk = 35
        versionCode = (project.findProperty("INTERNYET_VERSION_CODE") as String?)?.toIntOrNull() ?: 1
        versionName = (project.findProperty("INTERNYET_VERSION_NAME") as String?) ?: "0.1.0-mvp"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    val releaseStoreFile = System.getenv("INTERNYET_KEYSTORE_PATH")
        ?: (project.findProperty("INTERNYET_KEYSTORE_PATH") as String?)
    val releaseStorePassword = System.getenv("INTERNYET_KEYSTORE_PASSWORD")
        ?: (project.findProperty("INTERNYET_KEYSTORE_PASSWORD") as String?)
    val releaseKeyAlias = System.getenv("INTERNYET_KEY_ALIAS")
        ?: (project.findProperty("INTERNYET_KEY_ALIAS") as String?)
    val releaseKeyPassword = System.getenv("INTERNYET_KEY_PASSWORD")
        ?: (project.findProperty("INTERNYET_KEY_PASSWORD") as String?)
    val hasReleaseSigning = !releaseStoreFile.isNullOrBlank() &&
        !releaseStorePassword.isNullOrBlank() &&
        !releaseKeyAlias.isNullOrBlank() &&
        !releaseKeyPassword.isNullOrBlank()
    val fallbackDebugSign = (project.findProperty("INTERNYET_FALLBACK_DEBUG_SIGN") as String?) == "true"

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("play") {
            dimension = "distribution"
            buildConfigField("boolean", "NEARBY_ENABLED", "true")
        }
        create("foss") {
            dimension = "distribution"
            applicationIdSuffix = ".foss"
            versionNameSuffix = "-foss"
            buildConfigField("boolean", "NEARBY_ENABLED", "false")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = when {
                hasReleaseSigning -> signingConfigs.getByName("release")
                fallbackDebugSign -> signingConfigs.getByName("debug")
                else -> signingConfig
            }
        }
        debug {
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
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Ephemeral Ed25519 identity + HKDF-SHA256 (lightweight API, no provider conflicts)
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")

    // Pure-Java RFC 6716 Opus encoder/decoder (zero NDK, works on API 26-35 & JVM tests)
    implementation("io.github.jaredmdobson:concentus:1.0.2")

    // Google Play Services Nearby Connections isolated strictly to the `play` flavor
    "playImplementation"("com.google.android.gms:play-services-nearby:19.3.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
