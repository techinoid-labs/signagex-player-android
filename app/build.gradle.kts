import java.util.Properties

// The local flavor points at the developer machine on the LAN. That IP changes with
// DHCP, so it is read from local.properties (untracked) instead of being hardcoded.
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val remoteViewPublicKey = localProperties.getProperty("remote.view.public.key") ?: System.getenv("REMOTE_VIEW_PUBLIC_KEY") ?: ""
val localApiHost: String = localProperties.getProperty("local.api.host") ?: "192.168.100.91"
val localApiPort: String = localProperties.getProperty("local.api.port") ?: "3001"
val localMqttPort: String = localProperties.getProperty("local.mqtt.port") ?: "1883"
// Optional full broker URL for the local flavor (e.g. a shared dev broker like
// ws://signagexai.com:8083/mqtt) when no broker runs on the developer machine.
// Kiosk campaigns open the frontend's /kiosk-play page; on a local build that is the dev frontend.
val localFrontendUrl: String = localProperties.getProperty("local.frontend.url") ?: "http://$localApiHost:3000"
val localMqttUrl: String = localProperties.getProperty("local.mqtt.url") ?: "tcp://$localApiHost:$localMqttPort"

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.dagger.hilt.android")

    id("kotlin-kapt")
}

android {
    namespace = "com.signagex.ai"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.signagex.ai"
        buildConfigField("String", "REMOTE_VIEW_PUBLIC_KEY", "\"${remoteViewPublicKey}\"")
        minSdk = 21
        targetSdk = 36
        versionCode = 28
        versionName = "1.0.28"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        buildConfig = true
    }

    flavorDimensions += "environment"

    productFlavors {
        create("production") {
            dimension = "environment"
            buildConfigField("String", "BASE_URL", "\"https://api.signagex.ai/v1/\"")
            buildConfigField("String", "MQTT_BROKER_URL", "\"wss://api.signagex.ai/mqtt\"")
            buildConfigField("String", "KIOSK_FRONTEND_URL", "\"https://app.signagex.ai\"")
        }
        create("staging") {
            dimension = "environment"
            buildConfigField("String", "BASE_URL", "\"https://stage.signagexai.com/v1/\"")
            buildConfigField("String", "MQTT_BROKER_URL", "\"wss://api.signagex.ai/mqtt\"")
            buildConfigField("String", "KIOSK_FRONTEND_URL", "\"https://stage.signagexai.com\"")
        }

        create("local") {
            dimension = "environment"
            buildConfigField("String", "BASE_URL", "\"http://$localApiHost:$localApiPort/v1/\"")
            buildConfigField("String", "MQTT_BROKER_URL", "\"$localMqttUrl\"")
            buildConfigField("String", "KIOSK_FRONTEND_URL", "\"$localFrontendUrl\"")
        }
    }

    signingConfigs {
        create("release") {
            storeFile = file("installation/keystore_1.jks")
            storePassword = "signagexai"
            keyAlias = "signagexai"
            keyPassword = "signagexai"
        }
    }

    // InteractivityStore and RestrictionEngine log through android.util.Log, which is an empty
    // stub on the JVM and throws unless unmocked calls are allowed to return defaults.
    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    buildTypes {
        release {
            // Enable code minification and shrinking
            isMinifyEnabled = true
            // Enable resource shrinking
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }

    // Packaging options to reduce size
    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/license.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/notice.txt",
                "META-INF/ASL2.0",
                "META-INF/*.kotlin_module",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1"
            )
        }
    }

    compileOptions {
        // SGX-019: Upgraded from Java 8 to Java 17 to eliminate deprecation warnings
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        baseline = file("lint-baseline.xml")
        if (providers.gradleProperty("compatibilityAudit").orNull == "true") {
            baseline = null
            checkOnly += setOf("NewApi", "InlinedApi", "ObsoleteSdkInt", "MissingPermission", "ForegroundServicePermission", "UnspecifiedRegisterReceiverFlag", "UnsafeImplicitIntentLaunch")
        }
    }
}

android.applicationVariants.all {
    val variant = this
    variant.outputs.all {
        val output = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
        val versionName = variant.versionName
        val flavor = variant.flavorName
        output.outputFileName = "signagex-ai-${flavor}-${versionName}.apk"
    }
}

dependencies {

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.activity:activity-ktx:1.4.0")
    implementation(project(":mqtt"))

    // Coil for image loading (used in ImageFragment)
    implementation("io.coil-kt:coil-svg:2.6.0")
    implementation("io.coil-kt:coil:2.6.0")

    // Dagger Hilt
    implementation("com.google.dagger:hilt-android:2.48")
    kapt("com.google.dagger:hilt-android-compiler:2.48")

    // WorkManager
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // ExoPlayer
    // Pinned to 1.8.1 (last line supporting minSdk 21 / Android 5.x).
    // Media3 1.9.0+ raises minSdk to 23 and breaks Android 5 support.
    implementation("androidx.media3:media3-exoplayer:1.8.1")
    implementation("androidx.media3:media3-ui:1.8.1")

    // ViewModel and LiveData
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.3.1")
    implementation("androidx.lifecycle:lifecycle-livedata-ktx:2.3.1")

    // Retrofit for API calls
    implementation("com.squareup.retrofit2:retrofit:2.9.0")
    implementation("com.squareup.retrofit2:converter-gson:2.9.0")
    // Logging interceptor only for debug builds
    debugImplementation("com.squareup.okhttp3:logging-interceptor:4.9.1")

    // MQTT client
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
    implementation("org.eclipse.paho:org.eclipse.paho.android.service:1.1.1")

    // Glide for image loading (used in ImageFragment)
    implementation("com.github.bumptech.glide:glide:4.12.0")
    annotationProcessor("com.github.bumptech.glide:compiler:4.12.0")

    // Location services
    implementation("com.google.android.gms:play-services-location:17.0.0")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.1")

    // Testing
    testImplementation("junit:junit:4.13.2")
    // The SDK's org.json is an empty stub on the JVM; tests that build JSON need the real one.
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
}
// A release must not silently ship with remote-view verification disabled.
gradle.taskGraph.whenReady {
    if (allTasks.any { it.name in setOf("packageProductionRelease", "bundleProductionRelease") }) {
        require(remoteViewPublicKey.isNotBlank()) { "Set remote.view.public.key or REMOTE_VIEW_PUBLIC_KEY to the backend signing public key (SPKI base64)." }
    }
}
