plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

android {
    namespace = "app.parley.data"
    // Robolectric downloads its Android images here, inside the ignored build state, rather than into the home folder.
    testOptions.unitTests.all { it.systemProperty("maven.repo.local", "$rootDir/.gradle/robolectric") }
}

room { schemaDirectory("$projectDir/schemas") }

dependencies {
    api(project(":core:domain"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.datastore)
    testImplementation(libs.room.testing)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.turbine)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
