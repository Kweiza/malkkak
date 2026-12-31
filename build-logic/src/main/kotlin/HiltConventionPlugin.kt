import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies

class HiltConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.google.devtools.ksp")
        pluginManager.apply("com.google.dagger.hilt.android")
        dependencies {
            add("implementation", libs.library("hilt-android"))
            add("ksp", libs.library("hilt-compiler"))
        }
        // Hilt 2.61 이 가져오는 메타데이터 해석기는 Kotlin 2.4 까지만 읽는다. 컴파일러와 같은 판으로 맞춘다.
        val kotlinVersion = libs.findVersion("kotlin").get().requiredVersion
        configurations.matching { it.name.startsWith("hiltAnnotationProcessor") || it.name.startsWith("ksp") }
            .configureEach { resolutionStrategy.force("org.jetbrains.kotlin:kotlin-metadata-jvm:$kotlinVersion") }
    }
}
