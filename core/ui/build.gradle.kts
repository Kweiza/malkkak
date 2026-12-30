plugins {
    alias(libs.plugins.malgyeol.android.library)
    alias(libs.plugins.malgyeol.compose)
}

android {
    namespace = "app.malgyeol.core.ui"
    testOptions.unitTests.isIncludeAndroidResources = true // Robolectric
}

dependencies {
    implementation(project(":core:common"))
    implementation(libs.androidx.core)

    testImplementation(libs.robolectric)
}
