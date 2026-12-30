plugins {
    `kotlin-dsl`
}

group = "app.malgyeol.buildlogic"

dependencies {
    compileOnly(libs.gradlePlugin.android)
    compileOnly(libs.gradlePlugin.kotlin)
}

gradlePlugin {
    plugins {
        register("androidApplication") {
            id = "malgyeol.android.application"
            implementationClass = "AndroidApplicationConventionPlugin"
        }
        register("androidLibrary") {
            id = "malgyeol.android.library"
            implementationClass = "AndroidLibraryConventionPlugin"
        }
        register("androidFeature") {
            id = "malgyeol.android.feature"
            implementationClass = "AndroidFeatureConventionPlugin"
        }
        register("compose") {
            id = "malgyeol.compose"
            implementationClass = "ComposeConventionPlugin"
        }
        register("deviceGuard") {
            id = "malgyeol.device.guard"
            implementationClass = "DeviceGuardConventionPlugin"
        }
        register("hilt") {
            id = "malgyeol.hilt"
            implementationClass = "HiltConventionPlugin"
        }
        register("npuLibraries") {
            id = "malgyeol.npu.libraries"
            implementationClass = "NpuLibrariesConventionPlugin"
        }
        register("releaseSigning") {
            id = "malgyeol.release.signing"
            implementationClass = "ReleaseSigningConventionPlugin"
        }
        register("releaseVersion") {
            id = "malgyeol.release.version"
            implementationClass = "ReleaseVersionConventionPlugin"
        }
        register("kotlinLibrary") {
            id = "malgyeol.kotlin.library"
            implementationClass = "KotlinLibraryConventionPlugin"
        }
    }
}
