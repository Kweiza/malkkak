plugins {
    alias(libs.plugins.malgyeol.android.application)
    alias(libs.plugins.malgyeol.compose)
    alias(libs.plugins.malgyeol.hilt)
    alias(libs.plugins.malgyeol.release.signing)
    alias(libs.plugins.malgyeol.release.version)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.licensee)
}

android {
    namespace = "app.malgyeol"

    defaultConfig {
        applicationId = "app.malgyeol"
        // 배포할 때마다 둘 다 올린다. 앞 배포본(last-release.properties)보다 크지 않으면 릴리스 빌드가 멈춘다.
        versionCode = 6
        versionName = "1.2.0"
        // 대상 기기가 arm64 뿐이고, 추론 엔진도 이 ABI 로만 만든다.
        ndk { abiFilters += "arm64-v8a" }
    }

    // 두 판은 applicationId 가 같다. online 으로 모델을 받은 뒤 offline 을 덮어 깔면
    // 녹음과 모델은 그대로 남고 인터넷 권한만 사라진다.
    flavorDimensions += "network"
    productFlavors {
        create("online") {
            dimension = "network"
            isDefault = true
            buildConfigField("boolean", "CAN_USE_NETWORK", "true")
        }
        create("offline") {
            dimension = "network"
            buildConfigField("boolean", "CAN_USE_NETWORK", "false")
        }
    }

    buildTypes {
        debug {
            // 시험용 앱을 따로 둔다. 시험이 앱을 지우거나 되돌려도 실제 녹음은 다치지 않는다.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    // 정한 기기(S24 Ultra)가 arm64 뿐이다. ChromeOS 용 x86_64 는 만들지 않는다.
    lint { disable += "ChromeOsAbiSupport" }
    // MergedManifestTest 가 합쳐진 manifest 의 자리를 여기서 만들어지는 파일로 안다.
    testOptions.unitTests.isIncludeAndroidResources = true
    buildFeatures { buildConfig = true }
    // DSP 는 제 라이브러리(libQnnHtpV*Skel.so)를 APK 안에서 읽지 못한다. 깔 때 파일로 풀어 둔다.
    packaging.jniLibs {
        useLegacyPackaging = true
        // NPU 라이브러리는 확인한 바이트 그대로 싣는다. 다 만든 APK 는 scripts/npu/check_apk.py 로 견준다.
        keepDebugSymbols += listOf("**/libQnn*.so", "**/libonnxruntime*.so")
    }
    androidResources { localeFilters += listOf("ko", "en") }
}

// 실제로 앱에 들어가는 라이브러리의 라이선스를 POM 에서 읽어 앱에 넣는다. 여기 없는 라이선스가 끼면 빌드가 멈춘다.
licensee {
    allow("Apache-2.0")
    allow("BSD-3-Clause")
    bundleAndroidAsset = true
}

// LogRulesTest 는 소스를 직접 읽는다. 네이티브 코드만 바뀌어도 다시 돌게 한다.
// LicensesTest 는 릴리스 앱에 들어가는 라이브러리의 목록을 읽는다.
tasks.withType<Test>().configureEach {
    val report = layout.buildDirectory.file("reports/licensee/androidOnlineRelease/artifacts.json")
    dependsOn("licenseeAndroidOnlineRelease")
    inputs.file(report)
    systemProperty("malgyeol.artifacts", report.get().asFile.path)
    inputs.files(rootProject.fileTree("native") { include("**/*.c", "**/*.cpp", "**/*.h", "**/*.hpp"); exclude("**/build/**") })
}

dependencies {
    implementation(project(":core:audio"))
    implementation(project(":core:common"))
    implementation(project(":core:document"))
    implementation(project(":core:engine"))
    implementation(project(":core:importer"))
    implementation(project(":core:inference"))
    implementation(project(":core:modelmanager"))
    implementation(project(":core:processing"))
    implementation(project(":core:ui"))
    implementation(project(":feature:export"))
    implementation(project(":feature:home"))
    implementation(project(":feature:recording"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:transcript"))
    // 새 버전을 묻고 알리는 코드는 offline 판에 들어가지 않는다.
    "onlineImplementation"(project(":feature:update"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.json)
}
