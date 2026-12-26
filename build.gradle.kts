import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.LibraryExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
}

// The version is the newest release tag, so nobody types it: `v0.2.1` is 0.2.1 with code 2001. The release workflow passes
// the number it is about to tag. Without either (a download without git history, or no release yet) it is 0.1.0.
val releaseVersion = providers.gradleProperty("parley.version")
    .orElse(
        providers.exec {
            commandLine("git", "describe", "--tags", "--abbrev=0", "--match", "v[0-9]*.[0-9]*.[0-9]*")
            isIgnoreExitValue = true
        }.standardOutput.asText.map { it.trim().removePrefix("v").ifEmpty { "0.1.0" } },
    ).get()
val versionParts = releaseVersion.split(".").map { it.toInt() }
require(versionParts.size == 3 && versionParts.drop(1).all { it in 0..999 }) { "Not a version: $releaseVersion" }

val store = providers.gradleProperty("parley.store").get()
require(store == "github" || store == "fdroid") { "Not a store: $store" }

// What every module shares, so the module scripts only list what is theirs.
subprojects {
    // Robolectric fetches Android images at test time; keep them in the project, not in ~/.m2.
    tasks.withType<Test>().configureEach {
        systemProperty("maven.repo.local", "$rootDir/.gradle/robolectric")
        // Rendering every screen takes most of the test time; CI leaves it out when nothing on screen can have changed.
        if (project.hasProperty("skipScreenshots")) filter { excludeTestsMatching("*ScreenshotTest"); isFailOnNoMatchingTests = false }
    }
    plugins.withId("com.android.application") {
        extensions.configure<ApplicationExtension> {
            defaultConfig {
                versionName = releaseVersion
                versionCode = versionParts.let { (major, minor, patch) -> major * 1_000_000 + minor * 1_000 + patch }
            }
        }
    }
    plugins.withId("com.android.library") {
        extensions.configure<LibraryExtension> {
            compileSdk = 37
            defaultConfig { minSdk = 33 }
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
            testOptions.unitTests.isIncludeAndroidResources = true
        }
    }
}
