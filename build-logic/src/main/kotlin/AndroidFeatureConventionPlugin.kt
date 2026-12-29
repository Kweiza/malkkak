import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies

/** 화면 모듈: 라이브러리 + Compose + Hilt 에, 화면이 늘 쓰는 의존성을 더한다. */
class AndroidFeatureConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("malgyeol.android.library")
        pluginManager.apply("malgyeol.compose")
        pluginManager.apply("malgyeol.hilt")
        dependencies {
            add("implementation", project(":core:common"))
            add("implementation", project(":core:ui"))
            add("implementation", libs.library("androidx-lifecycle-runtime-compose"))
            add("implementation", libs.library("androidx-lifecycle-viewmodel-compose"))
            add("implementation", libs.library("androidx-hilt-lifecycle-viewmodel-compose"))
            add("implementation", libs.library("kotlinx-coroutines-android"))
        }
    }
}
