import com.android.build.api.dsl.CommonExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType

/** 앱과 라이브러리 모듈이 함께 쓰는 Android 기준값. */
internal object AndroidSettings {
    const val COMPILE_SDK = 37
    const val COMPILE_SDK_MINOR = 2
    const val TARGET_SDK = 37
    const val MIN_SDK = 34

    /** scripts/asr 와 scripts/diar 가 엔진을 검사할 때 쓰는 판과 같다. 앱 모듈도 이것으로 라이브러리의 기호를 벗긴다. */
    const val NDK = "27.1.12297006"
    val JAVA = JavaVersion.VERSION_17
}

internal val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

internal fun VersionCatalog.library(alias: String) = findLibrary(alias).get()

internal fun CommonExtension.applyCommonSettings() {
    compileSdk {
        version = release(AndroidSettings.COMPILE_SDK) { minorApiLevel = AndroidSettings.COMPILE_SDK_MINOR }
    }
    ndkVersion = AndroidSettings.NDK
    defaultConfig.apply {
        minSdk = AndroidSettings.MIN_SDK
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions.apply {
        sourceCompatibility = AndroidSettings.JAVA
        targetCompatibility = AndroidSettings.JAVA
    }
    lint.apply {
        warningsAsErrors = false
        abortOnError = true
        checkDependencies = true
        // 판 번호는 카탈로그에서 일부러 고정한다.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
}
