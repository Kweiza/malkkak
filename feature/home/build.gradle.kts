plugins {
    alias(libs.plugins.malgyeol.android.feature)
}

android {
    namespace = "app.malgyeol.feature.home"
}

dependencies {
    implementation(project(":core:audio"))
    implementation(project(":core:database"))
    implementation(project(":core:importer"))
    implementation(project(":core:inference"))
    implementation(project(":core:processing"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.datastore.preferences)
}
