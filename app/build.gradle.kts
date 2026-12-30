plugins {
    alias(libs.plugins.ksp)
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
}

val releaseVersion = providers.gradleProperty("appVersion").get()
val versionParts = releaseVersion.split(".")
require(versionParts.size == 3 && versionParts.all { it.matches(Regex("0|[1-9][0-9]{0,2}")) }) {
    "appVersion must be MAJOR.MINOR.PATCH with each number between 0 and 999"
}
val gitCommitCount =
    providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }.standardOutput.asText
val buildNumber =
    providers
        .gradleProperty("buildNumber")
        .orElse(gitCommitCount)
        .get()
        .trim()
        .toInt()
// Play rejects repeated version codes; the offset keeps codes above the old semver-based 1002.
val releaseVersionCode = 10_000 + buildNumber

android {
    namespace = "dev.intentapp.android"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.intentapp.android"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        minSdk = 26
        targetSdk = 37
        versionCode = releaseVersionCode
        versionName = releaseVersion
        // Match the Tailcat library ABIs so no device installs without the tunnel.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // Robolectric downloads Android runtime jars during tests; use the mirror too.
            it.systemProperty(
                "robolectric.dependency.repo.url",
                "https://maven-central.storage-download.googleapis.com/maven2"
            )
        }
        animationsDisabled = true
        managedDevices.localDevices.create("pixel8Api34") {
            device = "Pixel 8"
            apiLevel = 34
            systemImageSource = "google"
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
}

// Phones that can run dictation are arm64. x86_64 is for emulator tests only.
val voiceEmulator = providers.gradleProperty("voice.emulator").map { it.toBooleanStrict() }
androidComponents {
    onVariants { variant ->
        val emulator = voiceEmulator.getOrElse(variant.buildType == "debug")
        val abis = listOfNotNull("arm64-v8a", "x86_64".takeIf { emulator })
        listOf("arm64-v8a", "armeabi-v7a", "x86_64").minus(abis.toSet()).forEach {
            variant.packaging.jniLibs.excludes.add("**/$it/libsherpa-onnx-jni.so")
        }
        variant.buildConfigFields?.put(
            "VOICE_ABIS",
            com.android.build.api.variant.BuildConfigField(
                "String",
                "\"${abis.joinToString(",")}\"",
                null
            )
        )
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

detekt {
    buildUponDefaultConfig = true
    config.setFrom(rootProject.file("config/detekt.yml"))
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":terminal-emulator"))
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.sherpa.onnx) { artifact { type = "aar" } }
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(libs.androidx.media3.ui)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    // Espresso 3.5 (from Compose ui-test) fails on current Android 16+ builds.
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    implementation(libs.commonmark)
    implementation(libs.commonmark.tables)
    implementation(libs.commonmark.tasks)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.mlkit.barcode.scanning)
    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    testImplementation(libs.robolectric)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.datastore.preferences)
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
    implementation(project(":core:protocol"))
    implementation(project(":tailcat"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.lottie.compose)
}
