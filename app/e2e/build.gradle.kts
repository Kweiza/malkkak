plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.malgyeol.device.guard)
}

// 앱과 다른 프로세스에서 도는 시험. 앱을 강제 종료하고 다시 여는 것까지 시험할 수 있다.
android {
    namespace = "app.malgyeol.e2e"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    targetProjectPath = ":app"

    defaultConfig {
        minSdk = 34
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        missingDimensionStrategy("network", "offline")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // 커밋해 둔 스키마로 어느 버전의 DB 든 만들어 심는다. 시험 앱에만 들어간다.
    val database = rootDir.resolve("core/database")
    sourceSets.getByName("main") {
        kotlin.directories += "$database/src/sharedTest/kotlin"
        assets.directories += "$database/schemas"
    }
    experimentalProperties["android.experimental.self-instrumenting"] = true
}

dependencies {
    implementation(libs.androidx.test.core)
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.uiautomator)
    implementation(libs.truth)
}
