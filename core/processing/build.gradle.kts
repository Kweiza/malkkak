plugins {
    alias(libs.plugins.malgyeol.android.library)
    alias(libs.plugins.malgyeol.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "app.malgyeol.core.processing"
    testOptions.unitTests.isIncludeAndroidResources = true // Robolectric
}

dependencies {
    api(project(":core:database"))
    api(project(":core:inference"))
    implementation(project(":core:audio"))
    implementation(project(":core:common"))
    implementation(project(":core:ui"))
    implementation(libs.androidx.core)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.androidx.room.runtime)
    testImplementation(libs.androidx.sqlite.bundled)
    testImplementation(libs.robolectric)
}
