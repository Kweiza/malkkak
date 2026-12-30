plugins {
    alias(libs.plugins.malgyeol.android.feature)
}

android {
    namespace = "app.malgyeol.feature.transcript"
}

dependencies {
    implementation(project(":core:audio"))
    implementation(project(":core:database"))
    implementation(project(":core:document"))
    implementation(project(":core:inference"))
    implementation(project(":core:processing"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
}
