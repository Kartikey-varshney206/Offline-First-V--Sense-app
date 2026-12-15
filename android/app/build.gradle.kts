plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.kapt")
}

val guardianMailboxUrl = providers.gradleProperty("vsenseGuardianMailboxUrl").orElse("").get().trim().trimEnd('/')
require(guardianMailboxUrl.isEmpty() || guardianMailboxUrl.matches(Regex("https://[a-zA-Z0-9.-]+(?::[0-9]{1,5})?"))) {
    "vsenseGuardianMailboxUrl must be an HTTPS origin without a path or credentials."
}

android {
    namespace = "com.vsense.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.vsense.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 14
        versionName = "0.9.3-spatial-memory-pilot"
        buildConfigField("String", "GUARDIAN_MAILBOX_URL", "\"$guardianMailboxUrl\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    System.getenv("VSENSE_DEBUG_KEYSTORE")?.takeIf { it.isNotBlank() }?.let { keyPath ->
        signingConfigs.getByName("debug").storeFile = file(keyPath)
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".pilot"
        }
        release {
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
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")

    val composeBom = platform("androidx.compose:compose-bom:2024.06.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Camera
    val camerax = "1.3.4"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    // Actual YOLOv8n raw-output inference; no MediaPipe detector substitution.
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
    implementation("com.google.mlkit:face-detection:16.1.7")

    // Pinned, digest-verified offline open-vocabulary wake runtime; no cloud/access key.
    implementation(files("libs/sherpa-onnx-2.0.3.aar"))

    // Map (OpenStreetMap, no API key)
    implementation("org.osmdroid:osmdroid-android:6.1.18")

    // Offline phone-to-phone delivery
    implementation("com.google.android.gms:play-services-nearby:19.3.0")

    // Encrypted storage for API keys
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.room:room-ktx:2.6.1")
    kapt("androidx.room:room-compiler:2.6.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
