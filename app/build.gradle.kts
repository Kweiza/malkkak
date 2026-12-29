plugins {
    alias(libs.plugins.malgyeol.android.application)
    alias(libs.plugins.malgyeol.compose)
    alias(libs.plugins.malgyeol.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "app.malgyeol"

    defaultConfig {
        applicationId = "app.malgyeol"
        versionCode = 1
        versionName = "0.1.0"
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

    signingConfigs {
        // 서명 열쇠는 저장소 밖(~/.gradle/gradle.properties)에 둔다. 없으면 디버그 열쇠로 서명해
        // 직접 설치만 할 수 있는 APK 가 된다.
        val keystore = providers.gradleProperty("MALGYEOL_KEYSTORE_PATH").orNull
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore)
                storePassword = providers.gradleProperty("MALGYEOL_KEYSTORE_PASSWORD").get()
                keyAlias = providers.gradleProperty("MALGYEOL_KEY_ALIAS").get()
                keyPassword = providers.gradleProperty("MALGYEOL_KEY_PASSWORD").get()
            }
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
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    // 정한 기기(S24 Ultra)가 arm64 뿐이다. ChromeOS 용 x86_64 는 만들지 않는다.
    lint { disable += "ChromeOsAbiSupport" }
    // MergedManifestTest 가 합쳐진 manifest 의 자리를 여기서 만들어지는 파일로 안다.
    testOptions.unitTests.isIncludeAndroidResources = true
    buildFeatures { buildConfig = true }
    androidResources { localeFilters += listOf("ko", "en") }
}

dependencies {
    implementation(project(":core:audio"))
    implementation(project(":core:common"))
    implementation(project(":core:inference"))
    implementation(project(":core:ui"))
    implementation(project(":feature:home"))
    implementation(project(":feature:recording"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:transcript"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.json)
}
