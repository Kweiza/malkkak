plugins {
    alias(libs.plugins.malgyeol.android.feature)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "app.malgyeol.feature.settings"
    testOptions.unitTests.isIncludeAndroidResources = true // Robolectric
}

dependencies {
    implementation(project(":core:audio"))
    implementation(project(":core:database"))
    implementation(project(":core:document"))
    implementation(project(":core:inference"))
    implementation(project(":core:modelmanager"))
    implementation(project(":core:processing"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.androidx.room.runtime)
    testImplementation(libs.androidx.sqlite.bundled)
    testImplementation(libs.robolectric)
}
