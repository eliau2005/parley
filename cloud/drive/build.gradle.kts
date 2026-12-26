plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

val store = providers.gradleProperty("parley.store").get()

android {
    namespace = "app.parley.drive"
    // Only the sign-in differs: Google's own library, or Android's account manager.
    sourceSets.getByName("main").kotlin.directories += "src/$store/java"
    sourceSets.getByName("test").kotlin.directories += "src/test${store.replaceFirstChar(Char::uppercase)}/java"
}

dependencies {
    api(project(":core:domain"))
    implementation(libs.androidx.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.work.runtime)
    implementation(libs.media3.datasource)
    if (store == "github") {
        implementation(libs.play.services.auth)
        implementation(libs.kotlinx.coroutines.play)
    }
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.work.testing)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.turbine)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
