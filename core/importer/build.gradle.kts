plugins {
    alias(libs.plugins.malgyeol.android.library)
    alias(libs.plugins.malgyeol.hilt)
}

android {
    namespace = "app.malgyeol.core.importer"
    testOptions.unitTests.isIncludeAndroidResources = true // Robolectric
}

dependencies {
    implementation(project(":core:audio"))
    implementation(project(":core:common"))
    implementation(project(":core:database"))
    implementation(project(":core:ui"))
    implementation(libs.androidx.core)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.androidx.room.runtime)
    testImplementation(libs.androidx.sqlite.bundled)
    testImplementation(libs.robolectric)
}
