import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/** What differs between the two builds is in src/github and src/fdroid; docs/F-DROID.md says why. */
val store = providers.gradleProperty("parley.store").get()
val fdroid = store == "fdroid"

val keystore = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use(::load)
}

android {
    namespace = "app.parley"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.parley"
        minSdk = 33
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    androidResources {
        generateLocaleConfig = true
        localeFilters += listOf("en", "iw", "de")
    }
    signingConfigs {
        if (keystore.isNotEmpty()) create("release") {
            storeFile = rootProject.file(keystore.getProperty("storeFile"))
            storePassword = keystore.getProperty("storePassword")
            keyAlias = keystore.getProperty("keyAlias")
            keyPassword = keystore.getProperty("keyPassword")
        }
    }
    // Android adds the filters of defaultConfig to those of a build type, so each type names its own.
    buildTypes {
        debug { ndk { abiFilters += listOf("arm64-v8a", "x86_64") } } // x86_64 is for the emulator
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
            ndk { abiFilters += "arm64-v8a" }
        }
    }
    sourceSets.getByName("main").kotlin.directories += "src/$store/java"
    // A list of the dependencies that only Google can read. F-Droid does not accept it.
    if (fdroid) dependenciesInfo { includeInApk = false }
    if (fdroid) packaging.jniLibs {
        // For ONNX Runtime's Java classes, which nothing here uses.
        excludes += "**/libonnxruntime4j_jni.so"
        // Gradle strips libraries only where it finds an NDK, so the result would depend on the computer. They are stripped.
        keepDebugSymbols += "**/*.so"
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isIncludeAndroidResources = true
    lint { warningsAsErrors = false; checkDependencies = true; error += listOf("MissingTranslation", "HardcodedText") }
}

dependencies {
    implementation(project(":core:domain"))
    implementation(project(":core:data"))
    implementation(project(":cloud:drive"))
    implementation(project(":speech"))
    if (!fdroid) implementation(project(":update"))

    implementation(libs.androidx.core)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource)
    implementation(libs.work.runtime)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.turbine)
    testImplementation(libs.work.testing)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test)
}
