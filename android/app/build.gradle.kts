plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.jarvis.agent"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.saifali.jarvis"
        // GeckoView requires Android 8.0 (API 26) or newer.
        minSdk = 26
        ndk {
            // One ABI keeps the APK (model + native spotter) around 25 MB.
            abiFilters += listOf("arm64-v8a")
        }
        targetSdk = 34
        versionCode = 45
        versionName = "3.15.0"
    }

    signingConfigs {
        System.getenv("JARVIS_KEYSTORE")?.let { keyFile ->
            create("releaseKey") {
                storeFile = file(keyFile)
                storePassword = System.getenv("JARVIS_STORE_PASSWORD")
                keyAlias = System.getenv("JARVIS_KEY_ALIAS")
                keyPassword = System.getenv("JARVIS_KEY_PASSWORD")
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isDebuggable = false
            signingConfig = signingConfigs.findByName("releaseKey")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    // Store the native libraries compressed inside the APK instead of raw:
    // the sherpa-onnx/onnxruntime .so files are the bulk of the download and
    // this alone saves roughly a third of the APK. They are extracted once at
    // install time, so nothing changes at runtime.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += listOf(
                "META-INF/*.kotlin_module",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1"
            )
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
    }

    sourceSets {
        getByName("main") {
            // Single source of truth also consumed by brain/src/abilities/catalog.mjs.
            assets.srcDir("../../brain/shared")
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // Offline keyword spotter for the silent wake word. The AAR is fetched by CI
    // into app/libs (never committed); without it the wake engine stays dormant.
    val sherpaAar = file("libs/sherpa-onnx.aar")
    if (sherpaAar.exists()) implementation(files(sherpaAar))

    // Mozilla GeckoView — the real Firefox rendering engine, via Gradle dependency.
    // Kotlin stdlib is excluded so it does not force a compiler/runtime version bump.
    implementation("org.mozilla.geckoview:geckoview:${project.property("geckoviewVersion")}") {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    }

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // Camera photo capture (system Camera app ke bina ek photo).
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
}
