import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.register
import org.gradle.work.DisableCachingByDefault

/**
 * 앞 배포본보다 번호가 크지 않으면 릴리스 앱을 만들지 않는다.
 *
 * Android 는 번호가 작아질 때만 덮어 깔기를 막는다. 번호가 같으면 옛 판이 새 판 위에 깔리고, 옛 판은 새 DB 를
 * 열지 못해 켜자마자 꺼진다. 그때 앱을 지우고 다시 깔면 녹음까지 사라진다.
 */
class ReleaseVersionConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        extensions.configure<ApplicationAndroidComponentsExtension> {
            onVariants(selector().withBuildType("release")) { variant ->
                val check = tasks.register<RequireNewVersion>("requireNewVersionFor${variant.name.replaceFirstChar(Char::uppercase)}") {
                    lastRelease.set(layout.projectDirectory.file("last-release.properties"))
                    versionCode.set(variant.outputs.single().versionCode)
                }
                checkBeforeRelease(variant, check)
            }
        }
    }
}

@DisableCachingByDefault(because = "확인만 한다")
abstract class RequireNewVersion : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val lastRelease: RegularFileProperty
    @get:Input abstract val versionCode: Property<Int>

    @TaskAction
    fun check() {
        val file = lastRelease.get().asFile
        val last = file.reader().use { Properties().apply { load(it) } }.getProperty("versionCode")?.trim()?.toIntOrNull()
            ?: throw GradleException("$file 에 앞 배포본의 versionCode 가 숫자로 있어야 합니다")
        val next = versionCode.get()
        if (next > last) return
        throw GradleException(
            """
            |릴리스 빌드를 멈췄습니다. versionCode($next)가 앞 배포본($last)보다 커야 합니다.
            |번호가 커지지 않으면 옛 판을 새 판 위에 덮어 깔 수 있고, 그러면 앱이 켜지지 않습니다.
            |app/build.gradle.kts 의 versionCode 를 올리세요. 배포하는 차례는 docs/DEVELOPMENT.md 의 「배포하기」에 있습니다.
            """.trimMargin(),
        )
    }
}
