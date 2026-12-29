plugins {
    alias(libs.plugins.malgyeol.android.feature)
}

android {
    namespace = "app.malgyeol.feature.settings"
    testOptions.unitTests.isIncludeAndroidResources = true // Robolectric
}

dependencies {
    implementation(project(":core:audio"))
    implementation(project(":core:inference"))
    implementation(project(":core:modelmanager"))
    implementation(project(":core:processing"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)

    testImplementation(libs.robolectric)
}
