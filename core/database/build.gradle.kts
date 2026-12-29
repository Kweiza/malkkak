plugins {
    alias(libs.plugins.malgyeol.android.library)
    alias(libs.plugins.malgyeol.hilt)
    alias(libs.plugins.room)
}

android {
    namespace = "app.malgyeol.core.database"
    testOptions.unitTests.isIncludeAndroidResources = true // Robolectric
}

room3 {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    testImplementation(libs.robolectric)
    api(project(":core:inference"))
    implementation(project(":core:common"))
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.sqlite.bundled)
    implementation(libs.kotlinx.coroutines.android)
    ksp(libs.androidx.room.compiler)
}
