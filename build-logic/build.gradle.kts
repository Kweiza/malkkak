plugins {
    `kotlin-dsl`
}

group = "app.malgyeol.buildlogic"

dependencies {
    compileOnly(libs.gradlePlugin.android)
    compileOnly(libs.gradlePlugin.kotlin)
}

// 버전을 견주는 규칙은 앱의 파일을 그대로 쓴다. 따로 두면 빌드는 통과했는데 깔린 앱은 새 버전으로 보지 않을 수 있다.
val appVersion = tasks.register<Sync>("appVersionSource") {
    from("../feature/update/src/main/kotlin/app/malgyeol/feature/update/AppVersion.kt")
    into(layout.buildDirectory.dir("generated/appVersion"))
}
kotlin.sourceSets.main { kotlin.srcDir(appVersion) }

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
