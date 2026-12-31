plugins {
    alias(libs.plugins.malgyeol.android.feature)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "app.malgyeol.feature.update"
}

dependencies {
    implementation(libs.androidx.core)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.okhttp.mockwebserver)
}
