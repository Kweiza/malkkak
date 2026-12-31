plugins {
    alias(libs.plugins.malgyeol.android.feature)
}

android {
    namespace = "app.malgyeol.core.document"
    testOptions.unitTests.isIncludeAndroidResources = true // Robolectric
}

dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)

    testImplementation(libs.robolectric)
}
