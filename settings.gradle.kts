pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // sherpa-onnx publishes its Android library only as a GitHub release asset.
        ivy {
            name = "sherpaOnnxReleases"
            url = uri("https://github.com/k2-fsa/sherpa-onnx/releases/download")
            patternLayout { artifact("v[revision]/[module]-[revision].[ext]") }
            metadataSources { artifact() }
            content { includeGroup("com.k2fsa.sherpa") }
        }
    }
}
rootProject.name = "Parley"
include(":app", ":core:domain", ":core:data", ":cloud:drive", ":speech")
// The build for F-Droid compiles sherpa-onnx itself and cannot update itself: docs/F-DROID.md.
if (providers.gradleProperty("parley.store").orNull == "fdroid") include(":sherpa") else include(":update")
