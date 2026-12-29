plugins {
    alias(libs.plugins.malgyeol.android.feature)
}

android {
    namespace = "app.malgyeol.feature.settings"
}

dependencies {
    implementation(project(":core:audio"))
}
