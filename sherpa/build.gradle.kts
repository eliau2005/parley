// The speech library, compiled here from its source (a git submodule) for the F-Droid build only: F-Droid takes no compiled
// file from a GitHub release. The GitHub build uses the author's own compiled one. ONNX Runtime comes from Maven Central.
plugins { alias(libs.plugins.android.library) }

val source = layout.projectDirectory.dir("source")
val cmakeLists = source.file("CMakeLists.txt").asFile
require(cmakeLists.exists()) { "sherpa-onnx is missing: git submodule update --init sherpa/source" }
require("SHERPA_ONNX_VERSION \"${libs.versions.sherpa.get()}\"" in cmakeLists.readText()) {
    "sherpa/source is not sherpa-onnx ${libs.versions.sherpa.get()}: check out that tag in it"
}

val runtime = configurations.create("onnxruntimeAar") { isTransitive = false }
val runtimeDir = layout.buildDirectory.dir("onnxruntime")

android {
    namespace = "com.k2fsa.sherpa.onnx"
    ndkVersion = "27.2.12479018"
    defaultConfig {
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild.cmake {
            targets += "sherpa-onnx-jni"
            // No path of this computer and no build id, so that F-Droid gets the same file: docs/F-DROID.md. The folder that
            // Gradle picks for CMake depends on the path too, so the downloaded sources get one of their own.
            val reproducible = "-ffile-prefix-map=${rootDir.absolutePath}=."
            cFlags += reproducible
            cppFlags += reproducible
            arguments += listOf(
                "-DORT_DIR=${runtimeDir.get().asFile.absolutePath}",
                "-DFETCHCONTENT_BASE_DIR=${layout.buildDirectory.dir("fetched").get().asFile.absolutePath}",
                "-DCMAKE_BUILD_TYPE=Release",
                "-DBUILD_SHARED_LIBS=ON",
                "-DCMAKE_SHARED_LINKER_FLAGS=-Wl,-z,max-page-size=16384 -Wl,--build-id=none -Wl,--strip-all",
                "-DSHERPA_ONNX_ENABLE_JNI=ON",
                // What Parley does not use. It also leaves out espeak-ng, which is under the GPL.
                "-DSHERPA_ONNX_ENABLE_TTS=OFF",
                "-DSHERPA_ONNX_ENABLE_C_API=OFF",
                "-DSHERPA_ONNX_ENABLE_BINARY=OFF",
                "-DSHERPA_ONNX_ENABLE_WEBSOCKET=OFF",
                "-DSHERPA_ONNX_ENABLE_PORTAUDIO=OFF",
            )
        }
    }
    externalNativeBuild.cmake { path = file("CMakeLists.txt"); version = "3.31.6" }
    sourceSets.getByName("main").kotlin.directories += "source/sherpa-onnx/kotlin-api"
    // Arrives twice: linked against by CMake, and in the library below.
    packaging.jniLibs.pickFirsts += "**/libonnxruntime.so"
}

dependencies {
    implementation(libs.onnxruntime)
    runtime(variantOf(libs.onnxruntime) { artifactType("aar") })
}

val unpackRuntime = tasks.register<Sync>("unpackOnnxruntime") {
    from({ zipTree(runtime.singleFile) }) { include("headers/**", "jni/arm64-v8a/libonnxruntime.so") }
    into(runtimeDir)
}
tasks.matching { it.name.startsWith("configureCMake") || it.name.startsWith("buildCMake") }.configureEach { dependsOn(unpackRuntime) }
