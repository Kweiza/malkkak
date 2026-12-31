plugins {
    alias(libs.plugins.malgyeol.android.library)
    alias(libs.plugins.malgyeol.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "app.malgyeol.core.modelmanager"
    testOptions.unitTests.isIncludeAndroidResources = true // Robolectric
}

dependencies {
    implementation(project(":core:common"))
    implementation(libs.androidx.core)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
}
