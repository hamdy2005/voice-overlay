plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.hamdy.voiceroom"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.hamdy.voiceroom"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "0.2.0"

        // Voice path: LiveKit Cloud (TURN included). The room code is the LiveKit room name.
        buildConfigField("String", "LIVEKIT_URL", "\"wss://hamdy-voice-app-f2x1o730.livekit.cloud\"")
        // Our signalling worker (direct phone-to-phone path).
        buildConfigField("String", "SIGNALING_URL", "\"wss://voice-room-signaling.puthamdy.workers.dev\"")
        // Invite links: <INVITE_BASE>/r/CODE (the worker's landing page).
        buildConfigField("String", "INVITE_BASE", "\"https://voice-room-signaling.puthamdy.workers.dev\"")
        // Our own token endpoint (see TOKEN-ENDPOINT.md). Replace with the deployed URL.
        buildConfigField("String", "TOKEN_ENDPOINT", "\"https://livekit-token.puthamdy.workers.dev\"")
    }

    buildFeatures { buildConfig = true }

    buildTypes {
        release { isMinifyEnabled = false }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    packaging {
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")

    // Primary: LiveKit Android SDK (brings its own WebRTC build + TURN on the free plan).
    implementation("io.livekit:livekit-android:2.32.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
