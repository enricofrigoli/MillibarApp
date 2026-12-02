plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.millibar.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.millibar.app"
        minSdk = 26
        targetSdk = 35
        versionCode = System.getenv("MILLIBAR_VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = System.getenv("MILLIBAR_VERSION_NAME")?.takeIf { it.isNotBlank() } ?: "0.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        val ksPath = System.getenv("MILLIBAR_KEYSTORE_FILE")
        if (!ksPath.isNullOrBlank() && file(ksPath).exists()) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = System.getenv("MILLIBAR_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("MILLIBAR_KEY_ALIAS")
                keyPassword = System.getenv("MILLIBAR_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Uses production keystore when MILLIBAR_KEYSTORE_FILE is set; falls back to local debug key for adb testing
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
        }
    }

    lint {
        checkReleaseBuilds = true
    }

    testOptions {
        unitTests.all {
            // Replay of a year of archived forecasts (see ReplayTest): ./gradlew testDebugUnitTest -Preplay=<archive folder>
            val replay = project.findProperty("replay")?.toString().orEmpty()
            it.systemProperty("replay", replay)
            it.systemProperty("replayGroups", project.findProperty("replayGroups")?.toString().orEmpty())
            it.systemProperty("replayWind", project.findProperty("replayWind")?.toString().orEmpty())
            it.systemProperty("replayLearn", project.hasProperty("replayLearn").toString())
            // Tests against the real services (a few requests): ./gradlew testDebugUnitTest -Plive
            it.systemProperty("live", project.hasProperty("live").toString())
            if (replay.isNotBlank()) it.maxHeapSize = "6g"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.3")

    // Compose UI & Material 3
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Room (SQLite) for caching & self-calibration verification loop
    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    // WorkManager for daily background verification
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // Networking & JSON
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Testing
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
