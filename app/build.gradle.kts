import com.android.build.api.dsl.ApplicationExtension

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.roborazzi)
}

extensions.configure<ApplicationExtension> {
    namespace = "com.jobradar.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.jobradar.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.3.0-phase3"
        buildConfigField("String", "DEFAULT_API_BASE_URL", "\"${project.findProperty("APPLYALLAI_API_BASE_URL") ?: System.getenv("APPLYALLAI_API_BASE_URL") ?: "https://applyallai.onrender.com"}\"")
    }

    signingConfigs {
        create("release") {
            val storePath = System.getenv("ANDROID_KEYSTORE_PATH")
            if (!storePath.isNullOrBlank()) {
                storeFile = file(storePath)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            val storePath = System.getenv("ANDROID_KEYSTORE_PATH")
            if (!storePath.isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    androidResources {
        // The ONNX session reads the model with an mmap; keep it uncompressed.
        noCompress += listOf("onnx", "ort")
    }

    bundle {
        abi {
            enableSplit = true
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperty("robolectric.graphicsMode", "NATIVE")
            }
        }
    }
}

kotlin {
    jvmToolchain(17)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// Robolectric normally downloads its instrumented Android runtime from Maven
// Central on the first test run, which intermittently fails on CI. Resolve it
// through Gradle instead and let Robolectric run against the local copy.
val robolectricSdk33 by configurations.creating
val robolectricSdk35 by configurations.creating
val robolectricDependencyDir = layout.buildDirectory.dir("robolectric-dependencies")

val copyRobolectricDependency by tasks.registering(Copy::class) {
    // Separate configurations: a single configuration would resolve both pins
    // to one module version, dropping the other SDK jar.
    from(robolectricSdk33, robolectricSdk35)
    into(robolectricDependencyDir)
}

tasks.withType<Test>().configureEach {
    dependsOn(copyRobolectricDependency)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricDependencyDir.get().asFile.absolutePath)
}

dependencies {
    // The @Config(sdk = [33]) tests run on API 33, while Robolectric also loads
    // the compileSdk 35 framework jar when installing the app package.
    robolectricSdk33("org.robolectric:android-all-instrumented:13-robolectric-9030017-i7")
    robolectricSdk35("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7")
    implementation(project(":core"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.browser)
    // AndroidX Credential Manager for Google Sign-In (Apache-2.0).
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.0")
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.sqlcipher.android)
    ksp(libs.androidx.room.compiler)
    implementation(libs.kotlinx.serialization.json)
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // On-device CV parsing (Apache-2.0 PDF engine + Google ML Kit OCR).
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation(libs.androidx.compose.ui.tooling.preview)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    // Framework SQLite driver for the Room migration test.
    testImplementation("androidx.sqlite:sqlite-framework:2.4.0")
    // JVM ONNX runtime lets unit tests run the same bundled NER model off-device.
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.20.0")
    debugImplementation(libs.androidx.compose.ui.tooling)
}
