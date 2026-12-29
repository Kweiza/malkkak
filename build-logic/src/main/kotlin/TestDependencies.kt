import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies

/** 모든 모듈의 JVM 단위 시험이 같은 도구를 쓴다. */
internal fun Project.addUnitTestDependencies() {
    dependencies {
        add("testImplementation", libs.library("junit"))
        add("testImplementation", libs.library("truth"))
        add("testImplementation", libs.library("turbine"))
        add("testImplementation", libs.library("kotlinx-coroutines-test"))
    }
}

/** 단위 시험은 PC 의 JVM 에서 돈다. Android 용 SQLite 대신 같은 판의 JVM 용을 쓴다. */
internal fun Project.useJvmSqliteInUnitTests() {
    val version = libs.findVersion("sqlite").get().requiredVersion
    configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
        resolutionStrategy.dependencySubstitution {
            substitute(module("androidx.sqlite:sqlite-bundled-android"))
                .using(module("androidx.sqlite:sqlite-bundled-jvm:$version"))
        }
    }
}
