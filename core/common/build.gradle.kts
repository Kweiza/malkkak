plugins {
    alias(libs.plugins.malgyeol.kotlin.library)
    alias(libs.plugins.ksp)
}

dependencies {
    api(libs.androidx.datastore.preferences.core)
    api(libs.kotlinx.coroutines.core)
    implementation(libs.hilt.core)
    ksp(libs.hilt.compiler)
}
