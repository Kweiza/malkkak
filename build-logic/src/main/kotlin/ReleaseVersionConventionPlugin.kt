import app.malgyeol.feature.update.AppVersion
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
 * 앞 배포본보다 번호와 이름이 크지 않으면 릴리스 앱을 만들지 않는다.
 *
 * - 번호(versionCode): Android 는 번호가 작아질 때만 덮어 깔기를 막는다. 번호가 같으면 옛 판이 새 판 위에 깔리고,
 *   옛 판은 새 DB 를 열지 못해 켜자마자 꺼진다. 그때 앱을 지우고 다시 깔면 녹음까지 사라진다.
 * - 이름(versionName): 깔린 앱은 이름으로 새 버전을 알아본다. 견주는 규칙은 앱의 것([AppVersion])을 그대로 쓴다.
 */
class ReleaseVersionConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        extensions.configure<ApplicationAndroidComponentsExtension> {
            onVariants(selector().withBuildType("release")) { variant ->
                val check = tasks.register<RequireNewVersion>("requireNewVersionFor${variant.name.replaceFirstChar(Char::uppercase)}") {
                    lastRelease.set(layout.projectDirectory.file("last-release.properties"))
                    val next = variant.outputs.single()
                    versionCode.set(next.versionCode)
                    versionName.set(next.versionName)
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
    @get:Input abstract val versionName: Property<String>

    @TaskAction
    fun check() {
        val last = lastRelease.get().asFile.reader().use { Properties().apply { load(it) } }
        requireNewCode(last.read("versionCode", "4", String::toIntOrNull))
        requireNewName(last.read("versionName", "1.2.0", AppVersion::parse))
    }

    private fun requireNewCode(last: Int) {
        val next = versionCode.get()
        if (next <= last) stop(
            """
            |versionCode($next)가 앞 배포본($last)보다 커야 합니다.
            |번호가 커지지 않으면 옛 판을 새 판 위에 덮어 깔 수 있고, 그러면 앱이 켜지지 않습니다.
            |app/build.gradle.kts 의 versionCode 를 올리세요.
            """.trimMargin(),
        )
    }

    private fun requireNewName(last: AppVersion) {
        val name = versionName.get()
        val next = AppVersion.parse(name)
        if (next == null || next <= last) stop(
            """
            |versionName($name)이 앞 배포본($last)보다 큰 숫자 셋(1.2.0)이어야 합니다.
            |이름이 커지지 않으면 이미 깐 사람에게 새 버전이 나왔다고 알리지 못합니다.
            |app/build.gradle.kts 의 versionName 을 올리세요.
            """.trimMargin(),
        )
    }

    private fun <T : Any> Properties.read(key: String, example: String, parse: (String) -> T?): T =
        getProperty(key)?.trim()?.let(parse) ?: stop("app/last-release.properties 에 앞 배포본의 것을 「$key=$example」 꼴로 적어 주세요.")

    private fun stop(why: String): Nothing =
        throw GradleException("릴리스 빌드를 멈췄습니다. $why\n배포하는 차례는 docs/DEVELOPMENT.md 의 「배포하기」에 있습니다.")
}
