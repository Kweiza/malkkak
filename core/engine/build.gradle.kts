plugins {
    alias(libs.plugins.malgyeol.android.library)
    alias(libs.plugins.malgyeol.hilt)
}

android {
    namespace = "app.malgyeol.core.engine"

    defaultConfig {
        ndk { abiFilters += "arm64-v8a" }
        consumerProguardFiles("consumer-rules.pro")
        externalNativeBuild {
            cmake {
                // 디버그 앱에서도 최적화해서 만든다. 최적화하지 않은 ggml 은 수십 배 느려 쓸 수 없다.
                arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_static", "-DMG_ASR_VULKAN=ON")
                targets += listOf("malgyeol_engine", "malgyeol_attribution", "malgyeol_words")
            }
        }
    }
    externalNativeBuild {
        cmake {
            path = file("../../native/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    // 정한 기기(S24 Ultra)가 arm64 뿐이다. ChromeOS 용 x86_64 는 만들지 않는다.
    lint { disable += "ChromeOsAbiSupport" }
    buildFeatures { aidl = true }
}

dependencies {
    api(project(":core:inference"))
    implementation(libs.kotlinx.coroutines.android)
}
